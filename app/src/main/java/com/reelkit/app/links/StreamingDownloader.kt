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

class StreamingDownloader {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()

    fun download(url: String, output: File): Flow<DownloadProgress> = flow {
        when (PlatformPolicyGuard.check(url)) {
            LinkCheckResult.BlockedYouTube -> throw SecurityException("YouTube links are blocked by policy")
            LinkCheckResult.Invalid -> throw SecurityException("Unsafe or unsupported URL")
            is LinkCheckResult.Allowed -> Unit
        }
        output.parentFile?.mkdirs()
        val partFile = File(output.parentFile, "${output.name}.part")
        partFile.delete()
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Android 14) AppleWebKit/537.36 Chrome/123 Mobile Safari/537.36")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                if (contentType.startsWith("text/html") || contentType.startsWith("application/xhtml")) {
                    error("URL did not return direct media")
                }
                val body = response.body ?: error("Empty response")
                val total = body.contentLength().coerceAtLeast(0L)
                if (total > MAX_DOWNLOAD_BYTES) error("File exceeds 500 MB limit")
                var done = 0L
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { sink ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            done += count
                            if (done > MAX_DOWNLOAD_BYTES) error("Download exceeded 500 MB limit")
                            sink.write(buffer, 0, count)
                            emit(DownloadProgress(done, total, if (total > 0) (done * 100 / total).toInt() else null))
                        }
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
