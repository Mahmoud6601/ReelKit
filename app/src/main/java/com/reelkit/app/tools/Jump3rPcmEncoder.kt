package com.reelkit.app.tools

import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.Closeable
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Android PCM adapter: Jump3r's desktop LameEncoder requires the unavailable javax.sound API. */
internal class Jump3rPcmEncoder(sampleRate: Int, private val channels: Int) : Closeable {
    private val lame = Lame()
    private val flags: LameGlobalFlags
    private var mp3Buffer = ByteArray(16_384)
    private val left = IntArray(4_096)
    private val right = IntArray(4_096)
    private var closed = false

    init {
        require(channels in 1..2) { "Unsupported MP3 channel count: $channels" }
        require(sampleRate in SUPPORTED_SAMPLE_RATES) { "Unsupported MP3 sample rate: $sampleRate" }
        val gain = GainAnalysis()
        val bitStream = BitStream()
        val presets = Presets()
        val quantizePvt = QuantizePVT()
        val quantize = Quantize()
        val vbr = VBRTag()
        val version = Version()
        val id3 = ID3Tag()
        val reservoir = Reservoir()
        val takehiro = Takehiro()
        val mpg = MPGLib()
        val mpgInterface = Interface()
        val mpgCommon = Common()
        lame.setModules(gain, bitStream, presets, quantizePvt, quantize, vbr, version, id3, mpg)
        bitStream.setModules(gain, mpg, version, vbr)
        id3.setModules(bitStream, version)
        presets.setModules(lame)
        quantize.setModules(bitStream, reservoir, quantizePvt, takehiro)
        quantizePvt.setModules(takehiro, reservoir, lame.enc.psy)
        reservoir.setModules(bitStream)
        takehiro.setModules(quantizePvt)
        vbr.setModules(lame, bitStream, version)
        mpg.setModules(mpgInterface, mpgCommon)
        mpgInterface.setModules(vbr, mpgCommon)

        flags = lame.lame_init().apply {
            num_channels = channels
            in_samplerate = sampleRate
            out_samplerate = sampleRate
            mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
            brate = when { sampleRate >= 32_000 -> 128; sampleRate >= 16_000 -> 64; else -> 32 }
            quality = 2
            VBR = VbrMode.vbr_off
            // Streaming CBR needs no seek-back Xing/VBR tag or desktop audio APIs.
            bWriteVbrTag = false
            findReplayGain = false
            decode_on_the_fly = false
            write_id3tag_automatic = false
        }
        id3.id3tag_init(flags)
        val result = lame.lame_init_params(flags)
        if (result < 0) {
            lame.lame_close(flags)
            error("Jump3r could not initialize PCM encoding ($result)")
        }
    }

    private fun ensureMp3Capacity(frames: Int) {
        val needed = maxOf(16_384, ((1.25 * frames) + 7_200).toInt())
        if (mp3Buffer.size < needed) {
            mp3Buffer = ByteArray(needed)
        }
    }

    fun writePcm16(pcm: ByteArray, offset: Int, size: Int, output: OutputStream) {
        require(size % (channels * 2) == 0) { "Incomplete PCM frame" }
        val samples = ByteBuffer.wrap(pcm, offset, size).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        while (samples.hasRemaining()) {
            val frames = minOf(samples.remaining() / channels, left.size)
            ensureMp3Capacity(frames)
            repeat(frames) { frame ->
                // lame_encode_buffer_int expects signed 32-bit, full-scale samples.
                left[frame] = samples.get().toInt() shl 16
                right[frame] = if (channels == 2) samples.get().toInt() shl 16 else left[frame]
            }
            val written = lame.lame_encode_buffer_int(flags, left, right, frames, mp3Buffer, 0, mp3Buffer.size)
            check(written >= 0) { "Jump3r encoding failed ($written)" }
            if (written > 0) output.write(mp3Buffer, 0, written)
        }
    }

    fun finish(output: OutputStream) {
        ensureMp3Capacity(7_200)
        repeat(64) {
            val written = lame.lame_encode_flush(flags, mp3Buffer, 0, mp3Buffer.size)
            check(written >= 0) { "Jump3r flush failed ($written)" }
            if (written == 0) return
            output.write(mp3Buffer, 0, written)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        lame.lame_close(flags)
    }

    companion object {
        val SUPPORTED_SAMPLE_RATES = setOf(8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000)

        fun isSupportedFormat(sampleRate: Int, channels: Int): Boolean =
            sampleRate in SUPPORTED_SAMPLE_RATES && channels in 1..2

        fun worstCaseBufferBytes(frames: Int): Int =
            maxOf(16_384, ((1.25 * frames.coerceAtLeast(0)) + 7_200).toInt())
    }
}
