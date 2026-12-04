package com.reelkit.app.tools

import android.content.Context
import android.media.AudioFormat as AndroidAudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import com.reelkit.app.R
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class UnsupportedMp3FormatException(message: String) : IllegalArgumentException(message)

object AudioTranscoder {
    private const val DECODER_STALL_TIMEOUT_MS = 10_000L

    /** Media3 emits AAC in an M4A container and preserves the requested trim range. */
    suspend fun transcodeToM4a(
        context: Context,
        uri: Uri,
        output: File,
        startMs: Long? = null,
        endMs: Long? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): File = Media3Export.export(context, uri, output, removeVideo = true, startMs = startMs, endMs = endMs, onProgress = onProgress)

    /** Decodes source audio to PCM and writes MPEG Layer III. Never falls back to an M4A file under an .mp3 name. */
    suspend fun transcodeToMp3(
        context: Context,
        uri: Uri,
        output: File,
        startMs: Long,
        endMs: Long,
    ): File = withContext(Dispatchers.IO) {
        try {
            encodeMp3(context, uri, output, startMs, endMs)
        } catch (cancelled: CancellationException) {
            output.delete()
            throw cancelled
        } catch (error: Exception) {
            output.delete()
            throw error
        }
    }

    private suspend fun encodeMp3(context: Context, uri: Uri, output: File, startMs: Long, endMs: Long): File {
        require(startMs >= 0 && endMs > startMs) { "Invalid audio trim range" }
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: Jump3rPcmEncoder? = null
        var outputEnded = false
        var inputEnded = false
        var encodedPcmBytes = 0L
        val startUs = startMs * 1_000L
        val endUs = endMs * 1_000L

        try {
            extractor.setDataSource(context, uri, null)
            val audioTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track")
            val sourceFormat = extractor.getTrackFormat(audioTrack)
            val mime = sourceFormat.getString(MediaFormat.KEY_MIME) ?: error("Unknown audio codec")
            extractor.selectTrack(audioTrack)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(sourceFormat, null, null, 0)
            decoder.start()

            output.parentFile?.mkdirs()
            FileOutputStream(output).use { fileOutput ->
                val bufferInfo = MediaCodec.BufferInfo()
                var pcmFormat: MediaFormat? = null
                var encodedSampleRate = 0
                var encodedChannels = 0
                var lastOutputActivityMs = SystemClock.elapsedRealtime()
                while (!outputEnded) {
                    currentCoroutineContext().ensureActive()
                    if (!inputEnded) {
                        val inputIndex = decoder.dequeueInputBuffer(10_000)
                        if (inputIndex >= 0) {
                            val inputBuffer = decoder.getInputBuffer(inputIndex) ?: error("Decoder input buffer unavailable")
                            inputBuffer.clear()
                            val sampleTimeUs = extractor.sampleTime
                            if (sampleTimeUs < 0 || sampleTimeUs >= endUs) {
                                decoder.queueInputBuffer(inputIndex, 0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                val size = extractor.readSampleData(inputBuffer, 0)
                                if (size < 0) {
                                    decoder.queueInputBuffer(inputIndex, 0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEnded = true
                                } else {
                                    decoder.queueInputBuffer(inputIndex, 0, size, sampleTimeUs, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    when (val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 10_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            pcmFormat = decoder.outputFormat
                            lastOutputActivityMs = SystemClock.elapsedRealtime()
                        }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            check(SystemClock.elapsedRealtime() - lastOutputActivityMs <= DECODER_STALL_TIMEOUT_MS) {
                                "Audio decoder stalled while encoding MP3"
                            }
                        }
                        else -> if (outputIndex >= 0) {
                            lastOutputActivityMs = SystemClock.elapsedRealtime()
                            if (pcmFormat == null) pcmFormat = decoder.outputFormat
                            val format = pcmFormat ?: error("Decoder did not expose PCM output format")
                            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (channels < 1 || sampleRate !in Jump3rPcmEncoder.SUPPORTED_SAMPLE_RATES) {
                                throw UnsupportedMp3FormatException(
                                    context.getString(R.string.mp3_unsupported_format, channels, sampleRate),
                                )
                            }
                            val targetChannels = minOf(channels, 2)
                            val pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else AndroidAudioFormat.ENCODING_PCM_16BIT
                            if (encoder == null) {
                                encoder = Jump3rPcmEncoder(sampleRate, targetChannels)
                                encodedSampleRate = sampleRate
                                encodedChannels = channels
                            }
                            require(sampleRate == encodedSampleRate && channels == encodedChannels) { "PCM format changed during decoding" }

                            if (bufferInfo.size > 0 && bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val pcmBuffer = decoder.getOutputBuffer(outputIndex) ?: error("Decoder output buffer unavailable")
                                pcmBuffer.position(bufferInfo.offset)
                                pcmBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                val raw = ByteArray(pcmBuffer.remaining())
                                pcmBuffer.get(raw)
                                val pcm16 = when (pcmEncoding) {
                                    AndroidAudioFormat.ENCODING_PCM_16BIT -> raw
                                    AndroidAudioFormat.ENCODING_PCM_FLOAT -> floatPcmTo16Bit(raw)
                                    else -> throw UnsupportedMp3FormatException("Unsupported decoded PCM encoding: $pcmEncoding")
                                }
                                val bytesPerFrame = channels * 2
                                require(pcm16.size % bytesPerFrame == 0) { "Incomplete decoded PCM frame" }
                                val frameCount = pcm16.size / bytesPerFrame
                                val chunkStartUs = bufferInfo.presentationTimeUs
                                val firstFrame = (((startUs - chunkStartUs).coerceAtLeast(0L) * sampleRate + 999_999L) / 1_000_000L)
                                    .coerceIn(0L, frameCount.toLong()).toInt()
                                val pastLastFrame = (((endUs - chunkStartUs).coerceAtLeast(0L) * sampleRate + 999_999L) / 1_000_000L)
                                    .coerceIn(firstFrame.toLong(), frameCount.toLong()).toInt()
                                val byteOffset = firstFrame * bytesPerFrame
                                val byteCount = (pastLastFrame - firstFrame) * bytesPerFrame
                                if (byteCount > 0) {
                                    if (channels > 2) {
                                        val downmixed = downmixToStereo(pcm16.copyOfRange(byteOffset, byteOffset + byteCount), channels)
                                        encoder.writePcm16(downmixed, 0, downmixed.size, fileOutput)
                                        encodedPcmBytes += downmixed.size
                                    } else {
                                        encoder.writePcm16(pcm16, byteOffset, byteCount, fileOutput)
                                        encodedPcmBytes += byteCount
                                    }
                                }
                            }
                            outputEnded = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                    }
                }
                val activeEncoder = encoder ?: error("No decodable PCM audio was produced")
                check(encodedPcmBytes > 0) { "The selected audio range is empty" }
                activeEncoder.finish(fileOutput)
            }
            return output
        } catch (error: Exception) {
            output.delete()
            throw error
        } finally {
            runCatching { decoder?.stop() }
            decoder?.release()
            extractor.release()
            encoder?.close()
        }
    }

    internal fun downmixToStereo(pcm16: ByteArray, channels: Int): ByteArray {
        if (channels <= 2) return pcm16
        val bytesPerFrame = channels * 2
        require(pcm16.size % bytesPerFrame == 0) { "Incomplete PCM frame" }
        val frames = pcm16.size / bytesPerFrame
        val inputShorts = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val output = ByteArray(frames * 4)
        val outShorts = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frameSamples = ShortArray(channels)
        for (f in 0 until frames) {
            for (c in 0 until channels) {
                frameSamples[c] = inputShorts.get()
            }
            val (left, right) = if (channels == 6) {
                // ITU-R BS.775 5.1 layout: FL(0), FR(1), FC(2), LFE(3), BL(4), BR(5)
                val fc = frameSamples[2] * 0.7071
                val lVal = (frameSamples[0] + fc + frameSamples[4] * 0.7071) / 1.8
                val rVal = (frameSamples[1] + fc + frameSamples[5] * 0.7071) / 1.8
                lVal to rVal
            } else {
                var lSum = 0.0
                var lCount = 0
                var rSum = 0.0
                var rCount = 0
                for (c in 0 until channels) {
                    if (c % 2 == 0) {
                        lSum += frameSamples[c]
                        lCount++
                    } else {
                        rSum += frameSamples[c]
                        rCount++
                    }
                }
                (lSum / maxOf(lCount, 1)) to (rSum / maxOf(rCount, 1))
            }
            outShorts.put(left.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            outShorts.put(right.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return output
    }

    private fun floatPcmTo16Bit(input: ByteArray): ByteArray {
        require(input.size % 4 == 0) { "Invalid float PCM buffer" }
        val floats = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val output = ByteArray(input.size / 2)
        val shorts = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (floats.hasRemaining()) {
            val sample = floats.get().coerceIn(-1f, 1f)
            shorts.put((sample * if (sample < 0f) 32768f else 32767f).toInt().toShort())
        }
        return output
    }

    suspend fun extractPcmWaveform(context: Context, uri: Uri, barsCount: Int = 60): FloatArray = withContext(Dispatchers.IO) {
        val bars = barsCount.coerceIn(1, 512)
        val sums = DoubleArray(bars)
        val counts = LongArray(bars)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return@withContext FloatArray(bars)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return@withContext FloatArray(bars)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    (retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1_000L) * 1_000L
                } finally {
                    retriever.release()
                }.coerceAtLeast(1L)
            }
            extractor.selectTrack(track)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var pcmFormat: MediaFormat? = null
            var lastOutputActivityMs = SystemClock.elapsedRealtime()
            while (!outputEnded) {
                currentCoroutineContext().ensureActive()
                if (!inputEnded) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex) ?: continue
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        pcmFormat = codec.outputFormat
                        lastOutputActivityMs = SystemClock.elapsedRealtime()
                    }
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (SystemClock.elapsedRealtime() - lastOutputActivityMs > DECODER_STALL_TIMEOUT_MS) {
                            error("Audio decoder stalled while extracting waveform")
                        }
                    }
                    outputIndex >= 0 -> {
                        lastOutputActivityMs = SystemClock.elapsedRealtime()
                        if (pcmFormat == null) pcmFormat = codec.outputFormat
                        val encoding = if (pcmFormat?.containsKey(MediaFormat.KEY_PCM_ENCODING) == true) {
                            pcmFormat?.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else AndroidAudioFormat.ENCODING_PCM_16BIT
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val frameOffset = (info.presentationTimeUs.coerceAtLeast(0) * bars / durationUs).toInt().coerceIn(0, bars - 1)
                            var absolute = 0.0
                            var count = 0
                            if (encoding == AndroidAudioFormat.ENCODING_PCM_FLOAT) {
                                val floats = buffer.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                                while (floats.hasRemaining()) {
                                    absolute += kotlin.math.abs(floats.get().coerceIn(-1f, 1f)).toDouble()
                                    count++
                                }
                            } else {
                                val view = buffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                while (view.hasRemaining()) {
                                    absolute += kotlin.math.abs(view.get().toInt()).toDouble() / 32768.0
                                    count++
                                }
                            }
                            sums[frameOffset] += absolute
                            counts[frameOffset] += count
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext FloatArray(bars)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
        val peaks = FloatArray(bars) { index -> if (counts[index] == 0L) 0f else (sums[index] / counts[index]).toFloat() }
        val max = peaks.maxOrNull()?.coerceAtLeast(.001f) ?: 1f
        FloatArray(bars) { (peaks[it] / max).coerceIn(0f, 1f) }
    }
}
