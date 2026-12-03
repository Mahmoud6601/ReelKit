package com.reelkit.app.media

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
import java.io.File

enum class SavedMediaKind { VIDEO, AUDIO, RINGTONE, IMAGE }

object MediaStoreSaver {
    suspend fun save(
        context: Context,
        file: File,
        kind: SavedMediaKind,
        sourceTool: String,
        durationMs: Long? = null,
        width: Int? = null,
        height: Int? = null,
    ): Uri {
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
        val mime = when (kind) {
            SavedMediaKind.VIDEO -> "video/mp4"
            SavedMediaKind.AUDIO, SavedMediaKind.RINGTONE -> if (file.extension.equals("mp3", true)) "audio/mpeg" else "audio/mp4"
            SavedMediaKind.IMAGE -> when (file.extension.lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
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
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun shareUriForFile(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)

    fun shareFile(context: Context, uri: Uri, mimeType: String) {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(mimeType).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                null,
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun shareFiles(context: Context, uris: List<Uri>, mimeType: String) {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND_MULTIPLE).setType(mimeType)
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                null,
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
