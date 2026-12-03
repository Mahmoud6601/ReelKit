package com.reelkit.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns

data class MediaMetadataInfo(
    val uri: Uri, val sizeBytes: Long, val durationMs: Long, val width: Int, val height: Int,
    val rotationDegrees: Int, val hasVideo: Boolean, val hasAudio: Boolean,
    val videoMimeType: String? = null, val audioMimeType: String? = null,
    val frameRate: Float? = null, val bitrate: Int? = null, val availableBytes: Long = 0,
)

sealed interface MediaValidationResult {
    data class Valid(val info: MediaMetadataInfo) : MediaValidationResult
    data class Invalid(val reason: MediaValidationError) : MediaValidationResult
}

enum class MediaValidationError { UNREADABLE, EMPTY, NO_MEDIA_TRACK, NO_SPACE, INVALID_METADATA }

object MediaValidator {
    fun inspect(context: Context, uri: Uri): MediaValidationResult = try {
        val resolver = context.contentResolver
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) size = cursor.getLong(0).coerceAtLeast(0)
        }
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        try {
            retriever.setDataSource(context, uri)
            extractor.setDataSource(context, uri, null)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val width = if (rotation % 180 != 0) rawHeight else rawWidth
            val height = if (rotation % 180 != 0) rawWidth else rawHeight
            var video: String? = null; var audio: String? = null; var fps: Float? = null; var bitrate: Int? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) { video = mime; if (format.containsKey(android.media.MediaFormat.KEY_FRAME_RATE)) fps = format.getInteger(android.media.MediaFormat.KEY_FRAME_RATE).toFloat() }
                if (mime.startsWith("audio/")) audio = mime
                if (bitrate == null && format.containsKey(android.media.MediaFormat.KEY_BIT_RATE)) bitrate = format.getInteger(android.media.MediaFormat.KEY_BIT_RATE)
            }
            if (video == null && audio == null) MediaValidationResult.Invalid(MediaValidationError.NO_MEDIA_TRACK)
            else if (size == 0L) MediaValidationResult.Invalid(MediaValidationError.EMPTY)
            else {
                val available = listOf(context.cacheDir, context.filesDir).minOfOrNull { dir -> runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(0L) } ?: 0L
                if (available < minOf(size, 8L * 1024 * 1024)) MediaValidationResult.Invalid(MediaValidationError.NO_SPACE)
                else if (duration <= 0L) MediaValidationResult.Invalid(MediaValidationError.INVALID_METADATA)
                else MediaValidationResult.Valid(MediaMetadataInfo(uri, size, duration, width, height, rotation, video != null, audio != null, video, audio, fps, bitrate, available))
            }
        } finally { retriever.release(); extractor.release() }
    } catch (_: Exception) { MediaValidationResult.Invalid(MediaValidationError.UNREADABLE) }
}
