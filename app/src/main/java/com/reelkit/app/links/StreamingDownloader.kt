package com.reelkit.app.links

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

data class DownloadProgress(val bytesRead: Long, val totalBytes: Long, val percent: Int?)

internal data class CookieOriginTag(
    val originalHost: String,
    val originalIsHttps: Boolean = true,
)

internal fun shouldForwardCookieOnRedirect(originalHost: String?, redirectHost: String?): Boolean {
    val orig = originalHost?.trim()?.trim('.')?.lowercase(java.util.Locale.ROOT).orEmpty()
    val redir = redirectHost?.trim()?.trim('.')?.lowercase(java.util.Locale.ROOT).orEmpty()
    if (orig.isEmpty() || redir.isEmpty()) return false
    if (orig == redir) return true
    val origUrl = "https://$orig/".toHttpUrlOrNull()
    val redirUrl = "https://$redir/".toHttpUrlOrNull()
    val origRoot = origUrl?.topPrivateDomain() ?: orig
    val redirRoot = redirUrl?.topPrivateDomain() ?: redir
    if (origRoot == redirRoot && origUrl?.topPrivateDomain() != null) return true
    val metaHosts = setOf("instagram.com", "cdninstagram.com", "fbcdn.net")
    return (origRoot == "instagram.com" || origRoot == "cdninstagram.com") && redirRoot in metaHosts
}

internal object CookieRedirectGuardInterceptor : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val req = chain.request()
        if (req.header("Cookie") != null) {
            val origin = req.tag(CookieOriginTag::class.java)
            val downgrade = origin?.originalIsHttps == true && !req.url.isHttps
            val allowed = origin == null ||
                (!downgrade && shouldForwardCookieOnRedirect(origin.originalHost, req.url.host))
            if (!allowed) {
                return chain.proceed(req.newBuilder().removeHeader("Cookie").build())
            }
        }
        return chain.proceed(req)
    }
}

object MediaMagicValidator {
    fun isRecognizableMedia(header: ByteArray, contentType: String?): Boolean {
        if (header.isEmpty()) return false
        val asciiPrefix = String(header, 0, minOf(header.size, 32), Charsets.US_ASCII).trimStart().lowercase()
        if (asciiPrefix.startsWith("<html") ||
            asciiPrefix.startsWith("<!doc") ||
            asciiPrefix.startsWith("<?xml") ||
            asciiPrefix.startsWith("<svg") ||
            asciiPrefix.startsWith("{") ||
            asciiPrefix.startsWith("[")
        ) {
            return false
        }
        val ftyp = header.size >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        val ebml = header.size >= 4 && (header[0].toInt() and 0xFF) == 0x1A && (header[1].toInt() and 0xFF) == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF && (header[3].toInt() and 0xFF) == 0xA3
        val id3 = header.size >= 3 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()
        val mpegSync = header.size >= 2 && (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xE0) == 0xE0
        val ogg = header.size >= 4 && header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
        val riff = header.size >= 4 && header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte()
        val flac = header.size >= 4 && header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
        val flv = header.size >= 3 && header[0] == 'F'.code.toByte() && header[1] == 'L'.code.toByte() && header[2] == 'V'.code.toByte()
        val mpegTs = (header.size >= 189 && (header[0].toInt() and 0xFF) == 0x47 && (header[188].toInt() and 0xFF) == 0x47) ||
            (header.size >= 197 && (header[4].toInt() and 0xFF) == 0x47 && (header[196].toInt() and 0xFF) == 0x47)
        val jpeg = header.size >= 3 && (header[0].toInt() and 0xFF) == 0xFF &&
            (header[1].toInt() and 0xFF) == 0xD8 && (header[2].toInt() and 0xFF) == 0xFF
        val png = header.size >= 8 && (header[0].toInt() and 0xFF) == 0x89 &&
            header[1] == 0x50.toByte() && header[2] == 0x4E.toByte() && header[3] == 0x47.toByte() &&
            header[4] == 0x0D.toByte() && header[5] == 0x0A.toByte() && header[6] == 0x1A.toByte() && header[7] == 0x0A.toByte()
        val gif = header.size >= 6 && header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte() &&
            header[3] == '8'.code.toByte() && (header[4] == '7'.code.toByte() || header[4] == '9'.code.toByte()) && header[5] == 'a'.code.toByte()
        val webp = riff && header.size >= 12 &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() && header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
        if (ftyp || ebml || id3 || mpegSync || ogg || riff || flac || flv || mpegTs || jpeg || png || gif || webp) return true

        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return mime.startsWith("video/") || mime.startsWith("audio/") || (mime.startsWith("image/") && mime != "image/svg+xml")
    }

    fun detectExtension(file: File, fallbackExt: String): String {
        val header = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read > 0) buf.copyOf(read) else ByteArray(0)
            }
        }.getOrDefault(ByteArray(0))
        if (header.size >= 3 && (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xFF) == 0xD8 && (header[2].toInt() and 0xFF) == 0xFF) {
            return "jpg"
        }
        if (header.size >= 8 && (header[0].toInt() and 0xFF) == 0x89 && header[1] == 0x50.toByte() && header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()) {
            return "png"
        }
        if (header.size >= 6 && header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte()) {
            return "gif"
        }
        if (header.size >= 12 && header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() && header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
        ) {
            return "webp"
        }
        if (header.size >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() && header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()) {
            val brand = if (header.size >= 12) String(header, 8, 4, Charsets.US_ASCII).lowercase() else ""
            return if (brand.startsWith("m4a")) "m4a" else "mp4"
        }
        if (header.size >= 4 && (header[0].toInt() and 0xFF) == 0x1A && (header[1].toInt() and 0xFF) == 0x45 && (header[2].toInt() and 0xFF) == 0xDF && (header[3].toInt() and 0xFF) == 0xA3) {
            return "webm"
        }
        return fallbackExt
    }
}

class StreamingDownloader {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .addNetworkInterceptor(CookieRedirectGuardInterceptor)
        .build()

    fun download(
        url: String,
        output: File,
        referer: String? = null,
        cookies: String? = null,
        userAgent: String? = null,
    ): Flow<DownloadProgress> = flow {
        when (PlatformPolicyGuard.check(url)) {
            LinkCheckResult.BlockedYouTube -> throw SecurityException("YouTube links are blocked by policy")
            LinkCheckResult.Invalid -> throw SecurityException("Unsafe or unsupported URL")
            is LinkCheckResult.Allowed -> Unit
        }
        output.parentFile?.mkdirs()
        val partFile = File(output.parentFile, "${output.name}.part")
        partFile.delete()
        try {
            val requestBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent ?: PublicLinkExtractor.MOBILE_UA)
                .header("Accept", "*/*")
            url.toHttpUrlOrNull()?.let { originalHttpUrl ->
                requestBuilder.tag(CookieOriginTag::class.java, CookieOriginTag(originalHttpUrl.host, originalHttpUrl.isHttps))
            }
            if (!referer.isNullOrBlank()) requestBuilder.header("Referer", referer)
            if (!cookies.isNullOrBlank()) requestBuilder.header("Cookie", cookies)
            val request = requestBuilder.build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                if (contentType.startsWith("text/html") || contentType.startsWith("application/xhtml")) {
                    error("URL did not return direct media")
                }
                val body = response.body ?: error("Empty response")
                val total = body.contentLength().coerceAtLeast(0L)
                if (total > MAX_DOWNLOAD_BYTES) error("File exceeds 500 MB limit")
                val initialUsable = output.parentFile?.usableSpace ?: Long.MAX_VALUE
                if (!hasSpaceForDownload(initialUsable, total)) {
                    throw java.io.IOException("Not enough storage space")
                }
                var done = 0L
                var lastSpaceCheck = 0L
                val headerBuf = ByteArray(256)
                var headerLen = 0
                var magicVerified = false
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { sink ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            done += count
                            if (done > MAX_DOWNLOAD_BYTES) error("Download exceeded 500 MB limit")
                            if (done - lastSpaceCheck >= 4L * 1024 * 1024) {
                                lastSpaceCheck = done
                                val usableNow = output.parentFile?.usableSpace ?: Long.MAX_VALUE
                                if (usableNow < MIN_RESERVE_BYTES) {
                                    throw java.io.IOException("Not enough storage space")
                                }
                            }
                            if (headerLen < headerBuf.size) {
                                val take = minOf(count, headerBuf.size - headerLen)
                                System.arraycopy(buffer, 0, headerBuf, headerLen, take)
                                headerLen += take
                                if (headerLen >= 197) {
                                    check(MediaMagicValidator.isRecognizableMedia(headerBuf.copyOf(headerLen), contentType)) {
                                        "Downloaded content is not recognizable media"
                                    }
                                    magicVerified = true
                                }
                            }
                            sink.write(buffer, 0, count)
                            emit(DownloadProgress(done, total, if (total > 0) (done * 100 / total).toInt() else null))
                        }
                    }
                }
                if (!magicVerified) {
                    check(headerLen > 0 && MediaMagicValidator.isRecognizableMedia(headerBuf.copyOf(headerLen), contentType)) {
                        "Downloaded content is not recognizable media"
                    }
                }
            }
            replaceAtomically(partFile, output)
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        private const val MAX_DOWNLOAD_BYTES = 500L * 1024 * 1024
        private const val MIN_RESERVE_BYTES = 8L * 1024 * 1024
        private const val UNKNOWN_SIZE_MIN_BYTES = 32L * 1024 * 1024

        internal fun hasSpaceForDownload(usableBytes: Long, expectedBytes: Long): Boolean =
            if (expectedBytes > 0L) usableBytes >= expectedBytes + MIN_RESERVE_BYTES
            else usableBytes >= UNKNOWN_SIZE_MIN_BYTES

        internal fun replaceAtomically(partFile: File, output: File) {
            if (partFile.renameTo(output)) return
            val backup = File(output.parentFile, "${output.name}.bak").apply { delete() }
            val hadExisting = output.exists()
            if (hadExisting && !output.renameTo(backup)) {
                partFile.copyTo(output, overwrite = true)
                partFile.delete()
                return
            }
            try {
                if (!partFile.renameTo(output)) {
                    partFile.copyTo(output, overwrite = true)
                    partFile.delete()
                }
                backup.delete()
            } catch (t: Throwable) {
                if (hadExisting && backup.exists() && !output.exists()) {
                    backup.renameTo(output)
                }
                partFile.delete()
                throw t
            }
        }
    }
}

object FastMp4Muxer {
    internal fun computeMuxBufferSize(videoMaxInput: Int, audioMaxInput: Int): Int =
        maxOf(videoMaxInput, audioMaxInput, 2 * 1024 * 1024).coerceAtMost(32 * 1024 * 1024)

    internal fun computePtsOffsets(minVideoPts: Long, minAudioPts: Long): Pair<Long, Long> {
        val minPts = minOf(minVideoPts, minAudioPts)
        val maxPts = maxOf(minVideoPts, minAudioPts)
        val withinSyncWindow = if (minPts <= Long.MAX_VALUE - 5_000_000L) {
            maxPts <= minPts + 5_000_000L
        } else {
            true
        }
        return if (withinSyncWindow) minPts to minPts else minVideoPts to minAudioPts
    }

    private fun scanInitialMinPts(extractor: MediaExtractor, maxSamples: Int = 16): Long? {
        var minPts: Long? = null
        var samplesScanned = 0
        while (samplesScanned < maxSamples && extractor.sampleTrackIndex >= 0) {
            minPts = minOf(minPts ?: extractor.sampleTime, extractor.sampleTime)
            samplesScanned++
            if (!extractor.advance()) break
        }
        if (minPts != null) extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        return minPts
    }

    fun hasAudioTrack(file: File): Boolean {
        var extractor: MediaExtractor? = null
        return try {
            val tracks = MediaExtractor().also { extractor = it }
            tracks.setDataSource(file.absolutePath)
            (0 until tracks.trackCount).any { tracks.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        } catch (_: Exception) { false } finally { runCatching { extractor?.release() } }
    }

    fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        checkCancelled: () -> Unit = {},
    ): File {
        checkCancelled()
        outputFile.parentFile?.mkdirs()
        outputFile.delete()
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val videoSrcIdx = (0 until videoExtractor.trackCount).firstOrNull {
                videoExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("No video track found")
            val audioSrcIdx = (0 until audioExtractor.trackCount).firstOrNull {
                audioExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track found")

            videoExtractor.selectTrack(videoSrcIdx)
            audioExtractor.selectTrack(audioSrcIdx)

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val videoFormat = videoExtractor.getTrackFormat(videoSrcIdx)
            if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
            val outVideoTrack = muxer.addTrack(videoFormat)
            val audioFormat = audioExtractor.getTrackFormat(audioSrcIdx)
            val outAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()

            fun maxInput(format: MediaFormat): Int = runCatching {
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            }.getOrDefault(0)
            val bufferSize = computeMuxBufferSize(maxInput(videoFormat), maxInput(audioFormat))
            val buffer = try { ByteBuffer.allocateDirect(bufferSize) } catch (_: OutOfMemoryError) { ByteBuffer.allocate(bufferSize) }
            val info = MediaCodec.BufferInfo()
            val minVideoPts = scanInitialMinPts(videoExtractor)
            val minAudioPts = scanInitialMinPts(audioExtractor)
            var videoActive = minVideoPts != null && videoExtractor.sampleTrackIndex >= 0
            var audioActive = minAudioPts != null && audioExtractor.sampleTrackIndex >= 0
            val (videoOffset, audioOffset) = if (minVideoPts != null && minAudioPts != null) {
                computePtsOffsets(minVideoPts, minAudioPts)
            } else {
                (minVideoPts ?: 0L) to (minAudioPts ?: 0L)
            }
            var lastVideoPts = -1L
            var lastAudioPts = -1L
            while (videoActive || audioActive) {
                checkCancelled()
                val isVideo = videoActive && (!audioActive || videoExtractor.sampleTime - videoOffset <= audioExtractor.sampleTime - audioOffset)
                val extractor = if (isVideo) videoExtractor else audioExtractor
                val offset = if (isVideo) videoOffset else audioOffset
                val lastPts = if (isVideo) lastVideoPts else lastAudioPts
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                val normalizedPts = extractor.sampleTime - offset
                if (shouldWriteSample(sampleSize, normalizedPts, lastPts, isVideo)) {
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = normalizedPts
                    @Suppress("DEPRECATION")
                    info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    muxer.writeSampleData(if (isVideo) outVideoTrack else outAudioTrack, buffer, info)
                    if (isVideo) lastVideoPts = normalizedPts else lastAudioPts = normalizedPts
                }
                val active = sampleSize >= 0 && extractor.advance() && extractor.sampleTrackIndex >= 0
                if (isVideo) videoActive = active else audioActive = active
            }
            checkCancelled()
            muxer.stop()
            return outputFile
        } catch (t: Throwable) {
            outputFile.delete()
            throw t
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    internal fun shouldWriteSample(size: Int, pts: Long, lastPts: Long, isVideo: Boolean): Boolean =
        size > 0 && pts >= 0 && (isVideo || pts > lastPts)

}
