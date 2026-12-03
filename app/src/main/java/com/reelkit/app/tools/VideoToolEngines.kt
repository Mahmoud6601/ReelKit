package com.reelkit.app.tools

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class SegmentRange(val startMs: Long, val endMs: Long) {
    val durationMs get() = (endMs - startMs).coerceAtLeast(0)
}

object StatusSplitPlanner {
    fun planSegments(durationMs: Long, chunkDurationMs: Long): List<SegmentRange> {
        if (durationMs <= 0L || chunkDurationMs <= 0L) return emptyList()
        if (durationMs <= chunkDurationMs) return listOf(SegmentRange(0, durationMs))
        val ranges = mutableListOf<SegmentRange>()
        var start = 0L
        while (start < durationMs) {
            val remaining = durationMs - start
            val end = if (remaining <= chunkDurationMs + 800L) durationMs else start + chunkDurationMs
            ranges += SegmentRange(start, end)
            start = end
        }
        return ranges
    }
}

object StatusSplitterEngine {
    /** Keyframe-aligned stream copy. Call off the main thread; callers should retry with Media3 clipping on failure. */
    fun fastSplit(context: Context, uri: Uri, segment: SegmentRange, output: File): File {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            extractor.setDataSource(context, uri, null)
            val trackMap = IntArray(extractor.trackCount) { -1 }
            var videoTrack = -1
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                trackMap[i] = i
                if (mime.startsWith("video/")) videoTrack = i
            }
            check(videoTrack >= 0) { "No video track" }
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputMap = IntArray(extractor.trackCount) { -1 }
            for (i in 0 until extractor.trackCount) if (trackMap[i] >= 0) outputMap[i] = muxer.addTrack(extractor.getTrackFormat(i))
            val retriever = MediaMetadataRetriever()
            val rotation = try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } finally {
                retriever.release()
            }
            if (rotation in listOf(0, 90, 180, 270)) muxer.setOrientationHint(rotation)
            val requestedStart = segment.startMs * 1000L
            val endUs = segment.endMs * 1000L
            extractor.selectTrack(videoTrack)
            extractor.seekTo(requestedStart, MediaExtractor.SEEK_TO_NEXT_SYNC)
            var baseUs = extractor.sampleTime.coerceAtLeast(requestedStart)
            if (baseUs < 0) baseUs = requestedStart
            extractor.unselectTrack(videoTrack)
            muxer.start()
            started = true
            val maxBuffer = (0 until extractor.trackCount)
                .mapNotNull { i -> runCatching { extractor.getTrackFormat(i).getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrNull() }
                .maxOrNull()?.coerceAtMost(32 * 1024 * 1024) ?: (2 * 1024 * 1024)
            val buffer = java.nio.ByteBuffer.allocateDirect(maxBuffer.coerceAtLeast(256 * 1024))
            val info = MediaCodec.BufferInfo()
            var videoSamples = 0
            for (i in trackMap.indices) {
                if (outputMap[i] < 0) continue
                extractor.selectTrack(i)
                extractor.seekTo(baseUs, if (i == videoTrack) MediaExtractor.SEEK_TO_CLOSEST_SYNC else MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                while (extractor.sampleTime >= 0) {
                    val sampleTime = extractor.sampleTime
                    if (sampleTime >= endUs) break
                    if (sampleTime >= baseUs) {
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        if (size > 0) {
                            val sampleFlags = extractor.sampleFlags
                            val codecFlags = (if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) or
                                (if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) MediaCodec.BUFFER_FLAG_PARTIAL_FRAME else 0)
                            info.set(0, size, sampleTime - baseUs, codecFlags)
                            muxer.writeSampleData(outputMap[i], buffer, info)
                            if (i == videoTrack) videoSamples++
                        }
                    }
                    if (!extractor.advance()) break
                }
                extractor.unselectTrack(i)
            }
            check(videoSamples > 0) { "No video frames in segment" }
            return output
        } catch (e: Exception) {
            output.delete()
            throw e
        } finally {
            if (started) runCatching { muxer?.stop() }
            muxer?.release()
            extractor.release()
        }
    }
}

enum class CompressionPreset { WHATSAPP_OPTIMAL, SPACE_SAVER, CUSTOM }

data class CompressionPlan(val targetBytes: Long, val videoBitrate: Int, val audioBitrate: Int, val targetHeight: Int, val savedPercent: Int)

object CompressionCalculator {
    fun calculate(durationMs: Long, originalSizeBytes: Long, width: Int, height: Int, preset: CompressionPreset, customTargetMb: Float): CompressionPlan {
        val original = originalSizeBytes.coerceAtLeast(1)
        val target = when (preset) {
            CompressionPreset.WHATSAPP_OPTIMAL -> minOf(original, 15L * 1024 * 1024)
            CompressionPreset.SPACE_SAVER -> (original * .30).toLong().coerceAtLeast(1)
            CompressionPreset.CUSTOM -> (customTargetMb.coerceIn(2f, 100f) * 1024 * 1024).toLong().coerceAtMost(original)
        }
        val audio = 128_000
        val seconds = durationMs.coerceAtLeast(1) / 1000.0
        val bitrate = ((target * 8.0 / seconds) - audio).toLong().coerceIn(200_000, 40_000_000).toInt()
        val sourceShortEdge = minOf(maxOf(width, 1), maxOf(height, 1))
        val safeWidth = maxOf(width, 1)
        val safeHeight = maxOf(height, 1)
        val pixelFloor = bitrate / (safeWidth.toDouble() * safeHeight * 30.0)
        val heightLimit = when {
            pixelFloor < .018 -> 360
            pixelFloor < .035 -> 480
            pixelFloor < .065 -> 720
            else -> 1080
        }
        val selectedHeight = listOf(1080, 720, 480, 360).firstOrNull { it <= sourceShortEdge && it <= heightLimit }
            ?: minOf(sourceShortEdge, 360)
        return CompressionPlan(target, bitrate, audio, selectedHeight, (((original - target).coerceAtLeast(0) * 100) / original).toInt())
    }

    /** Scales so the short edge matches [targetShortEdge] while preserving orientation and keeping even codec dimensions. */
    fun outputDimensions(width: Int, height: Int, targetShortEdge: Int): Pair<Int, Int> {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val shortEdge = targetShortEdge.coerceAtLeast(2)
        fun even(value: Double): Int = ((value.toInt().coerceAtLeast(2)) / 2) * 2
        return if (h >= w) {
            val outW = even(shortEdge.toDouble())
            val outH = even(shortEdge.toDouble() * h / w)
            outW to outH
        } else {
            val outH = even(shortEdge.toDouble())
            val outW = even(shortEdge.toDouble() * w / h)
            outW to outH
        }
    }
}

object FrameGrabberEngine {
    fun capture(context: Context, uri: Uri, positionMs: Long, png: Boolean, destination: File? = null): File {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val bitmap = retriever.getFrameAtTime(positionMs.coerceAtLeast(0) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: error("Unable to capture frame")
            val file = destination ?: File(context.cacheDir, "frame_${System.currentTimeMillis()}.${if (png) "png" else "jpg"}")
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 96, it) }
            bitmap.recycle()
            file
        } finally {
            retriever.release()
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object Media3Export {
    suspend fun export(
        context: Context,
        uri: Uri,
        output: File,
        removeVideo: Boolean = false,
        removeAudio: Boolean = false,
        startMs: Long? = null,
        endMs: Long? = null,
        effects: List<Effect> = emptyList(),
        videoBitrate: Int? = null,
        audioProcessors: List<AudioProcessor> = emptyList(),
    ): File = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            val clipping = if (startMs != null && endMs != null) {
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
            } else MediaItem.ClippingConfiguration.UNSET
            val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(clipping).build()
            val edited = EditedMediaItem.Builder(item)
                .setRemoveVideo(removeVideo)
                .setRemoveAudio(removeAudio)
                .setEffects(androidx.media3.transformer.Effects(audioProcessors, effects))
                .build()
            val mainLooper = Looper.getMainLooper()
            val builder = Transformer.Builder(context).setLooper(mainLooper).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (continuation.isActive) continuation.resume(output)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    if (continuation.isActive) continuation.resumeWithException(exportException)
                }
            })
            if (videoBitrate != null) {
                builder.setEncoderFactory(
                    DefaultEncoderFactory.Builder(context)
                        .setEnableFallback(true)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(videoBitrate).build())
                        .build(),
                )
            }
            val transformer = builder.build()
            continuation.invokeOnCancellation {
                val cancel = Runnable { runCatching { transformer.cancel() }; output.delete() }
                if (Looper.myLooper() == mainLooper) cancel.run() else Handler(mainLooper).post(cancel)
            }
            try {
                if (continuation.isActive) transformer.start(edited, output.absolutePath)
            } catch (e: Exception) {
                output.delete()
                if (continuation.isActive) continuation.resumeWithException(e)
            }
        }
    }

    suspend fun replaceAudio(context: Context, videoUri: Uri, audioUri: Uri, durationMs: Long, output: File): File =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                val video = EditedMediaItem.Builder(MediaItem.fromUri(videoUri)).setRemoveAudio(true).build()
                val audioItem = MediaItem.Builder().setUri(audioUri)
                    .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(durationMs).build())
                    .build()
                val audio = EditedMediaItem.Builder(audioItem).setRemoveVideo(true).build()
                val composition = Composition.Builder(
                    EditedMediaItemSequence.Builder(video).build(),
                    EditedMediaItemSequence.Builder(audio).setIsLooping(true).build(),
                ).build()
                val mainLooper = Looper.getMainLooper()
                val transformer = Transformer.Builder(context).setLooper(mainLooper).addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (continuation.isActive) continuation.resume(output)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (continuation.isActive) continuation.resumeWithException(exportException)
                    }
                }).build()
                continuation.invokeOnCancellation {
                    val cancel = Runnable { runCatching { transformer.cancel() }; output.delete() }
                    if (Looper.myLooper() == mainLooper) cancel.run() else Handler(mainLooper).post(cancel)
                }
                try {
                    if (continuation.isActive) transformer.start(composition, output.absolutePath)
                } catch (e: Exception) {
                    output.delete()
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VerticalBlurEngine {
    fun verticalEffect(width: Int, style: VerticalBackgroundStyle = VerticalBackgroundStyle.BLURRED_VIDEO): List<Effect> =
        listOf(BlurBackground9x16GlEffect(width, style))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VideoCompressorEngine {
    suspend fun compress(
        context: Context,
        uri: Uri,
        output: File,
        plan: CompressionPlan,
        sourceWidth: Int = 1920,
        sourceHeight: Int = 1080,
    ): File {
        val (outW, outH) = CompressionCalculator.outputDimensions(sourceWidth, sourceHeight, plan.targetHeight)
        return Media3Export.export(
            context,
            uri,
            output,
            effects = listOf(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT)),
            videoBitrate = plan.videoBitrate,
        )
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object QuickEditEngine {
    fun speedEffect(speed: Float): List<Effect> = listOf(SpeedChangeEffect(speed.coerceIn(.5f, 2f)))
    fun speedAudioProcessor(speed: Float): List<AudioProcessor> =
        listOf(SonicAudioProcessor().apply { setSpeed(speed.coerceIn(.5f, 2f)) })
}
