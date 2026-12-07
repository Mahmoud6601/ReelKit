package com.reelkit.app.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

class WhatsAppStickerContentProvider : ContentProvider() {
    private fun packsDir() = File((context ?: throw FileNotFoundException("Provider context unavailable")).filesDir, "stickers").canonicalFile

    private fun packDir(id: String): File? {
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,100}"))) return null
        return File(packsDir(), id).canonicalFile.takeIf { it.parentFile == packsDir() && it.isDirectory }
    }

    private fun enforceCallerAllowed() {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        val caller = callingPackage ?: throw SecurityException("Unknown sticker provider caller")
        val allowed = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            ctx.packageName,
            "${ctx.packageName}.test",
        )
        if (caller !in allowed) throw SecurityException("Unauthorized sticker provider caller: $caller")
    }

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        enforceCallerAllowed()
        val segment = uri.pathSegments.firstOrNull()
        val columns = when (segment) {
            "metadata" -> METADATA_COLUMNS
            "stickers" -> STICKER_COLUMNS
            else -> emptyArray()
        }
        val cursor = MatrixCursor(columns)
        try {
            val ctx = context ?: return cursor
            val db = (ctx.applicationContext as? com.reelkit.app.ReelKitApplication)
                ?.containerOrNull()?.database ?: return cursor
            if (segment == "metadata") {
                val requested = uri.pathSegments.getOrNull(1)
                val packs = if (requested != null) listOfNotNull(db.stickerDao().packSync(requested)) else db.stickerDao().packsSync()
                packs.forEach { p ->
                    val items = db.stickerDao().itemsSync(p.identifier)
                    val trayFile = File(p.trayImageUri)
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    digest.update("${trayFile.name}:${trayFile.length()}:${trayFile.lastModified()}|".toByteArray())
                    var hasAnimated = false
                    items.forEach { item ->
                        val f = File(item.uriString)
                        digest.update("${item.id}:${f.name}:${f.length()}:${f.lastModified()}|".toByteArray())
                        if (!hasAnimated && f.isFile) {
                            hasAnimated = runCatching {
                                com.reelkit.app.whatsapp.stickers.StickerWebPValidator.isAnimatedWebP(f.readBytes())
                            }.getOrDefault(false)
                        }
                    }
                    val hashHex = digest.digest().take(4).joinToString("") { "%02x".format(it) }
                    val version = "${items.size}_${items.maxOfOrNull { it.id } ?: 0}_$hashHex"
                    val trayFileName = trayFile.name
                    cursor.addRow(
                        arrayOf<Any>(
                            p.identifier,
                            p.name,
                            p.publisher.ifBlank { "ReelKit" },
                            trayFileName,
                            "https://play.google.com/store/apps/details?id=${ctx.packageName}",
                            "",
                            "",
                            "https://github.com/Mahmoud6601/ReelKit",
                            "https://mahmoud6601.github.io/reelkit-privacy/",
                            "https://github.com/Mahmoud6601/ReelKit",
                            version,
                            1,
                            if (hasAnimated) 1 else 0,
                        ),
                    )
                }
            } else if (segment == "stickers") {
                val requested = uri.pathSegments.getOrNull(1)
                val dir = requested?.let(::packDir)
                if (requested != null && dir != null) {
                    db.stickerDao().itemsSync(requested).forEach { item ->
                        val file = File(item.uriString).canonicalFile
                        if (file.parentFile == dir) {
                            cursor.addRow(arrayOf<Any>(file.name, item.emoji, item.emoji))
                        }
                    }
                }
            }
        } catch (sec: SecurityException) {
            throw sec
        } catch (_: Throwable) {
            // Binder callers receive an empty result if storage is unavailable.
            return MatrixCursor(columns)
        }
        return cursor
    }

    override fun getType(uri: Uri) = when (uri.pathSegments.firstOrNull()) {
        "metadata" -> "vnd.android.cursor.dir/vnd.reelkit.sticker-pack"
        "stickers" -> "vnd.android.cursor.dir/vnd.reelkit.sticker"
        else -> null
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor =
        AssetFileDescriptor(openFile(uri, mode), 0, -1)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        enforceCallerAllowed()
        try {
            require(mode == "r") { "Read only" }
            require(uri.pathSegments.firstOrNull() == "stickers_asset" && uri.pathSegments.size == 3) { "Unknown sticker asset" }
            val packId = uri.pathSegments[1]
            val folder = packDir(packId) ?: throw FileNotFoundException("Pack not found")
            val name = uri.pathSegments[2]
            require(name.matches(Regex("[A-Za-z0-9_.-]{1,120}")) && name != "." && name != "..") { "Invalid file name" }
            val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
            val db = (ctx.applicationContext as? com.reelkit.app.ReelKitApplication)
                ?.containerOrNull()?.database ?: throw FileNotFoundException("Sticker storage unavailable")
            val packEntity = db.stickerDao().packSync(packId) ?: throw FileNotFoundException("Pack not registered")
            val trayName = File(packEntity.trayImageUri).name
            val registeredNames = db.stickerDao().itemsSync(packId).map { File(it.uriString).name }.toSet()
            if (name != trayName && name !in registeredNames) {
                throw FileNotFoundException("Asset not registered in pack")
            }
            val file = File(folder, name).canonicalFile
            if (file.parentFile != folder || !file.isFile) throw FileNotFoundException("Sticker not found")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (sec: SecurityException) {
            throw sec
        } catch (fnf: FileNotFoundException) {
            throw fnf
        } catch (t: Throwable) {
            throw FileNotFoundException(t.message ?: "Sticker unavailable")
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        val METADATA_COLUMNS = arrayOf(
            "sticker_pack_identifier",
            "sticker_pack_name",
            "sticker_pack_publisher",
            "sticker_pack_icon",
            "android_play_store_link",
            "ios_app_store_link",
            "sticker_pack_publisher_email",
            "sticker_pack_publisher_website",
            "sticker_pack_privacy_policy_website",
            "sticker_pack_license_agreement_website",
            "image_data_version",
            "avoid_cache",
            "animated_sticker_pack",
        )
        val STICKER_COLUMNS = arrayOf(
            "sticker_file_name",
            "sticker_emoji",
            "sticker_accessibility_text",
        )
    }
}
