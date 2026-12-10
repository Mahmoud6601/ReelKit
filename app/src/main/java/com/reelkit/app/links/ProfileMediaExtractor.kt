package com.reelkit.app.links

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reelkit.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ProfileSection { AVATAR, STORIES, HIGHLIGHTS, POSTS }

data class SelectableMediaItem(
    val id: String,
    val mediaUrl: String,
    val thumbnailUrl: String,
    val mediaKind: ExtractedMediaKind,
    val title: String? = null,
    val qualityLabel: String? = null,
    val postUrl: String? = null,
    val needsPostExtraction: Boolean = false,
    val referer: String? = null,
    val cookies: String? = null,
    val userAgent: String? = null,
)

data class HighlightTrayItem(
    val id: String,
    val title: String,
    val coverUrl: String,
)

data class ProfileBundle(
    val platform: LinkPlatform,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val avatarQualityLabel: String? = null,
    val stories: List<SelectableMediaItem> = emptyList(),
    val highlights: List<HighlightTrayItem> = emptyList(),
    val posts: List<SelectableMediaItem> = emptyList(),
    val isLoggedIn: Boolean = false,
    val storiesRequireLogin: Boolean = false,
    val highlightsRequireLogin: Boolean = false,
    val directHighlightId: String? = null,
    val initialSection: ProfileSection = ProfileSection.AVATAR,
    val sessionCookies: String? = null,
    val isPrivate: Boolean = false,
)

class ProfileNotFoundException(message: String = "Profile not found") : IllegalStateException(message)

data class ProfileLinkTarget(
    val platform: LinkPlatform,
    val username: String,
    val canonicalUrl: String,
    val initialSection: ProfileSection = ProfileSection.AVATAR,
    val directHighlightId: String? = null,
)

object ProfileMediaExtractor {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()

    private val igReservedPaths = setOf(
        "p", "reel", "reels", "tv", "stories", "explore", "accounts",
        "direct", "share", "api", "about", "legal", "developer", "directory",
    )

    private val igAuthAllowedHosts = setOf(
        "instagram.com",
        "facebook.com",
        "fbcdn.net",
        "cdninstagram.com",
        "fbsbx.com",
    )

    fun detectProfileTarget(url: String, platform: LinkPlatform): ProfileLinkTarget? {
        if (PlatformPolicyGuard.isBlockedUrl(url)) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val rawPath = uri.path.orEmpty().trim('/')
        val segments = rawPath.split('/').filter { it.isNotBlank() }

        return when (platform) {
            LinkPlatform.INSTAGRAM -> {
                if (segments.isEmpty()) return null
                val first = segments[0].lowercase(Locale.ROOT)
                if (first == "stories") {
                    if (segments.size >= 3 && segments[1].equals("highlights", ignoreCase = true)) {
                        val hid = segments[2].trim()
                        if (hid.isNotEmpty()) {
                            return ProfileLinkTarget(
                                platform = LinkPlatform.INSTAGRAM,
                                username = "highlight",
                                canonicalUrl = "https://www.instagram.com/stories/highlights/$hid/",
                                initialSection = ProfileSection.HIGHLIGHTS,
                                directHighlightId = "highlight:$hid",
                            )
                        }
                    }
                    if (segments.size >= 2) {
                        val user = segments[1].removePrefix("@")
                        if (user.isNotBlank() && user.lowercase(Locale.ROOT) !in igReservedPaths) {
                            return ProfileLinkTarget(
                                platform = LinkPlatform.INSTAGRAM,
                                username = user,
                                canonicalUrl = "https://www.instagram.com/$user/",
                                initialSection = ProfileSection.STORIES,
                            )
                        }
                    }
                    return null
                }
                if (first in igReservedPaths) return null
                if (segments.size > 1 && !(segments.size == 2 && segments[1].lowercase(Locale.ROOT) in setOf("reels", "tagged", "feed"))) return null
                val username = segments[0].removePrefix("@")
                if (username.isBlank()) null
                else ProfileLinkTarget(
                    platform = LinkPlatform.INSTAGRAM,
                    username = username,
                    canonicalUrl = "https://www.instagram.com/$username/",
                    initialSection = ProfileSection.AVATAR,
                )
            }
            LinkPlatform.TIKTOK -> {
                if (segments.size == 1 && segments[0].startsWith("@") && segments[0].length > 1) {
                    val user = segments[0].removePrefix("@")
                    ProfileLinkTarget(
                        platform = LinkPlatform.TIKTOK,
                        username = user,
                        canonicalUrl = "https://www.tiktok.com/@$user",
                        initialSection = ProfileSection.AVATAR,
                    )
                } else null
            }
            LinkPlatform.FACEBOOK -> {
                val first = segments.firstOrNull()?.lowercase(Locale.ROOT) ?: return null
                val numericId = if (first == "profile.php") {
                    uri.query.orEmpty().split('&').firstNotNullOfOrNull { part ->
                        part.substringAfter("id=", "").takeIf { part.startsWith("id=") && it.matches(Regex("\\d+")) }
                    }
                } else if (segments.size >= 3 && first == "people") segments[2].takeIf { it.matches(Regex("\\d+")) } else null
                if (numericId != null) ProfileLinkTarget(platform, numericId, "https://www.facebook.com/profile.php?id=$numericId")
                else {
                    val reserved = setOf("share", "reel", "reels", "watch", "videos", "photo", "posts", "groups", "events", "marketplace", "permalink.php", "story.php", "login", "profile.php", "people")
                    if (segments.size == 1 && first !in reserved && !uri.host.equals("fb.watch", true)) ProfileLinkTarget(platform, segments[0], url.substringBefore('?')) else null
                }
            }
            LinkPlatform.X_TWITTER, LinkPlatform.PINTEREST -> {
                val reserved = when (platform) {
                    LinkPlatform.X_TWITTER -> setOf("i", "explore", "home", "search", "hashtag", "status", "statuses", "settings", "intent")
                    LinkPlatform.PINTEREST -> setOf("pin", "search", "ideas", "today", "business", "settings")
                    else -> setOf("share", "reel", "reels", "watch", "videos", "photo", "posts", "groups", "events", "marketplace", "permalink.php", "story.php", "login", "profile.php")
                }
                if (segments.size == 1 && segments[0].lowercase(Locale.ROOT) !in reserved && uri.host !in setOf("pin.it", "fb.watch")) ProfileLinkTarget(platform, segments[0], url.substringBefore('?')) else null
            }
            LinkPlatform.REDDIT -> if (segments.size == 2 && segments[0].lowercase(Locale.ROOT) in setOf("u", "user")) ProfileLinkTarget(platform, segments[1], "https://www.reddit.com/user/${segments[1]}/") else null
            else -> null
        }
    }

    internal const val INSTAGRAM_WEB_LOGIN_URL = "https://www.instagram.com/accounts/login/"

    internal sealed interface InstagramAuthUrlAction {
        data object Allow : InstagramAuthUrlAction
        data class RedirectMainFrame(val targetHttpsUrl: String) : InstagramAuthUrlAction
        data object Block : InstagramAuthUrlAction
    }

    fun hasInstagramSession(): Boolean = !readLocalInstagramCookies().isNullOrBlank()

    internal fun isAllowedInstagramAuthNavigationHost(host: String?): Boolean = matchesAuthHost(host, setOf("instagram.com", "facebook.com", "meta.com", "threads.com", "threads.net"))
    internal fun isAllowedInstagramAuthResourceHost(host: String?): Boolean = isAllowedInstagramAuthNavigationHost(host) || matchesAuthHost(host, setOf("cdninstagram.com", "fbcdn.net", "fbsbx.com", "facebook.net", "fb.com", "ig.me", "tfbnw.net", "akamaihd.net", "whatsapp.com", "whatsapp.net", "google.com", "gstatic.com", "recaptcha.net", "googleapis.com", "arkoselabs.com", "funcaptcha.com", "cloudflare.com"))
    private fun matchesAuthHost(host: String?, domains: Set<String>): Boolean {
        val h = host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return false
        return domains.any { h == it || h.endsWith(".$it") }
    }
    internal fun isAllowedInstagramAuthHost(host: String?) = isAllowedInstagramAuthResourceHost(host)
    internal fun isUnauthenticatedInstagramRootLanding(rawUrl: String?): Boolean {
        val httpUrl = rawUrl?.trim()?.toHttpUrlOrNull() ?: return false
        if (!httpUrl.isHttps) return false
        val host = httpUrl.host.lowercase(Locale.ROOT)
        if (host !in setOf("instagram.com", "www.instagram.com", "m.instagram.com")) return false
        if (httpUrl.encodedPath.trim('/').isNotEmpty()) return false
        val query = httpUrl.encodedQuery?.lowercase(Locale.ROOT).orEmpty()
        return listOf("challenge", "checkpoint", "__coig_challenged", "two_factor", "confirm").none { it in query }
    }

    internal fun shouldAutoRedirectPreLoginSplash(
        sawLoginForm: Boolean,
        didPreLoginSplashRedirect: Boolean,
        hasAuthInput: Boolean,
        hasChallenge: Boolean,
        hasSplashActionLink: Boolean,
        currentUrl: String?,
    ): Boolean {
        if (sawLoginForm || didPreLoginSplashRedirect) return false
        if (hasAuthInput || hasChallenge || !hasSplashActionLink) return false
        return isUnauthenticatedInstagramRootLanding(currentUrl)
    }

    internal fun classifyInstagramAuthUrl(rawUrl: String?, isMainFrame: Boolean): InstagramAuthUrlAction {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return InstagramAuthUrlAction.Block
        val scheme = trimmed.substringBefore(':', "").lowercase(Locale.ROOT)
        if (!isMainFrame && scheme in setOf("about", "data", "blob")) return InstagramAuthUrlAction.Allow
        if (isMainFrame && trimmed.equals("about:blank", ignoreCase = true)) return InstagramAuthUrlAction.Allow
        if (scheme in setOf("intent", "instagram", "fb", "threads", "market")) {
            if (!isMainFrame) return InstagramAuthUrlAction.Block
            val fallbackRaw = trimmed.split(';').firstOrNull { it.startsWith("S.browser_fallback_url=", ignoreCase = true) }
                ?.substringAfter('=')
                ?.let { runCatching { Uri.decode(it) }.getOrNull() }
                ?.trim()
            if (!fallbackRaw.isNullOrBlank() &&
                classifyInstagramAuthUrl(fallbackRaw, isMainFrame = true) == InstagramAuthUrlAction.Allow &&
                !isUnauthenticatedInstagramRootLanding(fallbackRaw)
            ) {
                return InstagramAuthUrlAction.RedirectMainFrame(fallbackRaw)
            }
            return InstagramAuthUrlAction.RedirectMainFrame(INSTAGRAM_WEB_LOGIN_URL)
        }
        if (scheme != "https") return InstagramAuthUrlAction.Block
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return InstagramAuthUrlAction.Block
        if (PlatformPolicyGuard.isBlockedHost(httpUrl.host) || PlatformPolicyGuard.isDisallowedLiteralHost(httpUrl.host)) {
            return InstagramAuthUrlAction.Block
        }
        return if (isMainFrame) {
            if (isAllowedInstagramAuthNavigationHost(httpUrl.host)) InstagramAuthUrlAction.Allow else InstagramAuthUrlAction.Block
        } else {
            if (isAllowedInstagramAuthResourceHost(httpUrl.host)) InstagramAuthUrlAction.Allow else InstagramAuthUrlAction.Block
        }
    }

    internal fun isSafeInstagramLoginSubresourceUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val scheme = trimmed.substringBefore(':', "").lowercase(Locale.ROOT)
        if (scheme in setOf("about", "data", "blob")) return true
        if (scheme != "https") return false
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return false
        return !PlatformPolicyGuard.isBlockedHost(httpUrl.host) && !PlatformPolicyGuard.isDisallowedLiteralHost(httpUrl.host)
    }

    internal fun isPendingInstagramAuthRoute(rawUrl: String?): Boolean {
        val httpUrl = rawUrl?.trim()?.toHttpUrlOrNull() ?: return true
        if (!httpUrl.isHttps) return true
        val host = httpUrl.host.lowercase(Locale.ROOT)
        if (host != "instagram.com" && !host.endsWith(".instagram.com")) return true
        val path = httpUrl.encodedPath.lowercase(Locale.ROOT)
        val pendingPrefixes = listOf("/challenge", "/checkpoint", "/accounts/login", "/two_factor", "/consent", "/privacypolicy")
        if (pendingPrefixes.any { path == it || path.startsWith("$it/") || path.contains("$it/") }) {
            return true
        }
        val query = httpUrl.encodedQuery?.lowercase(Locale.ROOT).orEmpty()
        return listOf("__coig_challenged", "challenge", "checkpoint").any { it in query }
    }

    internal fun cleanWebViewAuthUserAgent(rawUa: String?): String {
        if (rawUa.isNullOrBlank()) return PublicLinkExtractor.MOBILE_UA
        return rawUa.replace(Regex("; wv", RegexOption.IGNORE_CASE), "").replace(Regex("Version/\\d+\\.\\d+\\s+"), "").replace(Regex("\\s+"), " ").trim()
    }
    internal fun avatarResolutionRank(url: String?): Int = when {
        url.isNullOrBlank() -> 0
        listOf("s150x150", "p150x150").any { url.contains(it, true) } -> 150
        listOf("s320x320", "p320x320").any { url.contains(it, true) } -> 320
        listOf("s640x640", "p640x640").any { url.contains(it, true) } -> 640
        else -> 1080
    }
    internal fun extractAvatarAssetId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = url.trim().substringBefore('?').substringBefore('#')
        val fileName = path.substringAfterLast('/', "").trim().lowercase(Locale.ROOT)
        if (fileName.isEmpty()) return null
        val stem = fileName.replace(Regex("\\.(jpg|jpeg|png|webp|heic|gif)$"), "")
        return stem.takeIf { it.isNotBlank() }
    }
    internal fun canAcceptSecondaryAvatarUpgrade(
        liveAvatarUrl: String?,
        secondaryCandidateUrl: String?,
    ): Boolean {
        if (secondaryCandidateUrl.isNullOrBlank()) return false
        if (liveAvatarUrl.isNullOrBlank()) return true
        val liveId = extractAvatarAssetId(liveAvatarUrl) ?: return false
        val candidateId = extractAvatarAssetId(secondaryCandidateUrl) ?: return false
        return liveId == candidateId
    }
    internal fun decodeHtmlEntitiesForUrl(raw: String): String = android.text.Html.fromHtml(raw.replace("&#064;", "@").replace("&#64;", "@").replace("&#x40;", "@").replace("&amp;", "&"), android.text.Html.FROM_HTML_MODE_LEGACY).toString()
    internal fun parseThreadsHdAvatarIfMatching(body: String, expectedUsername: String): String? {
        val canonicalTags = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(body)
            .mapNotNull { match ->
                if (!Regex("""\brel=["']canonical["']""", RegexOption.IGNORE_CASE).containsMatchIn(match.value)) null
                else Regex("""\bhref=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(match.value)?.groupValues?.get(1)
            }.toList()
        val matchesUser = (listOfNotNull(metaValue(body, "og:url")) + canonicalTags).any { raw ->
            val canonical = runCatching { URI(decodeHtmlEntitiesForUrl(raw)) }.getOrNull()
            canonical?.host?.lowercase(Locale.ROOT) in setOf("threads.net", "www.threads.net", "threads.com", "www.threads.com") &&
                canonical?.path?.trim('/')?.equals("@${expectedUsername}", true) == true
        }
        if (!matchesUser) return null
        val normalized = PublicLinkExtractor.unescapeBody(body)
        val versions = Regex(""""hd_profile_pic_versions"\s*:\s*(\[[^\]]+\])""").find(normalized)?.groupValues?.get(1)
        val hd = versions?.let { runCatching { pickHighestCandidateUrl(json.parseToJsonElement(it) as? JsonArray).first }.getOrNull() }
        return hd?.let { PublicLinkExtractor.normalizeImageUrl(it, true) } ?: metaImage(body)
    }

    internal fun igMobileUserInfoRequest(userId: String, cookies: String?): Request = Request.Builder()
        .url("https://i.instagram.com/api/v1/users/$userId/info/")
        .header("User-Agent", "Instagram 317.0.0.34.109 Android (34/14; 420dpi; 1080x2400; Google/google; Pixel 8; shiba; shiba; en_US; 567067343)")
        .header("x-ig-app-id", "567067343").header("Accept", "*/*").header("Accept-Language", "en-US")
        .apply { if (!cookies.isNullOrBlank()) header("Cookie", cookies) }.build()

    internal fun parseInstagramCookieMap(rawCookies: String?): LinkedHashMap<String, String> {
        val pairs = LinkedHashMap<String, String>()
        rawCookies?.split(';')?.forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val name = part.substring(0, idx).trim()
                val value = part.substring(idx + 1).trim()
                if (name.isNotEmpty()) pairs[name] = value
            }
        }
        return pairs
    }

    internal fun hasValidInstagramSessionCookie(rawCookies: String?): Boolean {
        val sessionId = parseInstagramCookieMap(rawCookies)["sessionid"] ?: return false
        val unquoted = sessionId.trim().removeSurrounding("\"")
        if (unquoted.length < 8) return false
        val lower = unquoted.lowercase(Locale.ROOT)
        return lower !in setOf("deleted", "null", "none")
    }

    internal fun seedInstagramSessionCookies(jar: InMemoryCookieJar, rawCookies: String?) {
        if (!hasValidInstagramSessionCookie(rawCookies)) return
        val instagramUrl = "https://www.instagram.com/".toHttpUrlOrNull() ?: return
        val cookies = parseInstagramCookieMap(rawCookies).entries.mapNotNull { (name, value) ->
            Cookie.parse(instagramUrl, "$name=$value; Domain=.instagram.com; Path=/; Secure")
        }
        if (cookies.isNotEmpty()) jar.saveFromResponse(instagramUrl, cookies)
    }

    internal fun isInstagramLoginRequiredPayload(body: String, finalUrl: String? = null): Boolean {
        val path = finalUrl?.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.ROOT).orEmpty()
        if (path.startsWith("/accounts/login")) return true
        if (body.isBlank()) return false
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return false
        val status = (obj["status"] as? JsonPrimitive)?.contentOrNull
        val msg = (obj["message"] as? JsonPrimitive)?.contentOrNull?.lowercase(Locale.ROOT).orEmpty()
        val requireLogin = (obj["require_login"] as? JsonPrimitive)?.booleanOrNull == true
        return requireLogin || (status == "fail" && msg in setOf("login_required", "checkpoint_required"))
    }

    internal enum class SessionVerificationResult {
        VERIFIED,
        REJECTED_AUTH,
        TRANSIENT_FAILURE,
    }

    internal fun isVerifiedInstagramApiSessionResponse(httpCode: Int, body: String, finalUrl: String? = null): Boolean {
        if (httpCode !in 200..299 || body.isBlank()) return false
        if (isInstagramLoginRequiredPayload(body, finalUrl)) return false
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return false
        val status = (obj["status"] as? JsonPrimitive)?.contentOrNull
        return status == "ok" || obj["user"] is JsonObject || obj["reels_media"] is JsonArray || obj["tray"] is JsonArray
    }

    internal fun classifyInstagramSessionProbeResult(
        httpCode: Int,
        body: String,
        finalUrl: String? = null,
    ): SessionVerificationResult {
        if (isVerifiedInstagramApiSessionResponse(httpCode, body, finalUrl)) {
            return SessionVerificationResult.VERIFIED
        }
        if (httpCode == 401 || isInstagramLoginRequiredPayload(body, finalUrl)) {
            return SessionVerificationResult.REJECTED_AUTH
        }
        return SessionVerificationResult.TRANSIENT_FAILURE
    }

    internal suspend fun verifyInstagramSessionDetailed(cookies: String): SessionVerificationResult = withContext(Dispatchers.IO) {
        if (!hasValidInstagramSessionCookie(cookies)) return@withContext SessionVerificationResult.REJECTED_AUTH
        val verifyClient = client.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
        val primaryResult = runCatching {
            verifyClient.newCall(
                igApiRequest("https://www.instagram.com/api/v1/feed/reels_tray/", cookies, "https://www.instagram.com/"),
            ).execute().use { resp ->
                classifyInstagramSessionProbeResult(
                    httpCode = resp.code,
                    body = resp.body?.string().orEmpty(),
                    finalUrl = resp.request.url.toString(),
                )
            }
        }.getOrDefault(SessionVerificationResult.TRANSIENT_FAILURE)
        if (primaryResult != SessionVerificationResult.TRANSIENT_FAILURE) {
            return@withContext primaryResult
        }
        val dsUserId = parseInstagramCookieMap(cookies)["ds_user_id"]?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: return@withContext SessionVerificationResult.TRANSIENT_FAILURE
        runCatching {
            verifyClient.newCall(igMobileUserInfoRequest(dsUserId, cookies)).execute().use { resp ->
                classifyInstagramSessionProbeResult(
                    httpCode = resp.code,
                    body = resp.body?.string().orEmpty(),
                    finalUrl = resp.request.url.toString(),
                )
            }
        }.getOrDefault(SessionVerificationResult.TRANSIENT_FAILURE)
    }

    suspend fun verifyInstagramSessionCookies(cookies: String): Boolean =
        verifyInstagramSessionDetailed(cookies) == SessionVerificationResult.VERIFIED

    internal fun readRawWebViewInstagramCookies(): String? = runCatching {
        val cm = CookieManager.getInstance()
        val merged = LinkedHashMap<String, String>()
        merged.putAll(parseInstagramCookieMap(cm.getCookie("https://i.instagram.com/")))
        merged.putAll(parseInstagramCookieMap(cm.getCookie("https://www.instagram.com/")))
        val joined = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        joined.takeIf { hasValidInstagramSessionCookie(it) }
    }.getOrNull()

    fun readLocalInstagramCookies(): String? =
        InstagramSessionStore.read() ?: readRawWebViewInstagramCookies()

    fun clearLocalInstagramCookies() {
        InstagramSessionStore.clear()
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
    }

    private fun extractCsrfToken(cookies: String?): String =
        cookies?.split(';')?.firstNotNullOfOrNull { part ->
            val trimmed = part.trim()
            if (trimmed.startsWith("csrftoken=")) trimmed.removePrefix("csrftoken=").trim() else null
        }.orEmpty()

    internal fun igApiRequest(url: String, cookies: String?, referer: String): Request {
        val csrf = extractCsrfToken(cookies)
        return Request.Builder()
            .url(url)
            .header("User-Agent", PublicLinkExtractor.DESKTOP_UA)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("x-ig-app-id", "936619743392459")
            .header("X-ASBD-ID", "129477")
            .header("X-IG-WWW-Claim", "0")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .apply {
                if (!cookies.isNullOrBlank()) header("Cookie", cookies)
                if (csrf.isNotBlank()) header("X-CSRFToken", csrf)
            }
            .build()
    }

    private fun pickHighestCandidateUrl(candidates: JsonArray?): Pair<String?, String?> {
        if (candidates == null) return null to null
        val best = candidates
            .mapNotNull { it as? JsonObject }
            .maxByOrNull { obj ->
                val w = (obj["width"] as? JsonPrimitive)?.intOrNull ?: 0
                val h = (obj["height"] as? JsonPrimitive)?.intOrNull ?: 0
                w.toLong() * h.toLong()
            } ?: return null to null
        val rawUrl = (best["url"] as? JsonPrimitive)?.contentOrNull ?: return null to null
        val w = (best["width"] as? JsonPrimitive)?.intOrNull ?: 0
        val h = (best["height"] as? JsonPrimitive)?.intOrNull ?: 0
        return rawUrl to PublicLinkExtractor.qualityLabelFor(w, h)
    }

    internal fun parseInstagramReelItems(rootElement: JsonElement?, cookies: String?): List<SelectableMediaItem> {
        if (rootElement == null) return emptyList()
        val items = mutableListOf<SelectableMediaItem>()
        val reelsArr = ((rootElement as? JsonObject)?.get("reels_media") as? JsonArray)
            ?: ((rootElement as? JsonObject)?.get("reels") as? JsonObject)?.values?.toList()
            ?: emptyList()
        for (reel in reelsArr) {
            val mediaArr = (reel as? JsonObject)?.get("items") as? JsonArray ?: continue
            for (item in mediaArr) {
                val obj = item as? JsonObject ?: continue
                val id = (obj["id"] ?: obj["pk"])?.let { (it as? JsonPrimitive)?.contentOrNull } ?: continue
                val videoVersions = obj["video_versions"] as? JsonArray
                val imageCandidates = (obj["image_versions2"] as? JsonObject)?.get("candidates") as? JsonArray
                val (thumbRaw, _) = pickHighestCandidateUrl(imageCandidates)
                val thumbUrl = thumbRaw?.let { PublicLinkExtractor.normalizeImageUrl(it) } ?: ""
                if (videoVersions != null && videoVersions.isNotEmpty()) {
                    val (vidRaw, qLabel) = pickHighestCandidateUrl(videoVersions)
                    val safeVid = vidRaw?.let { PublicLinkExtractor.normalizeVideoUrl(it) }
                    if (safeVid != null) {
                        items.add(
                            SelectableMediaItem(
                                id = id,
                                mediaUrl = safeVid,
                                thumbnailUrl = thumbUrl,
                                mediaKind = ExtractedMediaKind.VIDEO,
                                qualityLabel = qLabel,
                                referer = "https://www.instagram.com/",
                                cookies = cookies,
                                userAgent = PublicLinkExtractor.DESKTOP_UA,
                            ),
                        )
                        continue
                    }
                }
                val (imgRaw, qLabel) = pickHighestCandidateUrl(imageCandidates)
                val safeImg = imgRaw?.let { PublicLinkExtractor.normalizeImageUrl(it) }
                if (safeImg != null) {
                    items.add(
                        SelectableMediaItem(
                            id = id,
                            mediaUrl = safeImg,
                            thumbnailUrl = thumbUrl.ifBlank { safeImg },
                            mediaKind = ExtractedMediaKind.IMAGE,
                            qualityLabel = qLabel ?: "Original",
                            referer = "https://www.instagram.com/",
                            cookies = cookies,
                            userAgent = PublicLinkExtractor.DESKTOP_UA,
                        ),
                    )
                }
            }
        }
        return items
    }

    internal fun parseInstagramHighlightsTray(rootElement: JsonElement?): List<HighlightTrayItem> {
        val tray = (rootElement as? JsonObject)?.get("tray") as? JsonArray ?: return emptyList()
        return tray.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.ifBlank { "Highlight" } ?: "Highlight"
            val coverRaw = ((obj["cover_media"] as? JsonObject)
                ?.get("cropped_image_version") as? JsonObject)
                ?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull }
            val cover = coverRaw?.let { PublicLinkExtractor.normalizeImageUrl(it) }.orEmpty()
            HighlightTrayItem(id = id, title = title, coverUrl = cover)
        }
    }

    internal fun parseInstagramAuthProfileJson(
        body: String,
        fallbackUsername: String,
        cookies: String?,
    ): Pair<String?, ProfileBundle?> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null to null
        val user = (root["data"] as? JsonObject)?.get("user") as? JsonObject ?: return null to null
        val userId = (user["id"] as? JsonPrimitive)?.contentOrNull
        val username = (user["username"] as? JsonPrimitive)?.contentOrNull ?: fallbackUsername
        val fullName = (user["full_name"] as? JsonPrimitive)?.contentOrNull?.ifBlank { username } ?: username
        val avatarRaw = ((user["hd_profile_pic_url_info"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
            ?: (user["profile_pic_url_hd"] as? JsonPrimitive)?.contentOrNull
            ?: (user["profile_pic_url"] as? JsonPrimitive)?.contentOrNull
        val avatarUrl = avatarRaw?.let { PublicLinkExtractor.normalizeImageUrl(it, allowSmallAvatar = true) }

        val edges = ((user["edge_owner_to_timeline_media"] as? JsonObject)?.get("edges") as? JsonArray) ?: JsonArray(emptyList())
        val posts = edges.mapNotNull { edge ->
            val node = (edge as? JsonObject)?.get("node") as? JsonObject ?: return@mapNotNull null
            val shortcode = (node["shortcode"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val isVideo = (node["is_video"] as? JsonPrimitive)?.booleanOrNull == true
            val thumbRaw = (node["display_url"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val thumb = PublicLinkExtractor.normalizeImageUrl(thumbRaw) ?: return@mapNotNull null
            val videoRaw = (node["video_url"] as? JsonPrimitive)?.contentOrNull
            val videoSafe = videoRaw?.let { PublicLinkExtractor.normalizeVideoUrl(it) }
            val dims = node["dimensions"] as? JsonObject
            val w = (dims?.get("width") as? JsonPrimitive)?.intOrNull ?: 0
            val h = (dims?.get("height") as? JsonPrimitive)?.intOrNull ?: 0
            val qLabel = PublicLinkExtractor.qualityLabelFor(w, h)
            val postUrl = if (isVideo) "https://www.instagram.com/reel/$shortcode/" else "https://www.instagram.com/p/$shortcode/"
            SelectableMediaItem(
                id = shortcode,
                mediaUrl = videoSafe ?: thumb,
                thumbnailUrl = thumb,
                mediaKind = if (isVideo) ExtractedMediaKind.VIDEO else ExtractedMediaKind.IMAGE,
                qualityLabel = qLabel,
                postUrl = postUrl,
                needsPostExtraction = true,
                referer = "https://www.instagram.com/",
                cookies = cookies,
                userAgent = PublicLinkExtractor.DESKTOP_UA,
            )
        }

        return userId to ProfileBundle(
            platform = LinkPlatform.INSTAGRAM,
            username = username,
            displayName = fullName,
            avatarUrl = avatarUrl,
            avatarQualityLabel = if (avatarUrl != null) "HD" else null,
            posts = posts,
            isLoggedIn = !cookies.isNullOrBlank(),
            isPrivate = (user["is_private"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    internal fun parseInstagramPublicEmbedProfile(body: String, fallbackUsername: String): ProfileBundle? {
        PublicLinkExtractor.jsonCandidates(body).firstNotNullOfOrNull { candidate ->
            parseInstagramAuthProfileJson(candidate, fallbackUsername, null).second
                ?.takeIf { it.avatarUrl != null || it.posts.isNotEmpty() }
        }?.let { return it.copy(storiesRequireLogin = true, highlightsRequireLogin = true) }
        val normalized = body
            .replace("""\\\\/""", "/")
            .replace("""\\\/""", "/")
            .replace("""\/""", "/")
            .replace("""\\u0026""", "&", ignoreCase = true)
            .replace("""\u0026""", "&", ignoreCase = true)
            .replace("""\\u0025""", "%", ignoreCase = true)
            .replace("""\u0025""", "%", ignoreCase = true)
            .replace("&amp;", "&")
            .replace("""\"""", "\"")
        val avatarRaw = Regex(""""hd_profile_pic_url_info"\s*:\s*\{[^}]*"url"\s*:\s*"(https?://[^"]+)"""").find(normalized)?.groupValues?.get(1)
            ?: Regex(""""profile_pic_url_hd"\s*:\s*"(https?://[^"]+)"""").find(normalized)?.groupValues?.get(1)
            ?: Regex(""""profile_pic_url"\s*:\s*"(https?://[^"]+)"""").find(normalized)?.groupValues?.get(1)
            ?: metaImage(normalized)
        val avatarUrl = avatarRaw?.let { PublicLinkExtractor.normalizeImageUrl(it, allowSmallAvatar = true) }
        val fullName = Regex(""""full_name"\s*:\s*"([^"]+)"""").find(normalized)?.groupValues?.get(1)?.ifBlank { fallbackUsername }
            ?: fallbackUsername

        val posts = mutableListOf<SelectableMediaItem>()
        val seenCodes = HashSet<String>()

        PublicLinkExtractor.extractJsonArraysAfterKey(normalized, "graphql_media").forEach { mediaArr ->
            mediaArr.forEach { entry ->
                val node = ((entry as? JsonObject)?.get("shortcode_media") as? JsonObject)
                    ?: (entry as? JsonObject)
                    ?: return@forEach
                val code = (node["shortcode"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val dispRaw = (node["display_url"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val disp = PublicLinkExtractor.normalizeImageUrl(dispRaw) ?: return@forEach
                val isVid = (node["is_video"] as? JsonPrimitive)?.booleanOrNull == true
                val dims = node["dimensions"] as? JsonObject
                val w = (dims?.get("width") as? JsonPrimitive)?.intOrNull ?: 0
                val h = (dims?.get("height") as? JsonPrimitive)?.intOrNull ?: 0
                if (seenCodes.add(code)) {
                    posts.add(
                        SelectableMediaItem(
                            id = code,
                            mediaUrl = disp,
                            thumbnailUrl = disp,
                            mediaKind = if (isVid) ExtractedMediaKind.VIDEO else ExtractedMediaKind.IMAGE,
                            qualityLabel = PublicLinkExtractor.qualityLabelFor(w, h) ?: if (!isVid) "Original" else null,
                            postUrl = if (isVid) "https://www.instagram.com/reel/$code/" else "https://www.instagram.com/p/$code/",
                            needsPostExtraction = true,
                            referer = "https://www.instagram.com/",
                            userAgent = PublicLinkExtractor.DESKTOP_UA,
                        ),
                    )
                }
            }
        }

        if (posts.isEmpty()) {
            val itemRegex = Regex(""""shortcode"\s*:\s*"([A-Za-z0-9_-]{5,})"[^\}]{0,400}?"is_video"\s*:\s*(true|false)[\s\S]{0,400}?"display_url"\s*:\s*"(https?://[^"]+)"""")
            itemRegex.findAll(normalized).forEach { m ->
                val code = m.groupValues[1]
                val isVid = m.groupValues[2] == "true"
                val disp = PublicLinkExtractor.normalizeImageUrl(m.groupValues[3]) ?: return@forEach
                if (seenCodes.add(code)) {
                    posts.add(
                        SelectableMediaItem(
                            id = code,
                            mediaUrl = disp,
                            thumbnailUrl = disp,
                            mediaKind = if (isVid) ExtractedMediaKind.VIDEO else ExtractedMediaKind.IMAGE,
                            postUrl = if (isVid) "https://www.instagram.com/reel/$code/" else "https://www.instagram.com/p/$code/",
                            needsPostExtraction = true,
                            referer = "https://www.instagram.com/",
                            userAgent = PublicLinkExtractor.DESKTOP_UA,
                        ),
                    )
                }
            }
        }

        if (avatarUrl == null && posts.isEmpty()) return null
        return ProfileBundle(
            platform = LinkPlatform.INSTAGRAM,
            username = fallbackUsername,
            displayName = fullName,
            avatarUrl = avatarUrl,
            avatarQualityLabel = if (avatarUrl != null) "Public" else null,
            posts = posts,
            isLoggedIn = false,
            storiesRequireLogin = true,
            highlightsRequireLogin = true,
            isPrivate = Regex(""""is_private"\s*:\s*(true|false)""").find(normalized)?.groupValues?.get(1) == "true",
        )
    }

    internal fun parseTikTokProfileHtml(body: String, fallbackUsername: String): ProfileBundle? {
        val scriptMatch = Regex(
            """<script[^>]+id=["']__UNIVERSAL_DATA_FOR_REHYDRATION__["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(body)
        val rawJson = scriptMatch?.groupValues?.get(1) ?: body
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return null
        val userObj = findKeyObject(root, "user")
        val avatarRaw = listOf("avatarLarger", "avatarMedium", "avatarThumb").firstNotNullOfOrNull { k ->
            (userObj?.get(k) as? JsonPrimitive)?.contentOrNull?.let { PublicLinkExtractor.normalizeImageUrl(it) }
        } ?: findFirstString(root, "avatarLarger")?.let { PublicLinkExtractor.normalizeImageUrl(it) }
        val nickname = (userObj?.get("nickname") as? JsonPrimitive)?.contentOrNull?.ifBlank { fallbackUsername }
            ?: findFirstString(root, "nickname")?.ifBlank { fallbackUsername }
            ?: fallbackUsername
        val uniqueId = (userObj?.get("uniqueId") as? JsonPrimitive)?.contentOrNull?.ifBlank { fallbackUsername }
            ?: fallbackUsername
        if (avatarRaw == null) return null
        return ProfileBundle(
            platform = LinkPlatform.TIKTOK,
            username = uniqueId,
            displayName = nickname,
            avatarUrl = avatarRaw,
            avatarQualityLabel = "HD",
            isLoggedIn = false,
            storiesRequireLogin = false,
            highlightsRequireLogin = false,
        )
    }

    internal fun parseTikTokEmbedConnectState(
        htmlOrJson: String,
        fallbackUsername: String,
    ): Pair<List<SelectableMediaItem>, Pair<String?, String?>> {
        val raw = Regex(
            """<script\b[^>]*\bid=["']__FRONTITY_CONNECT_STATE__["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(htmlOrJson)?.groupValues?.get(1) ?: htmlOrJson
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList<SelectableMediaItem>() to (null to null)
        val posts = collectObjects(root, "videoList").mapNotNull { video ->
            val id = (video["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val author = (video["authorUniqueId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: fallbackUsername
            val safeCover = listOf("coverUrl", "originCoverUrl", "dynamicCoverUrl").firstNotNullOfOrNull { key ->
                (video[key] as? JsonPrimitive)?.contentOrNull?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }
            } ?: return@mapNotNull null
            val safePlayAddr = (video["playAddr"] as? JsonPrimitive)?.contentOrNull?.let { PublicLinkExtractor.normalizeVideoUrl(it) }
            val w = (video["width"] as? JsonPrimitive)?.intOrNull ?: 0
            val h = (video["height"] as? JsonPrimitive)?.intOrNull ?: 0
            SelectableMediaItem(
                id = id,
                mediaUrl = safePlayAddr ?: safeCover,
                thumbnailUrl = safeCover,
                mediaKind = ExtractedMediaKind.VIDEO,
                qualityLabel = PublicLinkExtractor.qualityLabelFor(w, h) ?: "HD",
                postUrl = "https://www.tiktok.com/@$author/video/$id",
                needsPostExtraction = true,
                referer = "https://www.tiktok.com/",
                userAgent = PublicLinkExtractor.DESKTOP_UA,
            )
        }.distinctBy { it.id }
        val userInfo = findKeyObject(root, "userInfo")
        val avatar = userInfo?.let { info -> findFirstString(info, "avatarLarger") ?: findFirstString(info, "avatarUrl") }
            ?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }
        return posts to (avatar to userInfo?.let { findFirstString(it, "nickname") })
    }

    private fun findKeyObject(element: JsonElement?, key: String): JsonObject? = when (element) {
        is JsonObject -> (element[key] as? JsonObject) ?: element.values.firstNotNullOfOrNull { findKeyObject(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findKeyObject(it, key) }
        else -> null
    }

    private fun findFirstString(element: JsonElement?, key: String): String? = when (element) {
        is JsonObject -> (element[key] as? JsonPrimitive)?.contentOrNull ?: element.values.firstNotNullOfOrNull { findFirstString(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findFirstString(it, key) }
        else -> null
    }

    suspend fun fetchInstagramHighlightItems(highlightId: String, sessionCookies: String): Result<List<SelectableMediaItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedId = Uri.encode(highlightId)
            val req = igApiRequest(
                "https://www.instagram.com/api/v1/feed/reels_media/?reel_ids=$encodedId",
                sessionCookies,
                "https://www.instagram.com/",
            )
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body)
                parseInstagramReelItems(root, sessionCookies)
            }
        }
    }

    private fun fetchText(url: String): String {
        require(PlatformPolicyGuard.check(url) is LinkCheckResult.Allowed)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", PublicLinkExtractor.DESKTOP_UA)
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")
            .build()
        return client.newCall(request).execute().use { if (!it.isSuccessful) error("HTTP ${it.code}"); it.body?.string().orEmpty() }
    }

    private fun metaImage(body: String): String? {
        val normalized = PublicLinkExtractor.unescapeBody(body)
        val patterns = listOf(
            Regex("""<meta[^>]+(?:property|name)=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']og:image["']""", RegexOption.IGNORE_CASE),
        )
        return patterns.firstNotNullOfOrNull { pattern -> pattern.find(normalized)?.groupValues?.get(1)?.let { PublicLinkExtractor.normalizeImageUrl(it, true) } }
    }

    private fun metaValue(body: String, property: String): String? {
        val escaped = Regex.escape(property)
        val patterns = listOf(
            Regex("""<meta\b[^>]+(?:property|name)=["']$escaped["'][^>]+content=["']([^"']*)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta\b[^>]+content=["']([^"']*)["'][^>]+(?:property|name)=["']$escaped["']""", RegexOption.IGNORE_CASE),
        )
        return patterns.firstNotNullOfOrNull { it.find(body)?.groupValues?.get(1) }
            ?.let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }
    }

    private fun collectObjects(root: JsonElement, key: String): List<JsonObject> = when (root) {
        is JsonObject -> (root[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty() + root.values.flatMap { collectObjects(it, key) }
        is JsonArray -> root.flatMap { collectObjects(it, key) }
        else -> emptyList()
    }

    private fun pinObjects(root: JsonElement): List<JsonObject> = when (root) {
        is JsonObject -> if (root["id"] != null && (root["images"] != null || root["videos"] != null)) listOf(root)
            else root.values.flatMap(::pinObjects)
        is JsonArray -> root.flatMap(::pinObjects)
        else -> emptyList()
    }

    private fun tikTokNativeVideo(obj: JsonObject, fallbackUsername: String): SelectableMediaItem? {
        val best = PublicLinkExtractor.parseTikTokBestVideo(obj.toString()) ?: return null
        val url = best.first
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return null
        val author = (findKeyObject(obj, "author")?.get("uniqueId") as? JsonPrimitive)?.contentOrNull ?: fallbackUsername
        val cover = findFirstString(obj, "cover")?.let { PublicLinkExtractor.normalizeImageUrl(it, true) } ?: url
        return SelectableMediaItem(id, url, cover, ExtractedMediaKind.VIDEO, qualityLabel = best.second ?: "HD",
            postUrl = "https://www.tiktok.com/@$author/video/$id", needsPostExtraction = true,
            referer = "https://www.tiktok.com/", userAgent = PublicLinkExtractor.DESKTOP_UA)
    }

    private fun extractPublicProfile(target: ProfileLinkTarget): ProfileBundle {
        val user = java.net.URLEncoder.encode(target.username, "UTF-8")
        if (target.platform == LinkPlatform.FACEBOOK) {
            for (ua in listOf("Twitterbot/1.0", "facebookexternalhit/1.1", PublicLinkExtractor.MOBILE_UA)) {
                val body = runCatching {
                    val request = Request.Builder()
                        .url(target.canonicalUrl)
                        .header("User-Agent", ua)
                        .header("Cache-Control", "no-cache")
                        .header("Pragma", "no-cache")
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.code != 200) "" else response.body?.string().orEmpty()
                    }
                }.getOrDefault("")
                val avatar = metaValue(body, "og:image")?.let { PublicLinkExtractor.normalizeImageUrl(it, true) } ?: continue
                return ProfileBundle(target.platform, target.username, metaValue(body, "og:title")?.takeIf { it.isNotBlank() } ?: target.username, avatar)
            }
            throw ProfileNotFoundException()
        }
        if (target.platform == LinkPlatform.REDDIT) {
            val root = json.parseToJsonElement(fetchText("https://www.reddit.com/user/$user/about.json"))
            val avatar = (findFirstString(root, "snoovatar_img")?.takeIf { it.isNotBlank() } ?: findFirstString(root, "icon_img"))?.substringBefore('?')?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }
            val listing = runCatching { json.parseToJsonElement(fetchText("https://www.reddit.com/user/$user/submitted.json?limit=20")) }.getOrNull()
            val posts = listing?.let { collectObjects(it, "children") }?.mapNotNull { child ->
                val data = child["data"] as? JsonObject ?: return@mapNotNull null
                val permalink = findFirstString(data, "permalink") ?: return@mapNotNull null
                val image = findFirstString(data, "url_overridden_by_dest")?.let { PublicLinkExtractor.normalizeImageUrl(it) }
                val video = PublicLinkExtractor.parseRedditJson(data.toString()).first
                val media = video ?: image ?: return@mapNotNull null
                SelectableMediaItem(permalink, media, findFirstString(data, "thumbnail") ?: media, if (video != null) ExtractedMediaKind.VIDEO else ExtractedMediaKind.IMAGE, postUrl = "https://www.reddit.com$permalink", needsPostExtraction = true)
            }.orEmpty()
            return ProfileBundle(target.platform, target.username, findFirstString(root, "title") ?: target.username, avatar, posts = posts)
        }
        val api = if (target.platform == LinkPlatform.X_TWITTER) runCatching { fetchText("https://api.vxtwitter.com/$user") }.getOrNull() else null
        val body = runCatching { fetchText(target.canonicalUrl) }.getOrDefault("")
        val root = api?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }
        var avatar = root?.let { findFirstString(it, "profile_image_url") ?: findFirstString(it, "profile_image_url_https") } ?: metaImage(body)
        if (target.platform == LinkPlatform.X_TWITTER) avatar = avatar?.replace(Regex("_(normal|bigger|400x400)(?=\\.)"), "")
        if (target.platform == LinkPlatform.PINTEREST) avatar = avatar?.replace(Regex("/\\d+x(?:\\d+)?/"), "/originals/")
        val posts = if (target.platform == LinkPlatform.PINTEREST) {
            PublicLinkExtractor.jsonCandidates(body).mapNotNull { runCatching { json.parseToJsonElement(it) }.getOrNull() }.flatMap(::pinObjects).mapIndexedNotNull { idx, pin ->
                val video = PublicLinkExtractor.parsePinterestHtmlOrJson(pin.toString())
                val image = PublicLinkExtractor.parsePinterestImageHtmlOrJson(pin.toString())
                val url = video ?: image ?: return@mapIndexedNotNull null
                SelectableMediaItem("pin_$idx", url, image ?: url, if (video != null) ExtractedMediaKind.VIDEO else ExtractedMediaKind.IMAGE, qualityLabel = if (video != null) "HD" else "Original")
            }
        } else if (api != null) {
            val tweets = root?.let { collectObjects(it, "tweets") + collectObjects(it, "media_tweets") }.orEmpty()
            if (tweets.isNotEmpty()) tweets.flatMap { PublicLinkExtractor.parseSupplementalItems(it.toString(), target.platform) }.distinctBy { it.mediaUrl }
            else PublicLinkExtractor.parseSupplementalItems(api, target.platform)
        } else emptyList()
        return ProfileBundle(target.platform, target.username, root?.let { findFirstString(it, "name") } ?: target.username, avatar?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }, posts = posts)
    }

    internal fun unauthenticatedHighlight(target: ProfileLinkTarget): ProfileBundle? = target.directHighlightId?.let {
        ProfileBundle(platform = LinkPlatform.INSTAGRAM, username = "highlights", displayName = "Highlight", avatarUrl = null,
            isLoggedIn = false, storiesRequireLogin = true, highlightsRequireLogin = true, directHighlightId = it, initialSection = ProfileSection.HIGHLIGHTS)
    }

    suspend fun extractProfile(target: ProfileLinkTarget, sessionCookies: String? = null): Result<ProfileBundle> = withContext(Dispatchers.IO) {
        runCatching {
            when (target.platform) {
                LinkPlatform.INSTAGRAM -> {
                    var hasSession = hasValidInstagramSessionCookie(sessionCookies)
                    if (!hasSession) unauthenticatedHighlight(target)?.let { return@runCatching it }
                    if (hasSession && target.directHighlightId != null) {
                        val hItems = fetchInstagramHighlightItems(target.directHighlightId, sessionCookies!!).getOrDefault(emptyList())
                        return@runCatching ProfileBundle(
                            platform = LinkPlatform.INSTAGRAM,
                            username = target.username,
                            displayName = "Highlight",
                            avatarUrl = hItems.firstOrNull()?.thumbnailUrl,
                            stories = hItems,
                            highlights = listOf(HighlightTrayItem(target.directHighlightId, "Highlight", hItems.firstOrNull()?.thumbnailUrl.orEmpty())),
                            isLoggedIn = true,
                            directHighlightId = target.directHighlightId,
                            initialSection = ProfileSection.HIGHLIGHTS,
                            sessionCookies = sessionCookies,
                        )
                    }

                    val jar = InMemoryCookieJar()
                    if (hasSession) seedInstagramSessionCookies(jar, sessionCookies)
                    val localClient = client.newBuilder().cookieJar(jar).build()
                    val profileUrl = "https://www.instagram.com/${Uri.encode(target.username)}/"
                    val apiUrl = "https://www.instagram.com/api/v1/users/web_profile_info/?username=${Uri.encode(target.username)}"
                    var apiLoginRequired = false
                    fun documentRequest(url: String, ua: String = PublicLinkExtractor.DESKTOP_UA) = Request.Builder()
                        .url(url)
                        .header("User-Agent", ua)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Cache-Control", "no-cache")
                        .header("Pragma", "no-cache")
                        .header("Sec-Fetch-Dest", "document")
                        .header("Sec-Fetch-Mode", "navigate")
                        .header("Sec-Fetch-Site", "none")
                        .build()
                    fun load(request: Request): String = localClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        response.body?.string().orEmpty()
                    }
                    fun apiProfile(): Pair<String?, ProfileBundle?> {
                        return localClient.newCall(igApiRequest(apiUrl, sessionCookies ?: jar.cookieHeaderFor(apiUrl, profileUrl), profileUrl)).execute().use { response ->
                            val body = response.body?.string().orEmpty()
                            if (response.code == 401 || isInstagramLoginRequiredPayload(body, response.request.url.toString())) {
                                apiLoginRequired = true
                            }
                            if (!response.isSuccessful) error("HTTP ${response.code}")
                            parseInstagramAuthProfileJson(body, target.username, sessionCookies)
                        }
                    }
                    // Tier 1: direct profile API, then a fresh browser-cookie session if needed.
                    var infoPair = runCatching { apiProfile() }.getOrNull()
                    var documentBody: String? = null
                    if (infoPair?.second?.let { it.avatarUrl != null || it.posts.isNotEmpty() } != true) {
                        documentBody = runCatching { load(documentRequest(profileUrl)) }.getOrNull()
                        infoPair = runCatching { apiProfile() }.getOrNull() ?: infoPair
                    }
                    var userId = infoPair?.first
                    var bundle = infoPair?.second ?: ProfileBundle(target.platform, target.username, target.username, null)
                    fun avatarRank(url: String?) = avatarResolutionRank(url)
                    fun needsHdAvatar() = avatarResolutionRank(bundle.avatarUrl) < 1080
                    fun merge(candidate: ProfileBundle?, secondaryAvatarSource: Boolean = false) {
                        if (candidate == null) return
                        val allowAvatar = !secondaryAvatarSource || canAcceptSecondaryAvatarUpgrade(bundle.avatarUrl, candidate.avatarUrl)
                        val upgradeAvatar = allowAvatar && avatarRank(candidate.avatarUrl) > avatarRank(bundle.avatarUrl)
                        bundle = bundle.copy(
                            displayName = candidate.displayName.takeIf { it.isNotBlank() && it != target.username } ?: bundle.displayName,
                            avatarUrl = if (upgradeAvatar) candidate.avatarUrl else bundle.avatarUrl,
                            avatarQualityLabel = if (upgradeAvatar) candidate.avatarQualityLabel else bundle.avatarQualityLabel,
                            posts = (bundle.posts + candidate.posts).distinctBy { it.id },
                            isPrivate = bundle.isPrivate || candidate.isPrivate,
                        )
                    }
                    // Tier 2: browser document metadata and the mobile user-info HD variants.
                    if (needsHdAvatar()) {
                        val body = documentBody ?: runCatching { load(documentRequest(profileUrl)) }.getOrDefault("")
                        val normalized = PublicLinkExtractor.unescapeBody(body)
                        userId = userId ?: Regex(""""(?:profile_id|user_id)"\s*:\s*"(\d+)"""").find(normalized)?.groupValues?.get(1)
                        userId = userId ?: Regex("""profilePage_(\d+)""").find(normalized)?.groupValues?.get(1)
                        val lsd = Regex(""""LSD"\s*,\s*\[\]\s*,\s*\{\s*"token"\s*:\s*"([^"]+)"""").find(normalized)?.groupValues?.get(1)
                            ?: Regex("""name=["']lsd["']\s+value=["']([^"']+)["']""").find(body)?.groupValues?.get(1)
                        val htmlCsrf = Regex(""""csrf_token"\s*:\s*"([^"]+)"""").find(normalized)?.groupValues?.get(1)
                        val activeCookies = sessionCookies ?: jar.cookieHeaderFor(apiUrl, profileUrl)
                        if (userId != null && (!lsd.isNullOrBlank() || !activeCookies.isNullOrBlank())) {
                            for (docId in listOf("29320148811012143", "29367295022924226")) {
                                runCatching {
                                    val form = okhttp3.FormBody.Builder().add("doc_id", docId)
                                        .add("fb_api_req_friendly_name", "PolarisProfilePageContentQuery")
                                        .add("variables", """{"id":"$userId","render_surface":"PROFILE"}""")
                                        .apply { if (!lsd.isNullOrBlank()) add("lsd", lsd) }.build()
                                    val request = igApiRequest("https://www.instagram.com/graphql/query", activeCookies, profileUrl).newBuilder()
                                        .apply {
                                            if (!lsd.isNullOrBlank()) header("X-FB-LSD", lsd)
                                            if (extractCsrfToken(activeCookies).isBlank() && !htmlCsrf.isNullOrBlank()) {
                                                header("X-CSRFToken", htmlCsrf)
                                            }
                                        }.post(form).build()
                                    val graphqlBody = load(request)
                                    val root = json.parseToJsonElement(graphqlBody)
                                    val hd = findKeyObject(root, "hd_profile_pic_url_info")?.let { (it["url"] as? JsonPrimitive)?.contentOrNull }
                                        ?: PublicLinkExtractor.extractJsonArraysAfterKey(PublicLinkExtractor.unescapeBody(graphqlBody), "hd_profile_pic_versions").firstOrNull()?.let { pickHighestCandidateUrl(it).first }
                                    merge(ProfileBundle(target.platform, target.username, target.username, hd?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }))
                                }
                                if (!needsHdAvatar()) break
                            }
                        }
                        val privateFlag = Regex(""""is_private"\s*:\s*(true|false)""").find(normalized)?.groupValues?.get(1) == "true"
                        val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                            .find(body)?.groupValues?.get(1)?.let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }
                        merge(parseInstagramPublicEmbedProfile(body, target.username))
                        merge(ProfileBundle(target.platform, target.username, title ?: target.username, metaImage(body), isPrivate = privateFlag))
                        if (userId != null && needsHdAvatar()) {
                            runCatching {
                                val mobileRequest = igMobileUserInfoRequest(userId!!, sessionCookies)
                                val root = json.parseToJsonElement(load(mobileRequest))
                                val user = findKeyObject(root, "user") ?: return@runCatching
                                val hd = ((user["hd_profile_pic_url_info"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
                                    ?: pickHighestCandidateUrl(user["hd_profile_pic_versions"] as? JsonArray).first
                                    ?: (user["profile_pic_url_hd"] as? JsonPrimitive)?.contentOrNull
                                val avatar = hd?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }
                                merge(ProfileBundle(target.platform, target.username, (user["full_name"] as? JsonPrimitive)?.contentOrNull ?: target.username,
                                    avatar, avatarQualityLabel = if (avatar != null) "HD" else null,
                                    isPrivate = (user["is_private"] as? JsonPrimitive)?.booleanOrNull == true))
                            }
                        }
                    }
                    // Tier 3: only accept the Threads avatar when canonical metadata matches this username and asset matches live IG avatar.
                    if (needsHdAvatar()) {
                        runCatching {
                            val threadsClient = client.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
                            for (ua in listOf(PublicLinkExtractor.DESKTOP_UA, "Twitterbot/1.0")) {
                                val avatar = runCatching {
                                    threadsClient.newCall(documentRequest("https://www.threads.com/@${Uri.encode(target.username)}", ua)).execute().use { response ->
                                        parseThreadsHdAvatarIfMatching(response.body?.string().orEmpty(), target.username)
                                    }
                                }.getOrNull()
                                merge(ProfileBundle(target.platform, target.username, target.username, avatar), secondaryAvatarSource = true)
                                if (!needsHdAvatar()) break
                            }
                        }
                    }
                    // Tier 4: public embed and crawler metadata can still recover a usable avatar or public posts without overwriting newer live avatars.
                    if (needsHdAvatar() || (bundle.posts.isEmpty() && !bundle.isPrivate)) {
                        for ((fallbackUrl, ua) in listOf("${profileUrl}embed/" to PublicLinkExtractor.DESKTOP_UA, profileUrl to "Twitterbot/1.0")) {
                            runCatching {
                                val body = load(documentRequest(fallbackUrl, ua))
                                merge(parseInstagramPublicEmbedProfile(body, target.username), secondaryAvatarSource = true)
                                merge(ProfileBundle(target.platform, target.username, metaValue(body, "og:title") ?: target.username, metaImage(body)), secondaryAvatarSource = true)
                            }
                        }
                    }
                    if (bundle.avatarUrl == null && bundle.posts.isEmpty()) throw ProfileNotFoundException()
                    val cookies = sessionCookies ?: jar.cookieHeaderFor(apiUrl, profileUrl)
                    var storiesLoginRequired = false
                    val stories = if (!hasSession || userId == null) emptyList() else runCatching {
                        localClient.newCall(igApiRequest("https://www.instagram.com/api/v1/feed/reels_media/?reel_ids=$userId", cookies, profileUrl)).execute().use { response ->
                            val body = response.body?.string().orEmpty()
                            if (response.code == 401 || isInstagramLoginRequiredPayload(body, response.request.url.toString())) {
                                storiesLoginRequired = true
                                emptyList()
                            } else if (!response.isSuccessful) {
                                emptyList()
                            } else {
                                parseInstagramReelItems(json.parseToJsonElement(body), sessionCookies)
                            }
                        }
                    }.getOrDefault(emptyList())
                    var highlightsLoginRequired = false
                    val highlights = if (!hasSession || userId == null) emptyList() else runCatching {
                        localClient.newCall(igApiRequest("https://www.instagram.com/api/v1/highlights/$userId/highlights_tray/", cookies, profileUrl)).execute().use { response ->
                            val body = response.body?.string().orEmpty()
                            if (response.code == 401 || isInstagramLoginRequiredPayload(body, response.request.url.toString())) {
                                highlightsLoginRequired = true
                                emptyList()
                            } else if (!response.isSuccessful) {
                                emptyList()
                            } else {
                                parseInstagramHighlightsTray(json.parseToJsonElement(body))
                            }
                        }
                    }.getOrDefault(emptyList())
                    val confirmedSessionExpired = hasSession &&
                        stories.isEmpty() &&
                        highlights.isEmpty() &&
                        ((storiesLoginRequired && highlightsLoginRequired) || (apiLoginRequired && (storiesLoginRequired || highlightsLoginRequired)))
                    val effectiveSessionValid = if (confirmedSessionExpired) {
                        clearLocalInstagramCookies()
                        hasSession = false
                        false
                    } else {
                        hasSession
                    }
                    bundle.copy(
                        avatarQualityLabel = if (bundle.avatarUrl == null) null else when {
                            avatarResolutionRank(bundle.avatarUrl) >= 1080 -> "1080p Full HD"
                            avatarResolutionRank(bundle.avatarUrl) >= 640 -> "HD"
                            else -> "SD"
                        },
                        stories = stories,
                        highlights = highlights,
                        isLoggedIn = effectiveSessionValid,
                        storiesRequireLogin = !effectiveSessionValid,
                        highlightsRequireLogin = !effectiveSessionValid,
                        directHighlightId = target.directHighlightId,
                        initialSection = target.initialSection,
                        sessionCookies = if (effectiveSessionValid) sessionCookies else null,
                    )
                }
                LinkPlatform.TIKTOK -> {
                    val req = Request.Builder()
                        .url(target.canonicalUrl)
                        .header("User-Agent", PublicLinkExtractor.MOBILE_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Cache-Control", "no-cache")
                        .header("Pragma", "no-cache")
                        .build()
                    val body = runCatching { client.newCall(req).execute().use { it.body?.string().orEmpty() } }.getOrDefault("")
                    val base = parseTikTokProfileHtml(body, target.username) ?: ProfileBundle(target.platform, target.username, target.username, null)
                    val native = PublicLinkExtractor.jsonCandidates(body).mapNotNull { runCatching { json.parseToJsonElement(it) }.getOrNull() }
                        .flatMap { collectObjects(it, "itemList") }.mapNotNull { tikTokNativeVideo(it, target.username) }
                    val (embedPosts, embedUser) = runCatching {
                        val embedRequest = Request.Builder()
                            .url("https://www.tiktok.com/embed/@${Uri.encode(target.username)}")
                            .header("User-Agent", PublicLinkExtractor.DESKTOP_UA)
                            .header("Referer", "https://www.tiktok.com/")
                            .build()
                        client.newCall(embedRequest).execute().use { response ->
                            if (!response.isSuccessful) error("HTTP ${response.code}")
                            parseTikTokEmbedConnectState(response.body?.string().orEmpty(), target.username)
                        }
                    }.getOrDefault(emptyList<SelectableMediaItem>() to (null to null))
                    val posts = (native + embedPosts).distinctBy { it.id }
                    base.copy(posts = posts, avatarUrl = base.avatarUrl ?: embedUser.first,
                        displayName = if (base.displayName == target.username) embedUser.second?.takeIf { it.isNotBlank() } ?: base.displayName else base.displayName)
                }
                LinkPlatform.X_TWITTER, LinkPlatform.REDDIT, LinkPlatform.PINTEREST, LinkPlatform.FACEBOOK -> extractPublicProfile(target)
                else -> error("Unsupported profile URL")
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InstagramLoginDialog(
    onLoggedIn: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val latestOnLoggedIn by rememberUpdatedState(onLoggedIn)
    var webViewEpoch by remember { mutableIntStateOf(0) }
    var webViewError by remember { mutableStateOf<String?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    val activeWebView = remember { arrayOfNulls<WebView>(1) }
    val resetRootRedirectGuard = remember { arrayOfNulls<() -> Unit>(1) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(Unit) {
        onDispose { mainHandler.removeCallbacksAndMessages(null) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (canGoBack) {
                            IconButton(
                                onClick = {
                                    val wv = activeWebView[0]
                                    if (wv?.canGoBack() == true) wv.goBack()
                                },
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.close))
                            }
                        }
                        Text(stringResource(R.string.instagram_sign_in), style = MaterialTheme.typography.titleLarge)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                webViewError = null
                                resetRootRedirectGuard[0]?.invoke()
                                activeWebView[0]?.loadUrl(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.instagram_open_login_form)) }
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.close)) }
                    }
                }
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(progress = { loadProgress / 100f }, modifier = Modifier.fillMaxWidth())
                }
                webViewError?.let { error ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                text = error,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            TextButton(
                                onClick = {
                                    webViewError = null
                                    webViewEpoch++
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.retry)) }
                        }
                    }
                }
                key(webViewEpoch) {
                    val expectedEpoch = webViewEpoch
                    val epochScope = rememberCoroutineScope()
                    val loginCompleted = remember(webViewEpoch) { AtomicBoolean(false) }
                    val verifyingSession = remember(webViewEpoch) { AtomicBoolean(false) }
                    val webViewDestroyed = remember(webViewEpoch) { AtomicBoolean(false) }
                    val webViewHolder = remember(webViewEpoch) { arrayOfNulls<WebView>(1) }
                    val lastRejectedCookies = remember(webViewEpoch) { arrayOfNulls<String>(1) }
                    val nextRetryAtMs = remember(webViewEpoch) { longArrayOf(0L) }
                    fun tryCompleteLogin(currentUrl: String? = activeWebView[0]?.url): Boolean {
                        if (loginCompleted.get() || webViewDestroyed.get() || expectedEpoch != webViewEpoch) return loginCompleted.get()
                        if (ProfileMediaExtractor.isPendingInstagramAuthRoute(currentUrl)) return false
                        runCatching { CookieManager.getInstance().flush() }
                        val rawCookies = ProfileMediaExtractor.readRawWebViewInstagramCookies() ?: InstagramSessionStore.read() ?: return false
                        if (rawCookies == lastRejectedCookies[0]) return false
                        if (android.os.SystemClock.elapsedRealtime() < nextRetryAtMs[0]) return false
                        if (verifyingSession.compareAndSet(false, true)) {
                            epochScope.launch {
                                try {
                                    when (ProfileMediaExtractor.verifyInstagramSessionDetailed(rawCookies)) {
                                        ProfileMediaExtractor.SessionVerificationResult.VERIFIED -> {
                                            if (webViewDestroyed.get() || expectedEpoch != webViewEpoch) return@launch
                                            if (loginCompleted.compareAndSet(false, true)) {
                                                if (!InstagramSessionStore.save(rawCookies)) {
                                                    runCatching { android.util.Log.w("InstagramLogin", "Failed to persist Instagram session to encrypted store") }
                                                }
                                                mainHandler.post {
                                                    if (expectedEpoch == webViewEpoch) {
                                                        latestOnLoggedIn(rawCookies)
                                                    }
                                                }
                                            }
                                        }
                                        ProfileMediaExtractor.SessionVerificationResult.REJECTED_AUTH -> {
                                            lastRejectedCookies[0] = rawCookies
                                        }
                                        ProfileMediaExtractor.SessionVerificationResult.TRANSIENT_FAILURE -> {
                                            nextRetryAtMs[0] = android.os.SystemClock.elapsedRealtime() + 2_500L
                                        }
                                    }
                                } finally {
                                    verifyingSession.set(false)
                                }
                            }
                        }
                        return loginCompleted.get()
                    }
                    LaunchedEffect(webViewEpoch) {
                        while (!loginCompleted.get() && !webViewDestroyed.get()) {
                            delay(600L)
                            val currentUrl = activeWebView[0]?.url
                            if (tryCompleteLogin(currentUrl)) break
                        }
                    }
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        factory = { ctx ->
                            val container = FrameLayout(ctx)
                            var created: WebView? = null
                            var sawLoginForm = false
                            var didPreLoginSplashRedirect = false
                            resetRootRedirectGuard[0] = {
                                sawLoginForm = false
                                didPreLoginSplashRedirect = true
                            }
                            runCatching {
                                val wv = WebView(ctx).also { created = it }
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(wv, true)
                                wv.apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    settings.userAgentString = ProfileMediaExtractor.cleanWebViewAuthUserAgent(runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrNull())
                                    settings.setSupportMultipleWindows(false)
                                    settings.javaScriptCanOpenWindowsAutomatically = false
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            loadProgress = newProgress
                                            if (newProgress == 100) tryCompleteLogin(view?.url)
                                        }
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                            webViewDestroyed.set(true)
                                            webViewHolder[0] = null
                                            if (activeWebView[0] === view) activeWebView[0] = null
                                            detachAndDestroyDeadWebView(view)
                                            mainHandler.post { webViewError = context.getString(R.string.webview_unavailable) }
                                            return true
                                        }

                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            val next = request?.url?.toString().orEmpty()
                                            val isMainFrame = request?.isForMainFrame != false
                                            return when (val action = ProfileMediaExtractor.classifyInstagramAuthUrl(next, isMainFrame)) {
                                                ProfileMediaExtractor.InstagramAuthUrlAction.Allow -> false
                                                is ProfileMediaExtractor.InstagramAuthUrlAction.RedirectMainFrame -> {
                                                    if (!tryCompleteLogin(view?.url)) {
                                                        mainHandler.post { view?.loadUrl(action.targetHttpsUrl) }
                                                    }
                                                    true
                                                }
                                                ProfileMediaExtractor.InstagramAuthUrlAction.Block -> true
                                            }
                                        }

                                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                            val next = request?.url?.toString().orEmpty()
                                            val isMainFrame = request?.isForMainFrame == true
                                            val allowed = if (isMainFrame) {
                                                ProfileMediaExtractor.classifyInstagramAuthUrl(next, true) == ProfileMediaExtractor.InstagramAuthUrlAction.Allow
                                            } else {
                                                ProfileMediaExtractor.isSafeInstagramLoginSubresourceUrl(next)
                                            }
                                            if (!allowed) {
                                                return WebResourceResponse(
                                                    "text/plain",
                                                    "utf-8",
                                                    403,
                                                    "Blocked",
                                                    mapOf("Cache-Control" to "no-store"),
                                                    ByteArrayInputStream(ByteArray(0)),
                                                )
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }

                                        override fun onPageCommitVisible(view: WebView?, url: String?) {
                                            super.onPageCommitVisible(view, url)
                                            canGoBack = view?.canGoBack() == true
                                            tryCompleteLogin(url)
                                        }

                                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                            super.doUpdateVisitedHistory(view, url, isReload)
                                            canGoBack = view?.canGoBack() == true
                                            lastRejectedCookies[0] = null
                                            if (!sawLoginForm && view != null && !loginCompleted.get() && !webViewDestroyed.get()) {
                                                mainHandler.postDelayed({
                                                    if (!sawLoginForm && !loginCompleted.get() && !webViewDestroyed.get()) {
                                                        runCatching {
                                                            view.evaluateJavascript(
                                                                "!!document.querySelector('input[name=\"username\"],input[name=\"password\"],input[name=\"email\"],input[name=\"verificationCode\"],input[type=\"password\"]')",
                                                            ) { res ->
                                                                if (res == "true") sawLoginForm = true
                                                            }
                                                        }
                                                    }
                                                }, 250L)
                                            }
                                            tryCompleteLogin(url)
                                        }

                                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                                            canGoBack = view?.canGoBack() == true
                                            lastRejectedCookies[0] = null
                                            if (tryCompleteLogin(finishedUrl)) return
                                            val activeView = view ?: return
                                            val domProbeScript =
                                                "(function(){var hasAuth=!!document.querySelector('input[name=\"username\"],input[name=\"password\"],input[name=\"email\"],input[name=\"verificationCode\"],input[type=\"password\"]');var hasChallenge=!!document.querySelector('iframe[src*=\"recaptcha\"],iframe[src*=\"challenge\"],iframe[src*=\"arkose\"],[id*=\"captcha\"]');var hasSplash=!!document.querySelector('a[href*=\"/accounts/login\"],a[href^=\"intent:\"],a[href^=\"instagram:\"]');return JSON.stringify({hasAuth:hasAuth,hasChallenge:hasChallenge,hasSplash:hasSplash,href:location.href});})()"
                                            fun runDomCheck(allowRedirect: Boolean) {
                                                if (loginCompleted.get() || webViewDestroyed.get() || ProfileMediaExtractor.hasInstagramSession()) return
                                                runCatching {
                                                    activeView.evaluateJavascript(domProbeScript) { raw ->
                                                        if (loginCompleted.get() || webViewDestroyed.get() || ProfileMediaExtractor.hasInstagramSession()) return@evaluateJavascript
                                                        val inner = runCatching { (Json.parseToJsonElement(raw) as? JsonPrimitive)?.contentOrNull }.getOrNull() ?: return@evaluateJavascript
                                                        val obj = runCatching { Json.parseToJsonElement(inner) as? JsonObject }.getOrNull() ?: return@evaluateJavascript
                                                        val hasAuth = (obj["hasAuth"] as? JsonPrimitive)?.booleanOrNull == true
                                                        val hasChallenge = (obj["hasChallenge"] as? JsonPrimitive)?.booleanOrNull == true
                                                        val hasSplash = (obj["hasSplash"] as? JsonPrimitive)?.booleanOrNull == true
                                                        val href = (obj["href"] as? JsonPrimitive)?.contentOrNull
                                                        if (hasAuth) sawLoginForm = true
                                                        if (allowRedirect && ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(sawLoginForm, didPreLoginSplashRedirect, hasAuth, hasChallenge, hasSplash, href)) {
                                                            didPreLoginSplashRedirect = true
                                                            activeView.loadUrl(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL)
                                                        }
                                                    }
                                                }
                                            }
                                            mainHandler.postDelayed({ runDomCheck(allowRedirect = false) }, 250L)
                                            if (!sawLoginForm && !didPreLoginSplashRedirect && ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding(finishedUrl)) {
                                                mainHandler.postDelayed({ runDomCheck(allowRedirect = true) }, 1_200L)
                                            }
                                        }
                                    }
                                }
                                container.addView(
                                    wv,
                                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                                )
                                webViewHolder[0] = wv
                                activeWebView[0] = wv
                                if (InstagramSessionStore.read() == null && ProfileMediaExtractor.readRawWebViewInstagramCookies() == null) {
                                    runCatching { WebStorage.getInstance().deleteAllData() }
                                    val started = runCatching {
                                        cm.removeAllCookies {
                                            runCatching { cm.flush() }
                                            mainHandler.post {
                                                if (!webViewDestroyed.get()) wv.loadUrl(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL)
                                            }
                                        }
                                        true
                                    }.getOrDefault(false)
                                    if (!started) {
                                        wv.loadUrl(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL)
                                    }
                                } else {
                                    wv.loadUrl(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL)
                                }
                            }.onFailure {
                                webViewDestroyed.set(true)
                                webViewHolder[0] = null
                                activeWebView[0] = null
                                detachAndDestroyDeadWebView(created)
                                webViewError = context.getString(R.string.webview_unavailable)
                            }
                            container
                        },
                        onRelease = { container ->
                            val webView = webViewHolder[0]
                            webViewHolder[0] = null
                            if (activeWebView[0] === webView) activeWebView[0] = null
                            if (webView != null && webViewDestroyed.compareAndSet(false, true)) {
                                detachAndDestroyDeadWebView(webView)
                            }
                            runCatching { container.removeAllViews() }
                        },
                    )
                }
            }
        }
    }
}
