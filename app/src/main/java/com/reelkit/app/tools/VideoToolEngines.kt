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
import android.os.SystemClock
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
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Uses monotonic time; unavailable or unchanged progress does not extend the stall deadline. */
internal class Media3StallWatchdog(
    private val stallTimeoutMs: Long = 90_000L,
    private val hardCapMs: Long = 20 * 60_000L,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val startedAt = clock()
    private var lastMovementAt = startedAt
    private var highestProgress = 0

    fun isTimedOut(progress: Int?): Boolean {
        val now = clock()
        if (now - startedAt >= hardCapMs || now - lastMovementAt >= stallTimeoutMs) return true
        if (progress != null && progress > highestProgress) {
            highestProgress = progress
            lastMovementAt = now
        }
        return false
    }
}

/** Adopts a strictly smaller second pass without truncating a valid first pass. */
internal fun replaceOutputPreservingPassOne(pass1File: File, candidateFile: File?, outputFile: File): Boolean {
    require(pass1File.isFile && pass1File.length() > 0L) { "First compression pass is empty" }
    val adoptCandidate = candidateFile != null && candidateFile.isFile &&
        candidateFile.length() in 1L until pass1File.length()
    val selected = if (adoptCandidate) requireNotNull(candidateFile) else pass1File
    if (selected.canonicalFile == outputFile.canonicalFile) return adoptCandidate
    outputFile.parentFile?.mkdirs()
    // Stage beside the destination so the replacement stays on the same filesystem.
    val staged = File.createTempFile("compress_", ".tmp", outputFile.absoluteFile.parentFile)
    try {
        selected.copyTo(staged, overwrite = true)
        try {
            Files.move(staged.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.io.IOException) {
            Files.move(staged.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        staged.delete()
    }
    return adoptCandidate
}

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
            val end = minOf(durationMs, start + chunkDurationMs)
            ranges += SegmentRange(start, end)
            start = end
        }
        return ranges
    }
}

object StatusSplitterEngine {
    private val ALLOWED_VIDEO_MIMES = setOf("video/avc", "video/hevc", "video/mp4v-es", "video/3gpp")
    private val ALLOWED_AUDIO_MIMES = setOf("audio/mp4a-latm", "audio/amr-nb", "audio/amr-wb")

    internal fun isMonotonicVideoPts(prevRawUs: Long, currentRawUs: Long): Boolean =
        prevRawUs == Long.MIN_VALUE || currentRawUs > prevRawUs

    /** Interleaved keyframe-aligned stream copy with post-mux decode verification. Call off main thread. */
    suspend fun fastSplit(context: Context, uri: Uri, segment: SegmentRange, output: File): File {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            extractor.setDataSource(context, uri, null)
            var videoTrack = -1
            var audioTrack = -1
            var videoMime: String? = null
            var audioMime: String? = null
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = i
                    videoMime = mime
                } else if (mime.startsWith("audio/") && audioTrack < 0) {
                    audioTrack = i
                    audioMime = mime
                }
            }
            check(videoTrack >= 0) { "No video track" }
            require(videoMime in ALLOWED_VIDEO_MIMES) { "Unsupported video codec for fast copy: $videoMime" }
            if (audioTrack >= 0) {
                require(audioMime in ALLOWED_AUDIO_MIMES) { "Unsupported audio codec for fast copy: $audioMime" }
            }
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
                currentCoroutineContext().ensureActive()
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
            var lastRawVideoTimeUs = Long.MIN_VALUE
            var lastAudioPtsUs = -1L

            while (extractor.sampleTrackIndex >= 0) {
                currentCoroutineContext().ensureActive()
                if (Thread.currentThread().isInterrupted) throw InterruptedException("Cancelled")
                val track = extractor.sampleTrackIndex
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0L) break
                if (track == videoTrack && sampleTime >= endUs) break
                val muxTrack = outputMap.getOrElse(track) { -1 }
                if (muxTrack >= 0 && sampleTime < endUs) {
                    if (track != videoTrack && sampleTime < baseUs) {
                        if (!extractor.advance()) break
                        continue
                    }
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size > 0) {
                        val sampleFlags = extractor.sampleFlags
                        val isSync = (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        if (track == videoTrack && videoSamples == 0) {
                            check(isSync) { "First video sample is not sync" }
                        }
                        val relPtsUs = if (track == videoTrack) {
                            check(isMonotonicVideoPts(lastRawVideoTimeUs, sampleTime)) {
                                "Non-monotonic video PTS (B-frames); falling back to re-encode"
                            }
                            lastRawVideoTimeUs = sampleTime
                            (sampleTime - baseUs).coerceAtLeast(0L)
                        } else {
                            val audioPts = sampleTime - baseUs
                            if (audioPts <= lastAudioPtsUs) {
                                if (!extractor.advance()) break
                                continue
                            }
                            lastAudioPtsUs = audioPts
                            audioPts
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
            check(videoSamples >= 3) { "Insufficient video frames in segment ($videoSamples)" }
            muxer.stop()
            started = false
            muxer.release()
            muxer = null

            val verifier = MediaMetadataRetriever()
            try {
                verifier.setDataSource(output.absolutePath)
                val outDurMs = verifier.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val keyframeLeadMs = (requestedStart - baseUs).coerceAtLeast(0L) / 1000L
                val maxAllowedDurMs = segment.durationMs + keyframeLeadMs + 1_500L
                val firstFrame = verifier.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                val midFrame = verifier.getFrameAtTime((outDurMs / 2L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                val valid = outDurMs >= 150L && outDurMs <= maxAllowedDurMs && firstFrame != null && midFrame != null
                firstFrame?.recycle()
                midFrame?.recycle()
                check(valid) { "Segment verification failed (duration=${outDurMs}ms, max=${maxAllowedDurMs}ms)" }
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
    private const val MAX_EDGE_PX = 4096

    fun capture(context: Context, uri: Uri, positionMs: Long, png: Boolean, destination: File? = null): File {
        val retriever = MediaMetadataRetriever()
        var bitmap: Bitmap? = null
        var rotated: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            retriever.setDataSource(context, uri)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val timeUs = positionMs.coerceAtLeast(0L) * 1000L
            val orientedW = if (rotation == 90 || rotation == 270) rawH else rawW
            val orientedH = if (rotation == 90 || rotation == 270) rawW else rawH

            bitmap = if (android.os.Build.VERSION.SDK_INT >= 27 && orientedW > 0 && orientedH > 0) {
                val (targetW, targetH) = scaledDimensions(orientedW, orientedH, MAX_EDGE_PX)
                retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, targetW, targetH)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
            } ?: error("Unable to capture frame")

            var active = bitmap
            // Some decoders return un-rotated raw dimensions; apply rotation only if orientation still differs from metadata.
            if (rotation in listOf(90, 180, 270) && orientedW > 0 && orientedH > 0 &&
                (orientedW > orientedH) != (active.width > active.height)
            ) {
                val matrix = android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }
                rotated = Bitmap.createBitmap(active, 0, 0, active.width, active.height, matrix, true)
                active = rotated
            }
            val longest = maxOf(active.width, active.height)
            if (longest > MAX_EDGE_PX) {
                val (dstW, dstH) = scaledDimensions(active.width, active.height, MAX_EDGE_PX)
                scaled = Bitmap.createScaledBitmap(active, dstW, dstH, true)
                active = scaled
            }

            val file = destination ?: File(context.cacheDir, "frame_${System.currentTimeMillis()}.${if (png) "png" else "jpg"}")
            file.parentFile?.mkdirs()
            val encodedOk = FileOutputStream(file).use {
                active.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 96, it)
            }
            if (!encodedOk || !file.isFile || file.length() <= 0L) {
                file.delete()
                error("Failed to encode frame")
            }
            file
        } finally {
            scaled?.recycle()
            if (rotated != null && rotated !== scaled) rotated.recycle()
            if (bitmap != null && bitmap !== rotated && bitmap !== scaled) bitmap.recycle()
            retriever.release()
        }
    }

    private fun scaledDimensions(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        val longest = maxOf(width, height)
        if (longest <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / longest.toDouble()
        return ((width * scale).toInt().coerceAtLeast(1)) to ((height * scale).toInt().coerceAtLeast(1))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object Media3Export {
    internal fun startProgressPolling(
        handler: Handler,
        transformer: Transformer,
        isActive: () -> Boolean,
        onProgress: ((Float) -> Unit)?,
        onTimeout: () -> Unit,
    ): Runnable {
        val holder = ProgressHolder()
        val watchdog = Media3StallWatchdog()
        val poll = object : Runnable {
            override fun run() {
                if (!isActive()) return
                val state = runCatching { transformer.getProgress(holder) }.getOrNull()
                val progress = holder.progress.takeIf { state == Transformer.PROGRESS_STATE_AVAILABLE }
                if (watchdog.isTimedOut(progress)) {
                    onTimeout()
                    return
                }
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress?.invoke((holder.progress / 100f).coerceIn(0f, 0.99f))
                }
                handler.postDelayed(this, 250L)
            }
        }
        handler.post(poll)
        return poll
    }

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
        onProgress: ((Float) -> Unit)? = null,
    ): File = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            output.parentFile?.mkdirs()
            val clipping = if (startMs != null || endMs != null) {
                MediaItem.ClippingConfiguration.Builder().apply {
                    if (startMs != null) setStartPositionMs(startMs.coerceAtLeast(0L))
                    if (endMs != null) setEndPositionMs(endMs.coerceAtLeast(0L))
                }.build()
            } else MediaItem.ClippingConfiguration.UNSET
            val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(clipping).build()
            val edited = EditedMediaItem.Builder(item)
                .setRemoveVideo(removeVideo)
                .setRemoveAudio(removeAudio)
                .setEffects(androidx.media3.transformer.Effects(audioProcessors, effects))
                .build()
            val mainLooper = Looper.getMainLooper()
            val mainHandler = Handler(mainLooper)
            var pollRunnable: Runnable? = null
            val builder = Transformer.Builder(context).setLooper(mainLooper).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    pollRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (continuation.isActive) {
                        onProgress?.invoke(1f)
                        continuation.resume(output)
                    }
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    pollRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (continuation.isActive) {
                        output.delete()
                        continuation.resumeWithException(exportException)
                    }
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
                val cancel = Runnable {
                    pollRunnable?.let { mainHandler.removeCallbacks(it) }
                    runCatching { transformer.cancel() }
                    output.delete()
                }
                if (Looper.myLooper() == mainLooper) cancel.run() else mainHandler.post(cancel)
            }
            try {
                if (continuation.isActive) {
                    transformer.start(edited, output.absolutePath)
                    pollRunnable = startProgressPolling(mainHandler, transformer, { continuation.isActive }, onProgress) {
                        if (continuation.isActive) {
                            runCatching { transformer.cancel() }
                            output.delete()
                            if (continuation.isActive) continuation.resumeWithException(TimeoutException("Media export stalled or exceeded its time limit"))
                        }
                    }
                }
            } catch (e: Exception) {
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                if (continuation.isActive) {
                    output.delete()
                    continuation.resumeWithException(e)
                }
            }
        }
    }

    suspend fun replaceAudio(
        context: Context,
        videoUri: Uri,
        audioUri: Uri,
        durationMs: Long,
        output: File,
        onProgress: ((Float) -> Unit)? = null,
    ): File =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                output.parentFile?.mkdirs()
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
                val mainHandler = Handler(mainLooper)
                var pollRunnable: Runnable? = null
                val transformer = Transformer.Builder(context).setLooper(mainLooper).addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (continuation.isActive) {
                            onProgress?.invoke(1f)
                            continuation.resume(output)
                        }
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        if (continuation.isActive) {
                            output.delete()
                            continuation.resumeWithException(exportException)
                        }
                    }
                }).build()
                continuation.invokeOnCancellation {
                    val cancel = Runnable {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        runCatching { transformer.cancel() }
                        output.delete()
                    }
                    if (Looper.myLooper() == mainLooper) cancel.run() else mainHandler.post(cancel)
                }
                try {
                    if (continuation.isActive) {
                        transformer.start(composition, output.absolutePath)
                        pollRunnable = startProgressPolling(mainHandler, transformer, { continuation.isActive }, onProgress) {
                            if (continuation.isActive) {
                                runCatching { transformer.cancel() }
                                output.delete()
                                if (continuation.isActive) continuation.resumeWithException(TimeoutException("Audio replacement stalled or exceeded its time limit"))
                            }
                        }
                    }
                } catch (e: Exception) {
                    pollRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (continuation.isActive) {
                        output.delete()
                        continuation.resumeWithException(e)
                    }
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
    fun shouldRunPassTwo(actualBytes: Long, targetBytes: Long, originalBytes: Long): Boolean {
        if (targetBytes > 0L) {
            return actualBytes > (targetBytes * 1.10).toLong()
        }
        return originalBytes > 0L && actualBytes > (originalBytes * 0.90).toLong()
    }

    internal fun canDirectCopyForWhatsApp(
        preset: CompressionPreset,
        sizeBytes: Long,
        videoMime: String?,
        audioMime: String?,
    ): Boolean = preset == CompressionPreset.WHATSAPP_OPTIMAL &&
        sizeBytes in 1L..(15L * 1024 * 1024) &&
        videoMime == "video/avc" &&
        (audioMime == null || audioMime == "audio/mp4a-latm")

    internal fun shouldApplyFrameDrop(targetFps: Int, sourceFps: Float?): Boolean =
        targetFps >= 12 && (targetFps < 30 || (sourceFps != null && sourceFps > targetFps + 1f))

    internal fun shouldRetryWithoutCbr(error: Throwable): Boolean = when (error) {
        is CancellationException,
        is java.io.IOException,
        is SecurityException,
        is OutOfMemoryError,
        -> false
        is ExportException -> error.errorCode in setOf(
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
            ExportException.ERROR_CODE_ENCODING_FAILED,
            ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED,
        )
        is IllegalArgumentException,
        is IllegalStateException,
        -> true
        else -> false
    }

    suspend fun compress(
        context: Context,
        uri: Uri,
        output: File,
        plan: CompressionPlan,
        sourceWidth: Int = 1920,
        sourceHeight: Int = 1080,
        originalSizeBytes: Long = 0L,
        sourceFps: Float? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): File {
        suspend fun runPass(
            dest: File,
            heightLimit: Int,
            videoBps: Int,
            audioBps: Int,
            fps: Int,
            passProgress: ((Float) -> Unit)?,
        ): File {
            val (outW, outH) = CompressionCalculator.outputDimensions(sourceWidth, sourceHeight, heightLimit)
            val effects = buildList {
                add(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT))
                if (shouldApplyFrameDrop(fps, sourceFps)) {
                    add(FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()))
                }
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
                    onProgress = passProgress,
                )
            } catch (c: CancellationException) {
                dest.delete()
                throw c
            } catch (e: Exception) {
                dest.delete()
                if (!shouldRetryWithoutCbr(e)) throw e
                Media3Export.export(
                    context = context,
                    uri = uri,
                    output = dest,
                    effects = effects,
                    videoBitrate = videoBps,
                    audioBitrate = audioBps,
                    preferCbr = false,
                    onProgress = passProgress,
                )
            }
        }

        val pass1 = runPass(
            output,
            plan.targetHeight,
            plan.videoBitrate,
            plan.audioBitrate,
            plan.targetFps,
            passProgress = onProgress?.let { cb -> { p -> cb(p * 0.7f) } },
        )
        if (shouldRunPassTwo(pass1.length(), plan.targetBytes, originalSizeBytes)) {
            val pass2File = File(output.parentFile, "p2_${output.name}")
            val tightHeight = ((plan.targetHeight * 0.72f).toInt().coerceAtLeast(180) / 2) * 2
            val tightVideo = (plan.videoBitrate * 0.55f).toInt().coerceAtLeast(64_000)
            val pass2 = try {
                runPass(
                    pass2File,
                    tightHeight,
                    tightVideo,
                    48_000,
                    minOf(plan.targetFps, 20),
                    passProgress = onProgress?.let { cb -> { p -> cb(0.7f + p * 0.3f) } },
                )
            } catch (c: CancellationException) {
                pass2File.delete()
                throw c
            } catch (_: Exception) {
                pass2File.delete()
                null
            }
            try {
                withContext(Dispatchers.IO) { replaceOutputPreservingPassOne(pass1, pass2, output) }
            } finally {
                pass2File.delete()
            }
        }
        onProgress?.invoke(1f)
        return output
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object QuickEditEngine {
    fun speedEffect(speed: Float): List<Effect> = listOf(SpeedChangeEffect(speed.coerceIn(.5f, 2f)))
    fun speedAudioProcessor(speed: Float): List<AudioProcessor> =
        listOf(SonicAudioProcessor().apply { setSpeed(speed.coerceIn(.5f, 2f)) })
}
