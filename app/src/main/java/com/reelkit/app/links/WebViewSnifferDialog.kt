package com.reelkit.app.links

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.runtime.rememberCoroutineScope
import android.webkit.WebStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

internal fun hasRescuableSnifferCandidate(candidates: List<SnifferCandidatePicker.MediaCandidate>): Boolean =
    SnifferCandidatePicker.pickBestCandidate(candidates) != null

internal fun detachAndDestroyDeadWebView(view: WebView?) {
    if (view == null) return
    runCatching { (view.parent as? ViewGroup)?.removeView(view) }
    runCatching { view.stopLoading() }
    runCatching { view.webViewClient = WebViewClient() }
    runCatching { view.destroy() }
}

internal fun buildInstagramRestoredCookieStrings(rawCookieHeader: String): List<String> =
    rawCookieHeader.split(';').map { it.trim() }.filter { it.isNotEmpty() && it.indexOf('=') > 0 }.map { pair ->
        val httpOnly = pair.substringBefore('=').trim().lowercase(Locale.ROOT) in setOf("sessionid", "rur", "ds_user_id", "ig_did")
        "$pair; Domain=.instagram.com; Path=/; Secure; Max-Age=31536000" + if (httpOnly) "; HttpOnly" else ""
    }

internal fun isNonInstagramWebHost(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return false
    return uri.host?.lowercase(Locale.ROOT)?.let { host ->
        host != "instagram.com" && !host.endsWith(".instagram.com") &&
            host != "cdninstagram.com" && !host.endsWith(".cdninstagram.com") &&
            host != "fbcdn.net" && !host.endsWith(".fbcdn.net")
    } == true
}

private object SnifferHeadProbe {
    val client = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(2000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()

    fun fetchMeta(url: String, referer: String?, cookies: String?): Pair<String?, Long?> {
        return runCatching {
            val req = Request.Builder().url(url).head()
                .header("User-Agent", PublicLinkExtractor.MOBILE_UA)
                .apply { referer?.let { header("Referer", it) }; cookies?.let { header("Cookie", it) } }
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
    val mediaKind: ExtractedMediaKind = ExtractedMediaKind.VIDEO,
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
        val mediaKind: ExtractedMediaKind = ExtractedMediaKind.VIDEO,
        val priority: Int = 0,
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

    fun isImageCandidate(url: String, contentType: String? = null): Boolean {
        if (isAdOrTrackerUrl(url)) return false
        if (PublicLinkExtractor.normalizeImageUrl(url) == null) return false
        val lower = url.lowercase(Locale.ROOT)
        val pathExt = lower.substringBefore('?').substringBefore('#').substringAfterLast('.', "")
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (pathExt in setOf("jpg", "jpeg", "png", "webp", "gif")) return true
        if (mime.startsWith("image/") && mime != "image/svg+xml") return true
        return "pbs.twimg.com/media/" in lower || "i.redd.it/" in lower || "i.pinimg.com/originals/" in lower
    }

    fun pickBestCandidate(candidates: List<MediaCandidate>): MediaCandidate? {
        val clean = candidates.filterNot { isAdOrTrackerUrl(it.url) }
        if (clean.isEmpty()) return null
        val avCandidates = clean.filter { it.mediaKind != ExtractedMediaKind.IMAGE }
        val pool = avCandidates.ifEmpty { clean }
        val largest = pool.filter { (it.contentLength ?: 0L) > 0L }.maxByOrNull { it.contentLength ?: 0L }
        if (largest != null) return largest
        return pool.maxByOrNull { c ->
            val ext = c.url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = c.contentType?.lowercase(Locale.ROOT).orEmpty()
            c.priority * 10 + when {
                c.mediaKind == ExtractedMediaKind.VIDEO && (ext in setOf("mp4", "webm", "mov") || mime.startsWith("video/") || "mime_type=video" in c.url.lowercase(Locale.ROOT)) -> 3
                c.mediaKind != ExtractedMediaKind.IMAGE -> 2
                else -> 1
            }
        }
    }

    fun pickBest(candidates: List<MediaCandidate>): String? = pickBestCandidate(candidates)?.url
}

private const val DOM_MEDIA_EXTRACTOR_JS = """
(function() {
  var videos = [];
  var images = [];
  var addV = function(u, priority) { if (u && typeof u === 'string' && u.indexOf('http') === 0) videos.push({url:u, priority:priority || 0}); };
  var addI = function(u) { if (u && typeof u === 'string' && u.indexOf('http') === 0) images.push(u); };
  document.querySelectorAll('video, source').forEach(function(el) {
    addV(el.currentSrc);
    addV(el.src);
    addV(el.getAttribute('src'));
  });
  document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]').forEach(function(m) {
    addV(m.getAttribute('content'));
  });
  var scripts = document.querySelectorAll('script');
  scripts.forEach(function(s) {
    var t = s.textContent || '';
    var reV = /"(?:playAddr|downloadAddr|video_url|browser_native_hd_url|browser_native_sd_url|playable_url_quality_hd|playable_url|contentUrl)"\s*:\s*"([^"]+)"/g;
    var m;
    while ((m = reV.exec(t)) !== null) {
      addV(m[1].replace(/\\u002F/gi, '/').replace(/\\u0026/gi, '&').replace(/\\\//g, '/'), /browser_native_hd_url|playable_url_quality_hd/.test(m[0]) ? 100 : 10);
    }
    var reI = /"(?:display_url|display_src)"\s*:\s*"([^"]+)"/g;
    while ((m = reI.exec(t)) !== null) {
      addI(m[1].replace(/\\u002F/gi, '/').replace(/\\u0026/gi, '&').replace(/\\\//g, '/'));
    }
  });
  document.querySelectorAll('img.EmbeddedMediaImage, img').forEach(function(img) {
    if (img.className && img.className.indexOf('EmbeddedMediaImage') >= 0) {
      addI(img.currentSrc || img.src);
    } else if ((img.naturalWidth || 0) >= 400 && (img.naturalHeight || 0) >= 300) {
      addI(img.currentSrc || img.src);
    }
  });
  document.querySelectorAll('meta[property="og:image"], meta[property="og:image:secure_url"], meta[name="twitter:image"]').forEach(function(m) {
    addI(m.getAttribute('content'));
  });
  return JSON.stringify({ videos: videos, images: images });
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
    val probeScope = rememberCoroutineScope()
    val captured = remember(url) { AtomicBoolean(false) }
    val visitedNonInstagramHost = remember(url) { AtomicBoolean(isNonInstagramWebHost(url)) }
    fun recordHost(loadedUrl: String) {
        if (isNonInstagramWebHost(loadedUrl)) visitedNonInstagramHost.set(true)
    }
    val candidates = remember(url) { mutableListOf<SnifferCandidatePicker.MediaCandidate>() }
    val dnsCache = remember(url) { ConcurrentHashMap<String, Pair<Boolean, Long>>() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var windowScheduled by remember(url) { mutableStateOf(false) }
    var webViewEpoch by remember(url) { mutableIntStateOf(0) }
    var rendererFailed by remember(url) { mutableStateOf(false) }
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
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return null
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
        val best = synchronized(candidates) { SnifferCandidatePicker.pickBestCandidate(candidates.toList()) } ?: return
        if (!captured.compareAndSet(false, true)) return
        val pageRef = best.referer ?: url
        val cookies = mergeCookies(best.url, pageRef, url)
        onCaptured(CapturedMedia(best.url, pageRef, cookies, PublicLinkExtractor.MOBILE_UA, best.mediaKind))
    }

    fun addCandidate(
        candidate: String,
        mimeHint: String?,
        referer: String,
        forceAccept: Boolean = false,
        kind: ExtractedMediaKind = ExtractedMediaKind.VIDEO,
        priority: Int = 0,
    ) {
        if (captured.get()) return
        val pagePlatform = (PlatformPolicyGuard.check(url) as? LinkCheckResult.Allowed)?.platform ?: LinkPlatform.OTHER_PUBLIC
        if (kind == ExtractedMediaKind.IMAGE && PublicLinkExtractor.isDefinitelyVideoUrl(url, pagePlatform)) return
        if (PlatformPolicyGuard.check(candidate) !is LinkCheckResult.Allowed) return
        val accepted = when {
            forceAccept && kind == ExtractedMediaKind.IMAGE -> PublicLinkExtractor.normalizeImageUrl(candidate) != null && !SnifferCandidatePicker.isAdOrTrackerUrl(candidate)
            forceAccept -> !SnifferCandidatePicker.isAdOrTrackerUrl(candidate) && "bytestart=" !in candidate.lowercase(Locale.ROOT)
            kind == ExtractedMediaKind.IMAGE -> SnifferCandidatePicker.isImageCandidate(candidate, mimeHint)
            else -> SnifferCandidatePicker.isMediaCandidate(candidate, mimeHint)
        }
        if (!accepted) return
        val shouldProbe = synchronized(candidates) {
            if (candidates.none { it.url == candidate }) {
                candidates.add(SnifferCandidatePicker.MediaCandidate(candidate, mimeHint, referer = referer, mediaKind = kind, priority = priority))
                true
            } else false
        }
        if (shouldProbe) {
            probeScope.launch(Dispatchers.IO) {
                val (headType, headLength) = SnifferHeadProbe.fetchMeta(candidate, referer, mergeCookies(candidate, referer))
                if (!captured.get() && (headType != null || headLength != null)) {
                    synchronized(candidates) {
                        val idx = candidates.indexOfFirst { it.url == candidate }
                        if (idx >= 0 && !captured.get()) {
                            val prev = candidates[idx]
                            candidates[idx] = prev.copy(
                                contentType = headType ?: prev.contentType,
                                contentLength = headLength ?: prev.contentLength,
                            )
                        }
                    }
                }
            }
            val avCount = synchronized(candidates) { candidates.count { it.mediaKind != ExtractedMediaKind.IMAGE } }
            if (avCount >= 4) {
                mainHandler.postDelayed({ commitBestCandidate() }, 500L)
            } else if (!windowScheduled) {
                windowScheduled = true
                mainHandler.postDelayed({ commitBestCandidate() }, 2_500L)
            }
        }
    }

    fun inspectDomForMedia(webView: WebView, pageUrl: String) {
        runCatching {
            webView.evaluateJavascript(DOM_MEDIA_EXTRACTOR_JS) { rawResult ->
                if (rawResult.isNullOrBlank() || rawResult == "null") return@evaluateJavascript
                val innerJson = runCatching {
                    (Json.parseToJsonElement(rawResult) as? JsonPrimitive)?.contentOrNull
                }.getOrNull() ?: return@evaluateJavascript
                val obj = runCatching { Json.parseToJsonElement(innerJson) as? JsonObject }.getOrNull() ?: return@evaluateJavascript
                (obj["videos"] as? JsonArray)?.forEach { el ->
                    val found = (el as? JsonObject)?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull } ?: (el as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    val priority = ((el as? JsonObject)?.get("priority") as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
                    addCandidate(found, "video/mp4", pageUrl, forceAccept = true, kind = ExtractedMediaKind.VIDEO, priority = priority)
                }
                val platform = (PlatformPolicyGuard.check(url) as? LinkCheckResult.Allowed)?.platform ?: LinkPlatform.DIRECT_MEDIA
                if (!PublicLinkExtractor.isDefinitelyVideoUrl(url, platform)) (obj["images"] as? JsonArray)?.forEach { el ->
                    val found = (el as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    addCandidate(found, "image/jpeg", pageUrl, forceAccept = true, kind = ExtractedMediaKind.IMAGE)
                }
            }
        }
    }

    DisposableEffect(url) {
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            runCatching {
                val manager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return@runCatching
                if (visitedNonInstagramHost.get() || !ProfileMediaExtractor.hasInstagramSession()) {
                    val instagramCookies = InstagramSessionStore.read()
                        ?: if (ProfileMediaExtractor.hasInstagramSession()) {
                            runCatching { manager.getCookie("https://www.instagram.com/") }.getOrNull()
                        } else null
                    runCatching { WebStorage.getInstance().deleteAllData() }
                    runCatching {
                        manager.removeAllCookies {
                            instagramCookies?.let(::buildInstagramRestoredCookieStrings)?.forEach {
                                runCatching { manager.setCookie("https://www.instagram.com/", it) }
                            }
                            runCatching { manager.flush() }
                        }
                    }
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.webview_open_page), style = MaterialTheme.typography.titleLarge)
                if (blockedError != null || rendererFailed) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                text = blockedError ?: stringResource(R.string.webview_unavailable),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (rendererFailed) {
                                TextButton(
                                    onClick = {
                                        mainHandler.removeCallbacksAndMessages(null)
                                        synchronized(candidates) { candidates.clear() }
                                        captured.set(false)
                                        windowScheduled = false
                                        rendererFailed = false
                                        blockedError = null
                                        webViewEpoch++
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.retry)) }
                            }
                        }
                    }
                }
                key(webViewEpoch) {
                    val webViewDestroyed = remember(url, webViewEpoch) { AtomicBoolean(false) }
                    val webViewHolder = remember(url, webViewEpoch) { arrayOfNulls<WebView>(1) }
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        factory = { ctx ->
                            val container = FrameLayout(ctx)
                            var created: WebView? = null
                            runCatching {
                                val wv = WebView(ctx).also { created = it }
                                wv.apply {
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
                                        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                            val canRescue = !captured.get() && synchronized(candidates) {
                                                hasRescuableSnifferCandidate(candidates.toList())
                                            }
                                            mainHandler.removeCallbacksAndMessages(null)
                                            webViewDestroyed.set(true)
                                            webViewHolder[0] = null
                                            detachAndDestroyDeadWebView(view)
                                            mainHandler.post {
                                                if (canRescue) commitBestCandidate()
                                                if (!captured.get()) {
                                                    rendererFailed = true
                                                    blockedError = context.getString(R.string.webview_unavailable)
                                                }
                                            }
                                            return true
                                        }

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
                                                    recordHost(next)
                                                    post { blockedError = null }
                                                    false
                                                }
                                            }
                                        }

                                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                                            val page = finishedUrl ?: url
                                            recordHost(page)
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
                                            recordHost(status.url)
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
                                            addCandidate(candidate, accept, referer, kind = ExtractedMediaKind.VIDEO)
                                            if (SnifferCandidatePicker.isImageCandidate(candidate, accept)) {
                                                addCandidate(candidate, accept, referer, kind = ExtractedMediaKind.IMAGE)
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }
                                    }
                                }
                                container.addView(
                                    wv,
                                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                                )
                                webViewHolder[0] = wv
                                if (PlatformPolicyGuard.check(url) is LinkCheckResult.Allowed) {
                                    wv.loadUrl(url)
                                }
                            }.onFailure {
                                webViewDestroyed.set(true)
                                webViewHolder[0] = null
                                detachAndDestroyDeadWebView(created)
                                rendererFailed = true
                                blockedError = context.getString(R.string.webview_unavailable)
                            }
                            container
                        },
                        onRelease = { container ->
                            val webView = webViewHolder[0]
                            webViewHolder[0] = null
                            if (webView != null && webViewDestroyed.compareAndSet(false, true)) {
                                runCatching { webView.stopLoading() }
                                runCatching { webView.loadUrl("about:blank") }
                                runCatching { webView.clearHistory() }
                                runCatching { webView.clearCache(false) }
                                runCatching { webView.webViewClient = WebViewClient() }
                                runCatching { webView.destroy() }
                            }
                            runCatching { container.removeAllViews() }
                        },
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.close)) }
            }
        }
    }
}
