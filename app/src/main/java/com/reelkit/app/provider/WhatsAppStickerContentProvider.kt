package com.reelkit.app.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileNotFoundException

class WhatsAppStickerContentProvider : ContentProvider() {
    private fun packsDir() = File(context!!.filesDir, "stickers").canonicalFile

    private fun pack(id: String): File? {
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,100}"))) return null
        return File(packsDir(), id).canonicalFile.takeIf { it.parentFile == packsDir() && it.isDirectory }
    }

    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val db = (context!!.applicationContext as com.reelkit.app.ReelKitApplication).container.database
        val segment = uri.pathSegments.firstOrNull()
        val columns = when (segment) {
            "metadata" -> METADATA_COLUMNS
            "stickers" -> STICKER_COLUMNS
            else -> emptyArray()
        }
        val cursor = MatrixCursor(columns)
        val allPacks = runBlocking { db.stickerDao().packs().first() }
        if (segment == "metadata") {
            val requested = uri.pathSegments.getOrNull(1)
            allPacks.filter { requested == null || it.identifier == requested }.forEach { p ->
                val items = runBlocking { db.stickerDao().items(p.identifier).first() }
                val version = "${items.size}_${items.maxOfOrNull { it.id } ?: 0}"
                val trayFileName = File(p.trayImageUri).name
                cursor.addRow(
                    arrayOf<Any>(
                        p.identifier,
                        p.name,
                        p.publisher,
                        trayFileName,
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                        version,
                        1,
                        1,
                    ),
                )
            }
        } else if (segment == "stickers") {
            val requested = uri.pathSegments.getOrNull(1)
            val packDir = requested?.let(::pack)
            if (requested != null && packDir != null) {
                runBlocking { db.stickerDao().items(requested).first() }.forEach { item ->
                    val file = File(item.uriString).canonicalFile
                    if (file.parentFile == packDir) {
                        cursor.addRow(arrayOf<Any>(file.name, item.emoji, item.emoji))
                    }
                }
            }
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
        require(mode == "r") { "Read only" }
        require(uri.pathSegments.firstOrNull() == "stickers_asset" && uri.pathSegments.size == 3) { "Unknown sticker asset" }
        val folder = pack(uri.pathSegments[1]) ?: throw FileNotFoundException("Pack not found")
        val name = uri.pathSegments[2]
        require(name.matches(Regex("[A-Za-z0-9_.-]{1,120}")) && name != "." && name != "..") { "Invalid file name" }
        val file = File(folder, name).canonicalFile
        if (file.parentFile != folder || !file.isFile) throw FileNotFoundException("Sticker not found")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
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
