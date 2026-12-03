package com.reelkit.app

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Real codecs only. Surface input avoids emulator/vendor YUV stride assumptions. */
object TestMediaSynthesizer {
    data class Fixtures(val landscape: File, val silent: File, val audio: List<File>)

    fun create(context: Context, directory: File): Fixtures {
        require(directory.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))
        directory.mkdirs()
        val videoFile = File(directory, "video_only.mp4")
        val sound = File(directory, "sound.m4a")
        video(videoFile, 6)
        audio(sound, 6)
        val landscape = File(directory, "landscape.mp4")
        combine(listOf(videoFile, sound), landscape)
        val silent = File(directory, "silent.mp4").also { video(it, 3) }
        val audioFiles = List(2) { i -> File(directory, "voice_$i.m4a").also { audio(it, 2) } }
        videoFile.delete()
        sound.delete()
        return Fixtures(landscape, silent, audioFiles)
    }

    private fun video(file: File, seconds: Int) {
        val fps = 15
        val codec = MediaCodec.createEncoderByType("video/avc")
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var surface: android.view.Surface? = null
        var started = false
        try {
            val format = MediaFormat.createVideoFormat("video/avc", 640, 360).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 1_500_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = codec.createInputSurface()
            surface = inputSurface
            codec.start()
            val info = MediaCodec.BufferInfo()
            var track = -1
            var frame = 0L
            fun drain(eos: Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 30_000
                while (true) {
                    check(SystemClock.elapsedRealtime() < deadline) { "H.264 encoder drain timed out" }
                    val index = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    } else if (index >= 0) {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                check(started)
                                // Canvas has no explicit presentation-time API. Normalize the encoded
                                // no-B-frame stream to deterministic 15 fps, independent of wall time.
                                info.presentationTimeUs = frame++ * 1_000_000 / fps
                                val buffer = checkNotNull(codec.getOutputBuffer(index))
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                muxer.writeSampleData(track, buffer, info)
                            }
                        } finally { codec.releaseOutputBuffer(index, false) }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    } else if (index == MediaCodec.INFO_TRY_AGAIN_LATER && !eos) return
                }
            }
            val paint = Paint().apply { color = Color.WHITE; textSize = 28f }
            repeat(seconds * fps) { i ->
                if (i > 0 && i % fps == 0) {
                    codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                }
                val canvas = inputSurface.lockCanvas(null)
                try {
                    canvas.drawColor(Color.rgb(20, 40, 70))
                    canvas.drawRect((i * 7 % 560).toFloat(), 140f, (i * 7 % 560 + 80).toFloat(), 220f, paint)
                    canvas.drawText("ReelKit frame $i", 24f, 60f, paint)
                } finally { inputSurface.unlockCanvasAndPost(canvas) }
                drain(false)
            }
            codec.signalEndOfInputStream()
            drain(true)
            check(frame == (seconds * fps).toLong()) { "Encoder dropped frames: $frame" }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            surface?.release()
            try { if (started) muxer.stop() } finally { muxer.release() }
        }
    }

    private fun audio(file: File, seconds: Int) {
        val sampleRate = 44_100
        val total = seconds * sampleRate
        val codec = MediaCodec.createEncoderByType("audio/mp4a-latm")
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            codec.configure(MediaFormat.createAudioFormat("audio/mp4a-latm", sampleRate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var track = -1
            var samples = 0
            var inputEnded = false
            var outputEnded = false
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (!outputEnded) {
                check(SystemClock.elapsedRealtime() < deadline) { "AAC encoding timed out" }
                if (!inputEnded) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = checkNotNull(codec.getInputBuffer(index)).apply { clear(); order(ByteOrder.LITTLE_ENDIAN) }
                        val count = minOf(1024, total - samples, buffer.remaining() / 2)
                        repeat(count) { n -> buffer.putShort((sin(2 * PI * 440 * (samples + n) / sampleRate) * 12_000).toInt().toShort()) }
                        val pts = samples * 1_000_000L / sampleRate
                        samples += count
                        inputEnded = count == 0
                        codec.queueInputBuffer(index, 0, count * 2, pts, if (inputEnded) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    started = true
                } else if (index >= 0) {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(started)
                            val buffer = checkNotNull(codec.getOutputBuffer(index))
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buffer, info)
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    } finally { codec.releaseOutputBuffer(index, false) }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            try { if (started) muxer.stop() } finally { muxer.release() }
        }
    }

    private fun combine(inputs: List<File>, output: File) {
        val extractors = inputs.map { file -> MediaExtractor().apply { setDataSource(file.absolutePath) } }
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            val tracks = extractors.map { extractor ->
                check(extractor.trackCount == 1)
                extractor.selectTrack(0)
                muxer.addTrack(extractor.getTrackFormat(0))
            }
            muxer.start()
            started = true
            val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            extractors.forEachIndexed { i, extractor ->
                while (extractor.sampleTime >= 0) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
                    muxer.writeSampleData(tracks[i], buffer, info)
                    if (!extractor.advance()) break
                }
            }
        } finally {
            extractors.forEach { it.release() }
            try { if (started) muxer.stop() } finally { muxer.release() }
        }
    }
}
