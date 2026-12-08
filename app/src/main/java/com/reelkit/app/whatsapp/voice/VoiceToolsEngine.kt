package com.reelkit.app.whatsapp.voice

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.reelkit.app.tools.AudioTranscoder
import com.reelkit.app.tools.Media3Export
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.coroutines.resume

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
