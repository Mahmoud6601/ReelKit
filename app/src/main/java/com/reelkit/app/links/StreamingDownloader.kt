package com.reelkit.app.links

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class DownloadProgress(val bytesRead: Long, val totalBytes: Long, val percent: Int?)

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
        if (ftyp || ebml || id3 || mpegSync || ogg || riff || flac || flv || mpegTs) return true

        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return mime.startsWith("video/") || mime.startsWith("audio/")
    }
}

class StreamingDownloader {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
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
