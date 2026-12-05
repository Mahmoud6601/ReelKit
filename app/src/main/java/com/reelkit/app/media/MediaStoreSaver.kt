package com.reelkit.app.media

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.reelkit.app.BuildConfig
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class SavedMediaKind { VIDEO, AUDIO, RINGTONE, IMAGE }

object MediaStoreSaver {
    internal fun isDirectMediaStoreItem(authority: String?, path: String?): Boolean =
        authority == "media" && path != null && "picker" !in path &&
            Regex("^/(external|external_primary)/(images|video|audio)/media/[0-9]+$").matches(path)

    fun resolveMediaStoreDeleteUri(context: Context, uri: Uri): Uri? {
        fun direct(value: Uri): Boolean = isDirectMediaStoreItem(value.authority, value.path)
        if (uri.authority == MediaStore.AUTHORITY) {
            if (direct(uri)) return uri
            if ("picker" in uri.path.orEmpty() && Build.VERSION.SDK_INT >= 33) {
                return runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.takeIf(::direct)
            }
            return null
        }
        if (android.provider.DocumentsContract.isDocumentUri(context, uri) && uri.authority == "com.android.providers.media.documents") {
            val id = runCatching { android.provider.DocumentsContract.getDocumentId(uri) }.getOrNull()?.split(':') ?: return null
            val numeric = id.getOrNull(1)?.toLongOrNull() ?: return null
            val base = when (id.first()) {
                "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                else -> return null
            }
            return android.content.ContentUris.withAppendedId(base, numeric)
        }
        return null
    }

    suspend fun save(
        context: Context,
        file: File,
        kind: SavedMediaKind,
        sourceTool: String,
        durationMs: Long? = null,
        width: Int? = null,
        height: Int? = null,
    ): Uri = withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0L) { "Output file is empty or missing" }
        val resolver = context.contentResolver
        val collection = when (kind) {
            SavedMediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            SavedMediaKind.AUDIO, SavedMediaKind.RINGTONE -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            SavedMediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val directory = when (kind) {
            SavedMediaKind.VIDEO -> Environment.DIRECTORY_MOVIES + "/ReelKit"
            SavedMediaKind.AUDIO -> Environment.DIRECTORY_MUSIC + "/ReelKit"
            SavedMediaKind.RINGTONE -> Environment.DIRECTORY_RINGTONES + "/ReelKit"
            SavedMediaKind.IMAGE -> Environment.DIRECTORY_PICTURES + "/ReelKit"
        }
        val ext = file.extension.lowercase()
        val mime = when (kind) {
            SavedMediaKind.VIDEO -> when (ext) {
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                else -> "video/mp4"
            }
            SavedMediaKind.AUDIO, SavedMediaKind.RINGTONE -> when (ext) {
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "ogg", "opus" -> "audio/ogg"
                else -> "audio/mp4"
            }
            SavedMediaKind.IMAGE -> when (ext) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            if (kind == SavedMediaKind.RINGTONE) put(MediaStore.Audio.Media.IS_RINGTONE, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("Unable to create media item")
        try {
            resolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
                ?: error("Unable to open media output")
            if (Build.VERSION.SDK_INT >= 29) {
                val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, publish, null, null)
            }
            val db = (context.applicationContext as com.reelkit.app.ReelKitApplication).container.database
            // Persist null filePath for MediaStore items so clearing temporary cache never leaves dangling paths.
            db.mediaDao().upsert(
                MediaItemEntity(
                    title = file.nameWithoutExtension,
                    uriString = uri.toString(),
                    filePath = null,
                    mediaType = when (kind) {
                        SavedMediaKind.VIDEO -> MediaType.VIDEO
                        SavedMediaKind.IMAGE -> MediaType.IMAGE
                        else -> MediaType.AUDIO
                    },
                    sourceTool = sourceTool,
                    durationMs = durationMs,
                    sizeBytes = file.length(),
                    width = width,
                    height = height,
                ),
            )
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    suspend fun prepareShareUri(context: Context, file: File): Uri = withContext(Dispatchers.IO) {
        shareUriForFile(context, file)
    }

    fun shareUriForFile(context: Context, file: File): Uri {
        val canonical = file.canonicalFile
        val allowedRoots = listOf(
            File(context.cacheDir, "share").canonicalFile,
            File(context.filesDir, "library").canonicalFile,
            File(context.filesDir, "stickers").canonicalFile,
        )
        val exposed = if (allowedRoots.any { canonical.path.startsWith(it.path + File.separator) }) {
            canonical
        } else {
            val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
            val unique = java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.path.toByteArray())
                .take(4)
                .joinToString("") { "%02x".format(it) }
            val ext = canonical.extension.takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
            val staged = File(shareDir, "${canonical.nameWithoutExtension}_$unique$ext")
            if (!staged.isFile || staged.length() != canonical.length() || staged.lastModified() < canonical.lastModified()) {
                canonical.copyTo(staged, overwrite = true)
            }
            staged
        }
        return FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", exposed)
    }

    fun shareFile(context: Context, uri: Uri, mimeType: String) {
        val target = Intent(Intent.ACTION_SEND)
            .setType(mimeType)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("", uri) }
        val chooser = Intent.createChooser(target, null)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    }

    fun shareFiles(context: Context, uris: List<Uri>, mimeType: String) {
        val target = Intent(Intent.ACTION_SEND_MULTIPLE)
            .setType(mimeType)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply {
                if (uris.isNotEmpty()) {
                    val clip = ClipData.newRawUri("", uris.first())
                    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    clipData = clip
                }
            }
        val chooser = Intent.createChooser(target, null)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    }
}
