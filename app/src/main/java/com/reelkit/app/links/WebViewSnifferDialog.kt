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
import androidx.compose.foundation.layout.heightIn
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
                .header("User-Agent", PublicLinkExtractor.MOBILE_UA)
                .build()
            client.newCall(req).execute().use { resp ->
                val ct = resp.header("Content-Type")
                val len = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                ct to len
            }
        }.getOrDefault(null to null)
    }
}

data class CapturedMedia(
    val url: String,
    val referer: String? = null,
    val cookies: String? = null,
    val userAgent: String? = null,
)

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
        val lower = url.lowercase(Locale.ROOT)
        val pathExt = lower.substringBefore('?').substringBefore('#').substringAfterLast('.', "")
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        // Reject HLS/DASH manifests and partial byte-range chunks.
        if (pathExt == "m3u8" || pathExt == "mpd" || mime == "application/vnd.apple.mpegurl" || mime == "application/x-mpegurl" || mime == "application/dash+xml") {
            return false
        }
        if ("bytestart=" in lower || "byteend=" in lower) return false
        if (pathExt in setOf("mp4", "webm", "m4a", "mov")) return true
        if (mime.startsWith("video/") || mime.startsWith("audio/")) return true
        // Recognize extensionless progressive CDN video URLs (TikTok, Instagram, Facebook).
        if ("mime_type=video" in lower || "/video/tos/" in lower) return true
        if ((".fbcdn.net/" in lower || ".cdninstagram.com/" in lower) && ("/o1/v/" in lower || "video." in lower) && pathExt !in setOf("jpg", "jpeg", "png", "webp", "js", "css")) {
            return true
        }
        return false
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
                ext in setOf("mp4", "webm", "mov") || mime.startsWith("video/") || "mime_type=video" in c.url.lowercase(Locale.ROOT) -> 2
                else -> 1
            }
        }
    }

    fun pickBest(candidates: List<MediaCandidate>): String? = pickBestCandidate(candidates)?.url
}

private const val DOM_MEDIA_EXTRACTOR_JS = """
(function() {
  var urls = [];
  var add = function(u) { if (u && typeof u === 'string' && u.indexOf('http') === 0) urls.push(u); };
  document.querySelectorAll('video, source').forEach(function(el) {
    add(el.currentSrc);
    add(el.src);
    add(el.getAttribute('src'));
  });
  document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]').forEach(function(m) {
    add(m.getAttribute('content'));
  });
  var scripts = document.querySelectorAll('#__UNIVERSAL_DATA_FOR_REHYDRATION__, script[type="application/ld+json"]');
  scripts.forEach(function(s) {
    var t = s.textContent || '';
    var re = /"(?:playAddr|downloadAddr|video_url|browser_native_hd_url|browser_native_sd_url|playable_url_quality_hd|playable_url|contentUrl)"\s*:\s*"([^"]+)"/g;
    var m;
    while ((m = re.exec(t)) !== null) {
      add(m[1].replace(/\\u002F/gi, '/').replace(/\\u0026/gi, '&').replace(/\\\//g, '/'));
    }
  });
  return JSON.stringify(urls);
})();
"""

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

    fun mergeCookies(vararg urlsToRead: String): String? {
        val cookieManager = CookieManager.getInstance()
        val pairs = LinkedHashMap<String, String>()
        urlsToRead.forEach { u ->
            runCatching { cookieManager.getCookie(u) }.getOrNull()?.split(';')?.forEach { part ->
                val idx = part.indexOf('=')
                if (idx > 0) {
                    val name = part.substring(0, idx).trim()
                    val value = part.substring(idx + 1).trim()
                    if (name.isNotEmpty()) pairs[name] = value
                }
            }
        }
        if (pairs.isEmpty()) return null
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun commitBestCandidate() {
        if (!captured.compareAndSet(false, true)) return
        val best = synchronized(candidates) { SnifferCandidatePicker.pickBestCandidate(candidates.toList()) }
        if (best != null) {
            val pageRef = best.referer ?: url
            val cookies = mergeCookies(best.url, pageRef, url)
            onCaptured(CapturedMedia(best.url, pageRef, cookies, PublicLinkExtractor.MOBILE_UA))
        }
    }

    fun addCandidate(candidate: String, mimeHint: String?, referer: String, forceAccept: Boolean = false) {
        if (captured.get()) return
        if (PlatformPolicyGuard.check(candidate) !is LinkCheckResult.Allowed) return
        val accepted = if (forceAccept) {
            !SnifferCandidatePicker.isAdOrTrackerUrl(candidate) && "bytestart=" !in candidate.lowercase(Locale.ROOT)
        } else {
            SnifferCandidatePicker.isMediaCandidate(candidate, mimeHint)
        }
        if (!accepted) return
        val shouldProbe = synchronized(candidates) {
            if (candidates.none { it.url == candidate }) {
                candidates.add(SnifferCandidatePicker.MediaCandidate(candidate, mimeHint, referer = referer))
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

    fun inspectDomForMedia(webView: WebView, pageUrl: String) {
        webView.evaluateJavascript(DOM_MEDIA_EXTRACTOR_JS) { rawResult ->
            if (rawResult.isNullOrBlank() || rawResult == "null") return@evaluateJavascript
            val innerJson = runCatching {
                (Json.parseToJsonElement(rawResult) as? JsonPrimitive)?.contentOrNull
            }.getOrNull() ?: return@evaluateJavascript
            val arr = runCatching { Json.parseToJsonElement(innerJson) as? JsonArray }.getOrNull() ?: return@evaluateJavascript
            arr.forEach { el ->
                val found = (el as? JsonPrimitive)?.contentOrNull ?: return@forEach
                addCandidate(found, "video/mp4", pageUrl, forceAccept = true)
            }
        }
    }

    DisposableEffect(url) {
        onDispose { mainHandler.removeCallbacksAndMessages(null) }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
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
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.userAgentString = PublicLinkExtractor.MOBILE_UA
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

                                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                                    val page = finishedUrl ?: url
                                    if (view != null && PlatformPolicyGuard.check(page) is LinkCheckResult.Allowed) {
                                        inspectDomForMedia(view, page)
                                        mainHandler.postDelayed({ inspectDomForMedia(view, page) }, 1_200L)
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
                                    addCandidate(candidate, accept, referer)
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
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.close)) }
            }
        }
    }
}
