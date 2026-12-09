package com.reelkit.app.tools

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeoutException

/** Decoder output, rather than the compressed track header, determines each PCM format. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object SpeedAudioTranscoder {
    private const val OUTPUT_SAMPLE_RATE = 48_000
    private const val OUTPUT_CHANNELS = 2
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val STALL_TIMEOUT_MS = 10_000L
    private const val HARD_TIMEOUT_MS = 20 * 60_000L

    private data class PcmFormat(val sampleRate: Int, val channels: Int, val encoding: Int)

    suspend fun transcode(context: Context, uri: Uri, output: File, speed: Float): File = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: AacPcmEncoder? = null
        var sonic: SonicAudioProcessor? = null
        var pcmFormat: PcmFormat? = null
        var decodedFrames = 0L
        try {
            extractor.setDataSource(context, uri, null)
            val audioTrack = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track")
            extractor.selectTrack(audioTrack)
            val sourceFormat = extractor.getTrackFormat(audioTrack)
            val mime = sourceFormat.getString(MediaFormat.KEY_MIME) ?: error("Unknown audio codec")
            sourceFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val activeDecoder = MediaCodec.createDecoderByType(mime).also { decoder = it }
            activeDecoder.configure(sourceFormat, null, null, 0)
            activeDecoder.start()
            output.parentFile?.mkdirs()
            val activeEncoder = AacPcmEncoder(output).also { encoder = it }

            suspend fun drainSonic(processor: SonicAudioProcessor) {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val stretched = processor.output
                    if (!stretched.hasRemaining()) break
                    activeEncoder.write(stretched)
                }
            }

            suspend fun finishSonic() {
                sonic?.let { processor ->
                    if (processor.isActive) {
                        processor.queueEndOfStream()
                        drainSonic(processor)
                        check(processor.isEnded) { "Audio time-stretch failed to drain" }
                    }
                    processor.reset()
                }
                sonic = null
            }

            suspend fun updatePcmFormat(format: MediaFormat) {
                val next = PcmFormat(
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    else AudioFormat.ENCODING_PCM_16BIT,
                )
                require(next.sampleRate > 0 && next.channels in 1..32) { "Unsupported decoded audio format" }
                require(next.encoding == AudioFormat.ENCODING_PCM_16BIT || next.encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    "Unsupported decoded PCM encoding: ${next.encoding}"
                }
                if (next == pcmFormat) return
                finishSonic()
                // HE-AAC v2 can announce mono, then emit stereo. Drain and recreate for every change.
                sonic = SonicAudioProcessor().apply {
                    setSpeed(speed.coerceIn(0.5f, 2.0f))
            setPitch(1.0f)
                    setOutputSampleRateHz(OUTPUT_SAMPLE_RATE)
                    configure(AudioProcessor.AudioFormat(next.sampleRate, OUTPUT_CHANNELS, C.ENCODING_PCM_16BIT))
                    flush()
                }
                pcmFormat = next
            }

            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            val startedAt = SystemClock.elapsedRealtime()
            var lastActivityAt = startedAt
            while (!outputEnded) {
                currentCoroutineContext().ensureActive()
                checkDeadline(startedAt, lastActivityAt, "Audio decoder")
                if (!inputEnded) {
                    val inputIndex = activeDecoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val input = activeDecoder.getInputBuffer(inputIndex) ?: error("Decoder input buffer unavailable")
                        input.clear()
                        val sampleTimeUs = extractor.sampleTime
                        val size = if (sampleTimeUs >= 0L) extractor.readSampleData(input, 0) else -1
                        if (size < 0) {
                            activeDecoder.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            activeDecoder.queueInputBuffer(inputIndex, 0, size, sampleTimeUs, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outputIndex = activeDecoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        updatePcmFormat(activeDecoder.outputFormat)
                        lastActivityAt = SystemClock.elapsedRealtime()
                    }
                    else -> if (outputIndex >= 0) {
                        try {
                            lastActivityAt = SystemClock.elapsedRealtime()
                            if (pcmFormat == null) updatePcmFormat(activeDecoder.outputFormat)
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val format = checkNotNull(pcmFormat)
                                val decoded = activeDecoder.getOutputBuffer(outputIndex) ?: error("Decoder output buffer unavailable")
                                decoded.limit(info.offset + info.size)
                                decoded.position(info.offset)
                                val pcm = stereoPcm16(decoded, format.channels, format.encoding)
                                decodedFrames += pcm.remaining() / (OUTPUT_CHANNELS * 2)
                                val processor = checkNotNull(sonic)
                                if (processor.isActive) {
                                    processor.queueInput(pcm)
                                    check(!pcm.hasRemaining()) { "Audio time-stretch did not consume PCM" }
                                    drainSonic(processor)
                                } else {
                                    activeEncoder.write(pcm)
                                }
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            activeDecoder.releaseOutputBuffer(outputIndex, false)
                            // Encoding may apply backpressure for a while; that is not a decoder stall.
                            lastActivityAt = SystemClock.elapsedRealtime()
                        }
                    }
                }
            }
            finishSonic()
            check(decodedFrames > 0L) { "No decodable PCM audio was produced" }
            activeEncoder.finish()
            output
        } catch (error: Exception) {
            output.delete()
            throw error
        } finally {
            sonic?.reset()
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
            encoder?.close()
        }
    }

    /** Keep the encoder format stable even if the decoder changes channel count or sample rate. */
    private fun stereoPcm16(input: ByteBuffer, channels: Int, encoding: Int): ByteBuffer {
        val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
        require(input.remaining() % (channels * bytesPerSample) == 0) { "Incomplete decoded PCM frame" }
        val raw = ByteArray(input.remaining())
        input.get(raw)
        val pcm16 = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val floats = ByteBuffer.wrap(raw).order(ByteOrder.nativeOrder()).asFloatBuffer()
            ByteBuffer.allocate(floats.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                while (floats.hasRemaining()) {
                    val sample = floats.get().let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
                    putShort((sample * 32767f).toInt().toShort())
                }
            }.array()
        } else raw
        val stereo = when {
            channels > 2 -> AudioTranscoder.downmixToStereo(pcm16, channels)
            channels == 1 -> {
                val mono = ByteBuffer.wrap(pcm16).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                ByteBuffer.allocate(pcm16.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                    while (mono.hasRemaining()) {
                        val sample = mono.get()
                        putShort(sample)
                        putShort(sample)
                    }
                }.array()
            }
            else -> pcm16
        }
        return ByteBuffer.allocateDirect(stereo.size).order(ByteOrder.nativeOrder()).apply { put(stereo); flip() }
    }

    private fun checkDeadline(startedAt: Long, lastActivityAt: Long, stage: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - startedAt >= HARD_TIMEOUT_MS || now - lastActivityAt >= STALL_TIMEOUT_MS) {
            throw TimeoutException("$stage stalled or exceeded its time limit")
        }
    }

    private class AacPcmEncoder(output: File) {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private var muxer: MediaMuxer? = null
        private var muxerStarted = false
        private var trackIndex = -1
        private var outputEnded = false
        private var queuedFrames = 0L
        private var mediaSamples = 0L
        private val startedAt = SystemClock.elapsedRealtime()
        private var lastActivityAt = startedAt
        private val info = MediaCodec.BufferInfo()

        init {
            try {
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, OUTPUT_SAMPLE_RATE, OUTPUT_CHANNELS).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
                }
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } catch (error: Exception) {
                close()
                throw error
            }
        }

        suspend fun write(pcm: ByteBuffer) {
            val frameSize = OUTPUT_CHANNELS * 2
            require(pcm.remaining() % frameSize == 0) { "Incomplete stretched PCM frame" }
            // Time spent waiting for decoded PCM does not count towards the encoder stall deadline.
            lastActivityAt = SystemClock.elapsedRealtime()
            while (pcm.hasRemaining()) {
                currentCoroutineContext().ensureActive()
                checkDeadline(startedAt, lastActivityAt, "AAC encoder")
                val index = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (index >= 0) {
                    val input = codec.getInputBuffer(index) ?: error("Encoder input buffer unavailable")
                    input.clear()
                    val size = minOf(input.remaining(), pcm.remaining()) / frameSize * frameSize
                    check(size > 0) { "Encoder input buffer is too small" }
                    val limit = pcm.limit()
                    pcm.limit(pcm.position() + size)
                    input.put(pcm)
                    pcm.limit(limit)
                    codec.queueInputBuffer(index, 0, size, queuedFrames * 1_000_000L / OUTPUT_SAMPLE_RATE, 0)
                    queuedFrames += size / frameSize
                    lastActivityAt = SystemClock.elapsedRealtime()
                }
                drain()
            }
        }

        suspend fun finish() {
            var eosQueued = false
            lastActivityAt = SystemClock.elapsedRealtime()
            while (!outputEnded) {
                currentCoroutineContext().ensureActive()
                checkDeadline(startedAt, lastActivityAt, "AAC encoder")
                if (!eosQueued) {
                    val index = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (index >= 0) {
                        codec.queueInputBuffer(index, 0, 0, queuedFrames * 1_000_000L / OUTPUT_SAMPLE_RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                        lastActivityAt = SystemClock.elapsedRealtime()
                    }
                }
                drain()
            }
            check(muxerStarted && mediaSamples > 0L) { "AAC encoder produced no audio" }
            checkNotNull(muxer).stop()
            muxerStarted = false
        }

        private suspend fun drain() {
            while (!outputEnded) {
                currentCoroutineContext().ensureActive()
                checkDeadline(startedAt, lastActivityAt, "AAC encoder")
                when (val index = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "AAC encoder output format changed after muxer start" }
                        val activeMuxer = checkNotNull(muxer)
                        trackIndex = activeMuxer.addTrack(codec.outputFormat)
                        activeMuxer.start()
                        muxerStarted = true
                        lastActivityAt = SystemClock.elapsedRealtime()
                    }
                    else -> if (index >= 0) {
                        try {
                            lastActivityAt = SystemClock.elapsedRealtime()
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                check(muxerStarted) { "AAC encoder output format is unavailable" }
                                val data = codec.getOutputBuffer(index) ?: error("Encoder output buffer unavailable")
                                data.limit(info.offset + info.size)
                                data.position(info.offset)
                                checkNotNull(muxer).writeSampleData(trackIndex, data, info)
                                mediaSamples++
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
                }
            }
        }

        fun close() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }
}
