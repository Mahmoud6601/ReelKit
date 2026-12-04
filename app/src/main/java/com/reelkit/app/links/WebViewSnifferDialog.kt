package com.reelkit.app.links

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reelkit.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private object SnifferHeadProbe {
    val client = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(2000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()

    fun fetchMeta(url: String): Pair<String?, Long?> {
        return runCatching {
            val req = Request.Builder().url(url).head()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/123 Mobile Safari/537.36")
                .build()
            client.newCall(req).execute().use { resp ->
                val ct = resp.header("Content-Type")
                val len = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                ct to len
            }
        }.getOrDefault(null to null)
    }
}

data class CapturedMedia(val url: String, val referer: String? = null, val cookies: String? = null)

object SnifferCandidatePicker {
    private val adMarkers = listOf(
        "/ads/",
        "/ad/",
        "doubleclick",
        "googlesyndication",
        "googleadservices",
        "analytics",
        "googletagmanager",
        "facebook.com/tr",
        "pixel.",
        "telemetry",
        "metrics",
    )

    data class MediaCandidate(
        val url: String,
        val contentType: String? = null,
        val contentLength: Long? = null,
        val referer: String? = null,
    )

    fun isAdOrTrackerUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return adMarkers.any { it in lower }
    }

    fun isMediaCandidate(url: String, contentType: String? = null): Boolean {
        if (isAdOrTrackerUrl(url)) return false
        val pathExt = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        // Reject HLS manifests because StreamingDownloader expects direct progressive containers.
        if (pathExt == "m3u8" || mime == "application/vnd.apple.mpegurl" || mime == "application/x-mpegurl") {
            return false
        }
        if (pathExt in setOf("mp4", "webm", "m4a", "mov")) return true
        return mime.startsWith("video/") || mime.startsWith("audio/")
    }

    fun pickBestCandidate(candidates: List<MediaCandidate>): MediaCandidate? {
        val clean = candidates.filterNot { isAdOrTrackerUrl(it.url) }
        if (clean.isEmpty()) return null
        val largest = clean.filter { (it.contentLength ?: 0L) > 0L }.maxByOrNull { it.contentLength ?: 0L }
        if (largest != null) return largest
        return clean.maxByOrNull { c ->
            val ext = c.url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = c.contentType?.lowercase(Locale.ROOT).orEmpty()
            when {
                ext in setOf("mp4", "webm", "mov") || mime.startsWith("video/") -> 2
                else -> 1
            }
        }
    }

    fun pickBest(candidates: List<MediaCandidate>): String? = pickBestCandidate(candidates)?.url
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewSnifferDialog(
    url: String,
    onCaptured: (CapturedMedia) -> Unit,
    onBlockedYouTube: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val captured = remember(url) { AtomicBoolean(false) }
    val candidates = remember(url) { mutableListOf<SnifferCandidatePicker.MediaCandidate>() }
    val dnsCache = remember(url) { ConcurrentHashMap<String, Pair<Boolean, Long>>() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var windowScheduled by remember(url) { mutableStateOf(false) }
    var blockedError by remember(url) {
        mutableStateOf(
            when (PlatformPolicyGuard.check(url)) {
                LinkCheckResult.BlockedYouTube -> context.getString(R.string.youtube_policy_message)
                LinkCheckResult.Invalid -> context.getString(R.string.webview_url_blocked)
                is LinkCheckResult.Allowed -> null
            },
        )
    }

    fun commitBestCandidate() {
        if (!captured.compareAndSet(false, true)) return
        val best = synchronized(candidates) { SnifferCandidatePicker.pickBestCandidate(candidates.toList()) }
        if (best != null) {
            val cookies = runCatching { CookieManager.getInstance().getCookie(best.url) }.getOrNull()
            onCaptured(CapturedMedia(best.url, best.referer ?: url, cookies))
        }
    }

    DisposableEffect(url) {
        onDispose { mainHandler.removeCallbacksAndMessages(null) }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.webview_open_page), style = MaterialTheme.typography.titleLarge)
            blockedError?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = {
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.userAgentString =
                            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/123 Mobile Safari/537.36"
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val next = request?.url?.toString().orEmpty()
                                return when (PlatformPolicyGuard.check(next)) {
                                    LinkCheckResult.BlockedYouTube -> {
                                        post {
                                            blockedError = context.getString(R.string.youtube_policy_message)
                                            onBlockedYouTube()
                                        }
                                        true
                                    }
                                    LinkCheckResult.Invalid -> {
                                        post { blockedError = context.getString(R.string.webview_url_blocked) }
                                        true
                                    }
                                    is LinkCheckResult.Allowed -> {
                                        post { blockedError = null }
                                        false
                                    }
                                }
                            }

                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val candidate = request?.url?.toString().orEmpty()
                                val scheme = candidate.substringBefore(':').lowercase(Locale.ROOT)
                                // Preserve data:/blob: inline WebView subresources without passing them to URL downloader checks.
                                if (scheme == "data" || scheme == "blob") {
                                    return null
                                }
                                val status = PlatformPolicyGuard.check(candidate)
                                if (status !is LinkCheckResult.Allowed) {
                                    if (request?.isForMainFrame == true) {
                                        post {
                                            blockedError = context.getString(
                                                if (status is LinkCheckResult.BlockedYouTube) R.string.youtube_policy_message else R.string.webview_url_blocked,
                                            )
                                        }
                                    }
                                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                }
                                val host = runCatching { URI(status.url).host }.getOrNull()
                                val nowMs = System.currentTimeMillis()
                                val dnsAllowed = if (host == null) {
                                    false
                                } else {
                                    val cached = if (request?.isForMainFrame == true) null else dnsCache[host]
                                    if (cached != null && nowMs - cached.second < 60_000L) {
                                        cached.first
                                    } else {
                                        runCatching { PlatformPolicyGuard.validateHostDns(host) }.isSuccess.also { ok ->
                                            dnsCache[host] = ok to nowMs
                                        }
                                    }
                                }
                                if (!dnsAllowed) {
                                    if (request?.isForMainFrame == true) {
                                        post { blockedError = context.getString(R.string.webview_url_blocked) }
                                    }
                                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                }
                                val accept = request?.requestHeaders?.get("Accept")
                                val referer = request?.requestHeaders?.get("Referer") ?: url
                                if (!captured.get() && SnifferCandidatePicker.isMediaCandidate(candidate, accept)) {
                                    val shouldProbe = synchronized(candidates) {
                                        if (candidates.none { it.url == candidate }) {
                                            candidates.add(SnifferCandidatePicker.MediaCandidate(candidate, accept, referer = referer))
                                            true
                                        } else false
                                    }
                                    if (shouldProbe) {
                                        CoroutineScope(Dispatchers.IO).launch {
                                            val (headType, headLength) = SnifferHeadProbe.fetchMeta(candidate)
                                            if (headType != null || headLength != null) {
                                                synchronized(candidates) {
                                                    val idx = candidates.indexOfFirst { it.url == candidate }
                                                    if (idx >= 0) {
                                                        val prev = candidates[idx]
                                                        candidates[idx] = prev.copy(
                                                            contentType = headType ?: prev.contentType,
                                                            contentLength = headLength ?: prev.contentLength,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        val sizeNow = synchronized(candidates) { candidates.size }
                                        if (sizeNow >= 3) {
                                            mainHandler.postDelayed({ commitBestCandidate() }, 500L)
                                        } else if (!windowScheduled) {
                                            windowScheduled = true
                                            mainHandler.postDelayed({ commitBestCandidate() }, 2_000L)
                                        }
                                    }
                                }
                                return super.shouldInterceptRequest(view, request)
                            }
                        }
                        if (PlatformPolicyGuard.check(url) is LinkCheckResult.Allowed) {
                            loadUrl(url)
                        }
                    }
                },
                onRelease = { webView ->
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.clearHistory()
                    webView.clearCache(true)
                    WebStorage.getInstance().deleteAllData()
                    CookieManager.getInstance().removeAllCookies(null)
                    webView.destroy()
                },
            )
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        }
    }
}
