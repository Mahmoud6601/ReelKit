package com.reelkit.app.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import java.io.File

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
        val size = resolveSize(context, uri)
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
            var video: String? = null
            var audio: String? = null
            var fps: Float? = null
            var bitrate: Int? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    video = mime
                    if (fps == null) fps = readFloat(format, MediaFormat.KEY_FRAME_RATE)
                }
                if (mime.startsWith("audio/")) audio = mime
                if (bitrate == null) bitrate = readInt(format, MediaFormat.KEY_BIT_RATE)
            }
            if (video == null && audio == null) MediaValidationResult.Invalid(MediaValidationError.NO_MEDIA_TRACK)
            else if (size <= 0L) MediaValidationResult.Invalid(MediaValidationError.EMPTY)
            else {
                val available = listOf(context.cacheDir, context.filesDir)
                    .minOfOrNull { dir -> runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(0L) } ?: 0L
                val baselineRequired = minOf(size, 32L * 1024 * 1024)
                if (!hasEnoughSpace(available, baselineRequired)) MediaValidationResult.Invalid(MediaValidationError.NO_SPACE)
                else if (duration <= 0L) MediaValidationResult.Invalid(MediaValidationError.INVALID_METADATA)
                else MediaValidationResult.Valid(MediaMetadataInfo(uri, size, duration, width, height, rotation, video != null, audio != null, video, audio, fps, bitrate, available))
            }
        } finally {
            retriever.release()
            extractor.release()
        }
    } catch (_: Exception) {
        MediaValidationResult.Invalid(MediaValidationError.UNREADABLE)
    }

    fun hasEnoughSpace(availableBytes: Long, requiredBytes: Long): Boolean =
        availableBytes >= requiredBytes.coerceAtLeast(1L)

    fun hasEnoughSpaceForOutput(availableBytes: Long, inputSizeBytes: Long, estimatedOutputBytes: Long): Boolean {
        val totalNeeded = inputSizeBytes.coerceAtLeast(0L) + estimatedOutputBytes.coerceAtLeast(0L)
        return availableBytes >= totalNeeded.coerceAtLeast(1L)
    }

    private fun resolveSize(context: Context, uri: Uri): Long {
        val resolver = context.contentResolver
        val queried = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it > 0L } else null
            }
        }.getOrNull()
        if (queried != null && queried > 0L) return queried
        val fdLength = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { len -> len > 0L } }
        }.getOrNull()
        if (fdLength != null && fdLength > 0L) return fdLength
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val pathLength = uri.path?.let(::File)?.takeIf { it.isFile }?.length()
            if (pathLength != null && pathLength > 0L) return pathLength
        }
        return 0L
    }

    private fun readFloat(format: MediaFormat, key: String): Float? =
        if (!format.containsKey(key)) null
        else runCatching { format.getFloat(key) }.getOrElse {
            runCatching { format.getInteger(key).toFloat() }.getOrNull()
        }

    private fun readInt(format: MediaFormat, key: String): Int? =
        if (!format.containsKey(key)) null
        else runCatching { format.getInteger(key) }.getOrElse {
            runCatching { format.getFloat(key).toInt() }.getOrNull()
        }
}
