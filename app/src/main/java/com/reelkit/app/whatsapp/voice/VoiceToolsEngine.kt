package com.reelkit.app.whatsapp.voice

import android.content.Context
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.Surface
import com.reelkit.app.tools.AudioTranscoder
import com.reelkit.app.tools.Media3Export
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.sin

data class BatchConvertResult(
    val uri: Uri,
    val output: File?,
    val error: String? = null,
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object VoiceToolsEngine {
    suspend fun convertBatch(context: Context, uris: List<Uri>, outputDir: File, mp3: Boolean): List<BatchConvertResult> = withContext(Dispatchers.IO) {
        outputDir.mkdirs()
        uris.mapIndexed { index, uri ->
            val output = File(outputDir, "voice_${System.currentTimeMillis()}_$index.${if (mp3) "mp3" else "m4a"}")
            try {
                val duration = audioDurationMs(context, uri)
                val produced = if (mp3) {
                    AudioTranscoder.transcodeToMp3(context, uri, output, 0L, duration)
                } else {
                    AudioTranscoder.transcodeToM4a(context, uri, output, 0L, duration)
                }
                BatchConvertResult(uri = uri, output = produced)
            } catch (c: CancellationException) {
                output.delete()
                throw c
            } catch (e: Exception) {
                output.delete()
                BatchConvertResult(uri = uri, output = null, error = e.message ?: "Conversion failed")
            }
        }
    }

    suspend fun convert(context: Context, uri: Uri, output: File, mp3: Boolean): File {
        val duration = audioDurationMs(context, uri)
        return if (mp3) AudioTranscoder.transcodeToMp3(context, uri, output, 0, duration)
        else AudioTranscoder.transcodeToM4a(context, uri, output, 0, duration)
    }

    suspend fun merge(
        context: Context,
        uris: List<Uri>,
        output: File,
        onProgress: ((Float) -> Unit)? = null,
    ): File = withTimeout(120_000L) {
        withContext(Dispatchers.Main.immediate) {
            require(uris.size >= 2)
            kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                output.parentFile?.mkdirs()
                val items = uris.map { androidx.media3.transformer.EditedMediaItem.Builder(androidx.media3.common.MediaItem.fromUri(it)).setRemoveVideo(true).build() }
                val sequence = androidx.media3.transformer.EditedMediaItemSequence.Builder(items).build()
                val main = Looper.getMainLooper()
                val mainHandler = Handler(main)
                var pollRunnable: Runnable? = null
                val transformer = androidx.media3.transformer.Transformer.Builder(context).setLooper(main)
                    .addListener(object : androidx.media3.transformer.Transformer.Listener {
                        override fun onCompleted(c: androidx.media3.transformer.Composition, r: androidx.media3.transformer.ExportResult) {
                            pollRunnable?.let { mainHandler.removeCallbacks(it) }
                            if (continuation.isActive) {
                                onProgress?.invoke(1f)
                                continuation.resume(output)
                            }
                        }

                        override fun onError(
                            c: androidx.media3.transformer.Composition,
                            r: androidx.media3.transformer.ExportResult,
                            e: androidx.media3.transformer.ExportException,
                        ) {
                            pollRunnable?.let { mainHandler.removeCallbacks(it) }
                            if (continuation.isActive) {
                                output.delete()
                                continuation.resumeWith(Result.failure(e))
                            }
                        }
                    }).build()
                continuation.invokeOnCancellation {
                    val cancel = Runnable {
                        pollRunnable?.let { mainHandler.removeCallbacks(it) }
                        runCatching { transformer.cancel() }
                        output.delete()
                    }
                    if (Looper.myLooper() == main) cancel.run() else mainHandler.post(cancel)
                }
                try {
                    if (continuation.isActive) {
                        transformer.start(androidx.media3.transformer.Composition.Builder(sequence).build(), output.absolutePath)
                        pollRunnable = Media3Export.startProgressPolling(mainHandler, transformer, { continuation.isActive }, onProgress) {
                            if (continuation.isActive) {
                                runCatching { transformer.cancel() }
                                output.delete()
                                if (continuation.isActive) continuation.resumeWith(Result.failure(java.util.concurrent.TimeoutException("Audio merge stalled or exceeded its time limit")))
                            }
                        }
                    }
                } catch (e: Exception) {
                    pollRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (continuation.isActive) {
                        output.delete()
                        continuation.resumeWith(Result.failure(e))
                    }
                }
            }
        }
    }

    suspend fun extractWaveform(context: Context, uri: Uri, bars: Int = 60) = AudioTranscoder.extractPcmWaveform(context, uri, bars)

    internal fun audioDurationMs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        val retrieverDuration = try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        if (retrieverDuration != null && retrieverDuration > 0L) return retrieverDuration

        val extractor = MediaExtractor()
        val extractorDuration = try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).firstNotNullOfOrNull { idx ->
                val fmt = extractor.getTrackFormat(idx)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    fmt.getLong(MediaFormat.KEY_DURATION) / 1_000L
                } else null
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
        if (extractorDuration != null && extractorDuration > 0L) return extractorDuration

        val player = MediaPlayer()
        val playerDuration = try {
            player.setDataSource(context, uri)
            player.prepare()
            player.duration.toLong()
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { player.release() }
        }
        if (playerDuration > 0L) return playerDuration

        error("Could not determine audio duration")
    }
}

object AudiogramRenderer {
    val themes = listOf("Obsidian Coral", "Electric Violet", "Emerald Wave", "Sunset Gold", "Ocean Cyan")

    suspend fun waveform(context: Context, uri: Uri, bars: Int = 60) = AudioTranscoder.extractPcmWaveform(context, uri, bars)

    suspend fun render(
        context: Context,
        uri: Uri,
        output: File,
        square: Boolean = false,
        theme: Int = 0,
        title: String = "ReelKit",
    ): File = withContext(Dispatchers.Default) {
        val duration = VoiceToolsEngine.audioDurationMs(context, uri).coerceIn(1_000L, 180_000L)

        val width = 720
        val height = if (square) 720 else 1280
        val fps = 20
        val frameCount = (duration * fps / 1000).toInt().coerceAtLeast(1)
        val bars = AudioTranscoder.extractPcmWaveform(context, uri, 72)
        val video = File(context.cacheDir, "audiogram_video_${System.nanoTime()}.mp4")
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
        }

        var codec: MediaCodec? = null
        var surface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var track = -1
        var encodedFrameIndex = 0L
        val info = MediaCodec.BufferInfo()
        val colors = arrayOf(
            intArrayOf(0xFF10121A.toInt(), 0xFFFF6B6B.toInt()),
            intArrayOf(0xFF17132F.toInt(), 0xFF8C7CFF.toInt()),
            intArrayOf(0xFF092B27.toInt(), 0xFF1DD1A1.toInt()),
            intArrayOf(0xFF38210D.toInt(), 0xFFFFC857.toInt()),
            intArrayOf(0xFF08283D.toInt(), 0xFF48DBFB.toInt()),
        )[theme.coerceIn(0, 4)]
        val bgPaint = Paint().apply {
            shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), colors[0], colors[1], Shader.TileMode.CLAMP)
        }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEEFFFFFF.toInt(); strokeWidth = 6f }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            textAlign = Paint.Align.CENTER
        }
        val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); textSize = 24f }
        val safeTitle = title.ifBlank { "ReelKit" }
        val displayTitle = TextUtils.ellipsize(safeTitle, TextPaint(titlePaint), width - 80f, TextUtils.TruncateAt.END).toString()
        val totalTimeText = "${duration / 60000}:${((duration / 1000) % 60).toString().padStart(2, '0')}"

        fun drainEncoder(waitForEos: Boolean) {
            val encoder = codec ?: return
            val m = muxer ?: return
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (true) {
                if (waitForEos) check(SystemClock.elapsedRealtime() < deadline) { "Audiogram encoder timed out" }
                val ix = encoder.dequeueOutputBuffer(info, if (waitForEos) 10_000 else 0)
                when {
                    ix == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            track = m.addTrack(encoder.outputFormat)
                            m.start()
                            muxerStarted = true
                        }
                    }
                    ix >= 0 -> {
                        try {
                            encoder.getOutputBuffer(ix)?.let { buf ->
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxerStarted) {
                                    // Deterministic timestamps without wall-clock sleeps.
                                    info.presentationTimeUs = encodedFrameIndex++ * 1_000_000L / fps
                                    buf.position(info.offset)
                                    buf.limit(info.offset + info.size)
                                    m.writeSampleData(track, buf, info)
                                }
                            }
                        } finally {
                            encoder.releaseOutputBuffer(ix, false)
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                    else -> if (!waitForEos) break
                }
            }
        }

        try {
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = codec.createInputSurface()
            surface = inputSurface
            codec.start()
            muxer = MediaMuxer(video.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            for (i in 0 until frameCount) {
                currentCoroutineContext().ensureActive()
                val canvas = inputSurface.lockCanvas(null) ?: error("Audiogram encoder surface unavailable")
                try {
                    val progressRatio = i.toFloat() / frameCount.coerceAtLeast(1)
                    val activeBar = (progressRatio * bars.size).toInt()
                    val ms = i * 1000L / fps
                    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
                    val base = height * 0.55f
                    bars.forEachIndexed { b, amp ->
                        val x = 40f + b * (width - 80f) / bars.size
                        val sec = ms / 1000f
                        val pulse = (0.55f + 0.45f * sin(sec * 8.5f + b * 0.45f)).toFloat()
                        val h = (amp * height * 0.18f * pulse).coerceAtLeast(4f)
                        barPaint.color = if (b <= activeBar) 0xFFFFFFFF.toInt() else 0x80FFFFFF.toInt()
                        canvas.drawLine(x, base - h, x, base + h, barPaint)
                    }
                    canvas.drawText(displayTitle, width / 2f, 80f, titlePaint)
                    canvas.drawText(
                        "${ms / 60000}:${((ms / 1000) % 60).toString().padStart(2, '0')} / $totalTimeText",
                        40f,
                        height - 40f,
                        timePaint,
                    )
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drainEncoder(false)
            }

            codec.signalEndOfInputStream()
            drainEncoder(true)

            runCatching { codec.stop() }
            codec.release()
            codec = null
            surface.release()
            surface = null
            if (muxerStarted) runCatching { muxer.stop() }
            muxer.release()
            muxer = null
            muxerStarted = false

            return@withContext Media3Export.replaceAudio(context, Uri.fromFile(video), uri, duration, output)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { surface?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            video.delete()
        }
    }
}
