package com.reelkit.app.tools

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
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
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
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
    /** Interleaved keyframe-aligned stream copy with post-mux decode verification. Call off main thread. */
    fun fastSplit(context: Context, uri: Uri, segment: SegmentRange, output: File): File {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            extractor.setDataSource(context, uri, null)
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i
                else if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = i
            }
            check(videoTrack >= 0) { "No video track" }
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputMap = IntArray(extractor.trackCount) { -1 }
            outputMap[videoTrack] = muxer.addTrack(extractor.getTrackFormat(videoTrack))
            if (audioTrack >= 0) {
                outputMap[audioTrack] = muxer.addTrack(extractor.getTrackFormat(audioTrack))
            }

            val retriever = MediaMetadataRetriever()
            val rotation = try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } finally {
                retriever.release()
            }
            if (rotation in listOf(0, 90, 180, 270)) muxer.setOrientationHint(rotation)

            val requestedStart = segment.startMs.coerceAtLeast(0L) * 1000L
            val endUs = segment.endMs * 1000L
            extractor.selectTrack(videoTrack)
            if (audioTrack >= 0) extractor.selectTrack(audioTrack)
            extractor.seekTo(
                requestedStart,
                if (requestedStart == 0L) MediaExtractor.SEEK_TO_PREVIOUS_SYNC else MediaExtractor.SEEK_TO_CLOSEST_SYNC,
            )

            // Advance until the first actual video sync keyframe so every segment begins on an IDR frame.
            while (extractor.sampleTrackIndex >= 0) {
                val track = extractor.sampleTrackIndex
                val flags = extractor.sampleFlags
                if (track == videoTrack && (flags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) break
                if (!extractor.advance()) break
            }
            check(extractor.sampleTrackIndex == videoTrack && (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                "No video sync frame found"
            }
            val baseUs = extractor.sampleTime
            check(baseUs in 0L until endUs) { "Sync frame out of segment range" }

            muxer.start()
            started = true
            val maxBuffer = listOfNotNull(
                runCatching { extractor.getTrackFormat(videoTrack).getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrNull(),
                if (audioTrack >= 0) runCatching { extractor.getTrackFormat(audioTrack).getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrNull() else null,
            ).maxOrNull()?.coerceAtMost(32 * 1024 * 1024) ?: (2 * 1024 * 1024)
            val buffer = java.nio.ByteBuffer.allocateDirect(maxBuffer.coerceAtLeast(256 * 1024))
            val info = MediaCodec.BufferInfo()
            var videoSamples = 0
            var lastAudioPtsUs = -1L

            while (extractor.sampleTrackIndex >= 0) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException("Cancelled")
                val track = extractor.sampleTrackIndex
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0L) break
                if (track == videoTrack && sampleTime >= endUs) break
                val muxTrack = outputMap.getOrElse(track) { -1 }
                if (muxTrack >= 0 && sampleTime < endUs) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size > 0) {
                        val sampleFlags = extractor.sampleFlags
                        val isSync = (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        if (track == videoTrack && videoSamples == 0) {
                            check(isSync) { "First video sample is not sync" }
                        }
                        var relPtsUs = (sampleTime - baseUs).coerceAtLeast(0L)
                        if (track != videoTrack) {
                            if (relPtsUs <= lastAudioPtsUs) relPtsUs = lastAudioPtsUs + 1L
                            lastAudioPtsUs = relPtsUs
                        }
                        val codecFlags = (if (isSync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) or
                            (if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) MediaCodec.BUFFER_FLAG_PARTIAL_FRAME else 0)
                        info.set(0, size, relPtsUs, codecFlags)
                        muxer.writeSampleData(muxTrack, buffer, info)
                        if (track == videoTrack) videoSamples++
                    }
                }
                if (!extractor.advance()) break
            }
            check(videoSamples >= 1) { "Insufficient video frames in segment" }
            muxer.stop()
            started = false
            muxer.release()
            muxer = null

            val verifier = MediaMetadataRetriever()
            try {
                verifier.setDataSource(output.absolutePath)
                val outDurMs = verifier.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val maxAllowedDurMs = segment.durationMs + 1_200L
                val firstFrame = verifier.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                val midFrame = verifier.getFrameAtTime((outDurMs / 2L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                val valid = outDurMs >= 150L && outDurMs <= maxAllowedDurMs && firstFrame != null && midFrame != null
                firstFrame?.recycle()
                midFrame?.recycle()
                check(valid) { "Segment verification failed (duration=${outDurMs}ms)" }
            } finally {
                verifier.release()
            }
            return output
        } catch (e: Exception) {
            output.delete()
            throw e
        } finally {
            if (started) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            extractor.release()
        }
    }
}

enum class CompressionPreset { WHATSAPP_OPTIMAL, SPACE_SAVER, CUSTOM }

data class CompressionPlan(
    val targetBytes: Long,
    val videoBitrate: Int,
    val audioBitrate: Int,
    val targetHeight: Int,
    val savedPercent: Int,
    val targetFps: Int = 30,
)

object CompressionCalculator {
    fun calculate(durationMs: Long, originalSizeBytes: Long, width: Int, height: Int, preset: CompressionPreset, customTargetMb: Float): CompressionPlan {
        val original = originalSizeBytes.coerceAtLeast(1)
        val target = when (preset) {
            CompressionPreset.WHATSAPP_OPTIMAL -> minOf(original, 15L * 1024 * 1024)
            CompressionPreset.SPACE_SAVER -> (original * .30).toLong().coerceAtLeast(1)
            CompressionPreset.CUSTOM -> (customTargetMb.coerceIn(2f, 100f) * 1024 * 1024).toLong().coerceAtMost(original)
        }
        val seconds = durationMs.coerceAtLeast(1) / 1000.0
        val targetTotalBps = (target * 8.0 / seconds).toLong()
        val audio = when {
            targetTotalBps < 220_000L -> 48_000
            targetTotalBps < 450_000L -> 64_000
            targetTotalBps < 900_000L -> 96_000
            else -> 128_000
        }
        val rawVideoBps = (targetTotalBps - audio).toLong()
        val originalCapBps = if (target < original) {
            ((original * 8.0 / seconds) * 0.85 - audio).toLong().coerceAtLeast(80_000L)
        } else {
            40_000_000L
        }
        val bitrate = minOf(rawVideoBps, originalCapBps).coerceIn(80_000L, 40_000_000L).toInt()
        val targetFps = if (bitrate < 350_000) 24 else 30
        val sourceShortEdge = minOf(maxOf(width, 1), maxOf(height, 1))
        val safeWidth = maxOf(width, 1)
        val safeHeight = maxOf(height, 1)
        val pixelFloor = bitrate / (safeWidth.toDouble() * safeHeight * targetFps.toDouble())
        val heightLimit = when {
            pixelFloor < .012 -> 240
            pixelFloor < .020 -> 360
            pixelFloor < .038 -> 480
            pixelFloor < .070 -> 720
            else -> 1080
        }
        val selectedHeight = listOf(1080, 720, 480, 360, 240).firstOrNull { it <= sourceShortEdge && it <= heightLimit }
            ?: minOf(sourceShortEdge, 240)
        return CompressionPlan(target, bitrate, audio, selectedHeight, (((original - target).coerceAtLeast(0) * 100) / original).toInt(), targetFps)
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
        audioBitrate: Int? = null,
        preferCbr: Boolean = false,
    ): File = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            output.parentFile?.mkdirs()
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
                    output.delete()
                    if (continuation.isActive) continuation.resumeWithException(exportException)
                }
            })
            if (videoBitrate != null || audioBitrate != null) {
                val encoderBuilder = DefaultEncoderFactory.Builder(context).setEnableFallback(true)
                if (videoBitrate != null) {
                    val vBuilder = VideoEncoderSettings.Builder()
                        .setBitrate(videoBitrate)
                        .setiFrameIntervalSeconds(2.5f)
                    if (preferCbr) {
                        vBuilder.setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    }
                    encoderBuilder.setRequestedVideoEncoderSettings(vBuilder.build())
                }
                if (audioBitrate != null) {
                    encoderBuilder.setRequestedAudioEncoderSettings(
                        AudioEncoderSettings.Builder().setBitrate(audioBitrate).build(),
                    )
                }
                builder.setEncoderFactory(encoderBuilder.build())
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
        originalSizeBytes: Long = 0L,
    ): File {
        suspend fun runPass(
            dest: File,
            heightLimit: Int,
            videoBps: Int,
            audioBps: Int,
            fps: Int,
        ): File {
            val (outW, outH) = CompressionCalculator.outputDimensions(sourceWidth, sourceHeight, heightLimit)
            val effects = buildList {
                add(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT))
                if (fps in 12..29) add(FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()))
            }
            return try {
                Media3Export.export(
                    context = context,
                    uri = uri,
                    output = dest,
                    effects = effects,
                    videoBitrate = videoBps,
                    audioBitrate = audioBps,
                    preferCbr = true,
                )
            } catch (c: CancellationException) {
                dest.delete()
                throw c
            } catch (_: Exception) {
                dest.delete()
                Media3Export.export(
                    context = context,
                    uri = uri,
                    output = dest,
                    effects = effects,
                    videoBitrate = videoBps,
                    audioBitrate = audioBps,
                    preferCbr = false,
                )
            }
        }

        val pass1 = runPass(output, plan.targetHeight, plan.videoBitrate, plan.audioBitrate, plan.targetFps)
        val missedOriginalReduction = originalSizeBytes > 0L && plan.targetBytes < originalSizeBytes && pass1.length() >= (originalSizeBytes * 0.95).toLong()
        val missedTargetCap = plan.targetBytes > 0L && pass1.length() > (plan.targetBytes * 1.05).toLong()
        if (missedOriginalReduction || missedTargetCap) {
            val pass2File = File(output.parentFile, "p2_${output.name}")
            val tightHeight = ((plan.targetHeight * 0.72f).toInt().coerceAtLeast(180) / 2) * 2
            val tightVideo = (plan.videoBitrate * 0.55f).toInt().coerceAtLeast(64_000)
            val pass2 = try {
                runPass(pass2File, tightHeight, tightVideo, 48_000, minOf(plan.targetFps, 20))
            } catch (c: CancellationException) {
                pass2File.delete()
                throw c
            } catch (_: Exception) {
                pass2File.delete()
                null
            }
            if (pass2 != null && pass2.exists() && pass2.length() > 0L && pass2.length() < pass1.length()) {
                withContext(Dispatchers.IO) { pass2.copyTo(output, overwrite = true) }
            }
            pass2File.delete()
        }
        return output
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object QuickEditEngine {
    fun speedEffect(speed: Float): List<Effect> = listOf(SpeedChangeEffect(speed.coerceIn(.5f, 2f)))
    fun speedAudioProcessor(speed: Float): List<AudioProcessor> =
        listOf(SonicAudioProcessor().apply { setSpeed(speed.coerceIn(.5f, 2f)) })
}
