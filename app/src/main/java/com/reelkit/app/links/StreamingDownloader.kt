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
        .readTimeout(15, TimeUnit.SECONDS)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()

    fun download(url: String, output: File): Flow<DownloadProgress> = flow {
        if (PlatformPolicyGuard.isBlockedUrl(url)) throw SecurityException("YouTube links are blocked by policy")
        output.parentFile?.mkdirs()
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Android 14) AppleWebKit/537.36 Chrome/123 Mobile Safari/537.36")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("Empty response")
                val total = body.contentLength().coerceAtLeast(0L)
                var done = 0L
                body.byteStream().use { input ->
                    FileOutputStream(output).use { sink ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                            done += count
                            emit(DownloadProgress(done, total, if (total > 0) (done * 100 / total).toInt() else null))
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
    }.flowOn(Dispatchers.IO)
}
