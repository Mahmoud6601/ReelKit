package com.reelkit.app.links

import android.annotation.SuppressLint
import android.net.Uri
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
import androidx.compose.foundation.layout.Row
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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
)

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
            LinkPlatform.X_TWITTER, LinkPlatform.PINTEREST, LinkPlatform.FACEBOOK -> {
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

    fun hasInstagramSession(): Boolean = !readLocalInstagramCookies().isNullOrBlank()

    internal fun isAllowedInstagramAuthHost(host: String?): Boolean {
        val h = host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return false
        return igAuthAllowedHosts.any { h == it || h.endsWith(".$it") }
    }

    fun readLocalInstagramCookies(): String? = runCatching {
        val raw = CookieManager.getInstance().getCookie("https://www.instagram.com/")
        raw?.takeIf { "sessionid=" in it }
    }.getOrNull()

    fun clearLocalInstagramCookies() {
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

    private fun igApiRequest(url: String, cookies: String, referer: String): Request {
        val csrf = extractCsrfToken(cookies)
        return Request.Builder()
            .url(url)
            .header("User-Agent", PublicLinkExtractor.DESKTOP_UA)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("x-ig-app-id", "936619743392459")
            .header("X-CSRFToken", csrf)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .header("Cookie", cookies)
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
        val avatarRaw = (user["profile_pic_url_hd"] as? JsonPrimitive)?.contentOrNull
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
        )
    }

    internal fun parseInstagramPublicEmbedProfile(body: String, fallbackUsername: String): ProfileBundle? {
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
        val avatarRaw = Regex(""""profile_pic_url_hd"\s*:\s*"(https?://[^"]+)"""").find(normalized)?.groupValues?.get(1)
            ?: Regex(""""hd_profile_pic_url_info"\s*:\s*\{[^}]*"url"\s*:\s*"(https?://[^"]+)"""").find(normalized)?.groupValues?.get(1)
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
        val request = Request.Builder().url(url).header("User-Agent", PublicLinkExtractor.DESKTOP_UA).build()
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

    private fun videoItem(obj: JsonObject, platform: LinkPlatform): SelectableMediaItem? {
        val best = PublicLinkExtractor.parseTikTokBestVideo(obj.toString())
        val url = (findFirstString(obj, "hdplay") ?: findFirstString(obj, "play"))?.let { PublicLinkExtractor.normalizeVideoUrl(it) } ?: best?.first ?: return null
        val id = findFirstString(obj, "video_id") ?: findFirstString(obj, "id") ?: url.hashCode().toString()
        val cover = findFirstString(obj, "cover") ?: url
        return SelectableMediaItem(id, url, cover, ExtractedMediaKind.VIDEO, qualityLabel = best?.second ?: "HD", referer = "https://www.tiktok.com/")
    }

    private fun extractPublicProfile(target: ProfileLinkTarget): ProfileBundle {
        val user = java.net.URLEncoder.encode(target.username, "UTF-8")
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
        if (avatar == null && target.platform == LinkPlatform.FACEBOOK) {
            val normalized = PublicLinkExtractor.unescapeBody(body)
            avatar = Regex(""""profilePicLarge"\s*:\s*(?:\{[^}]*"(?:uri|url)"\s*:\s*)?"([^"]+)"""").find(normalized)?.groupValues?.get(1)
        }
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
                    val hasSession = !sessionCookies.isNullOrBlank() && "sessionid=" in sessionCookies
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

                    val cookies = sessionCookies.orEmpty()
                    val infoReq = igApiRequest(
                        "https://www.instagram.com/api/v1/users/web_profile_info/?username=${Uri.encode(target.username)}",
                        cookies,
                        target.canonicalUrl,
                    )
                    val infoPair = runCatching {
                        client.newCall(infoReq).execute().use { resp ->
                            if (!resp.isSuccessful) error("HTTP ${resp.code}")
                            parseInstagramAuthProfileJson(resp.body?.string().orEmpty(), target.username, sessionCookies)
                        }
                    }.getOrNull()

                    val userId = infoPair?.first
                    val baseBundle = infoPair?.second
                    if (baseBundle != null && userId != null) {
                        val stories = if (!hasSession) emptyList() else runCatching {
                            val stReq = igApiRequest(
                                "https://www.instagram.com/api/v1/feed/reels_media/?reel_ids=$userId",
                                cookies,
                                target.canonicalUrl,
                            )
                            client.newCall(stReq).execute().use { r ->
                                if (!r.isSuccessful) emptyList()
                                else parseInstagramReelItems(json.parseToJsonElement(r.body?.string().orEmpty()), sessionCookies)
                            }
                        }.getOrDefault(emptyList())

                        val highlights = if (!hasSession) emptyList() else runCatching {
                            val hlReq = igApiRequest(
                                "https://www.instagram.com/api/v1/highlights/$userId/highlights_tray/",
                                cookies,
                                target.canonicalUrl,
                            )
                            client.newCall(hlReq).execute().use { r ->
                                if (!r.isSuccessful) emptyList()
                                else parseInstagramHighlightsTray(json.parseToJsonElement(r.body?.string().orEmpty()))
                            }
                        }.getOrDefault(emptyList())

                        return@runCatching baseBundle.copy(
                            stories = stories,
                            highlights = highlights,
                            storiesRequireLogin = !hasSession,
                            highlightsRequireLogin = !hasSession,
                            initialSection = target.initialSection,
                            sessionCookies = sessionCookies,
                        )
                    }

                    val main = runCatching {
                        val body = fetchText(target.canonicalUrl)
                        val parsed = parseInstagramPublicEmbedProfile(body, target.username)
                        val avatar = parsed?.avatarUrl ?: metaImage(body)
                        parsed?.copy(avatarUrl = avatar, storiesRequireLogin = !hasSession, highlightsRequireLogin = !hasSession, initialSection = target.initialSection)
                    }.getOrNull()
                    if (main?.avatarUrl != null) return@runCatching main
                    // Public embed profile fallback (no login needed for avatar + public posts)
                    val embedReq = Request.Builder()
                        .url("https://www.instagram.com/${Uri.encode(target.username)}/embed/")
                        .header("User-Agent", PublicLinkExtractor.DESKTOP_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Sec-Fetch-Dest", "document")
                        .header("Sec-Fetch-Mode", "navigate")
                        .header("Sec-Fetch-Site", "none")
                        .build()
                    val publicBundle = client.newCall(embedReq).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        parseInstagramPublicEmbedProfile(resp.body?.string().orEmpty(), target.username)
                            ?: error("Could not load public profile")
                    }
                    publicBundle.copy(
                        isLoggedIn = hasSession,
                        directHighlightId = target.directHighlightId,
                        initialSection = target.initialSection,
                        sessionCookies = sessionCookies,
                    )
                }
                LinkPlatform.TIKTOK -> {
                    val req = Request.Builder()
                        .url(target.canonicalUrl)
                        .header("User-Agent", PublicLinkExtractor.MOBILE_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .build()
                    val body = runCatching { client.newCall(req).execute().use { it.body?.string().orEmpty() } }.getOrDefault("")
                    val base = parseTikTokProfileHtml(body, target.username) ?: ProfileBundle(target.platform, target.username, target.username, null)
                    val native = PublicLinkExtractor.jsonCandidates(body).mapNotNull { runCatching { json.parseToJsonElement(it) }.getOrNull() }
                        .flatMap { collectObjects(it, "itemList") }.mapNotNull { videoItem(it, target.platform) }
                    var fallbackRoot: JsonElement? = null
                    val posts = native.ifEmpty {
                        runCatching {
                            val root = json.parseToJsonElement(fetchText("https://www.tikwm.com/api/user/posts?unique_id=${Uri.encode(target.username)}&count=18&hd=1"))
                            fallbackRoot = root
                            collectObjects(root, "videos").mapNotNull { videoItem(it, target.platform) }
                        }.getOrDefault(emptyList())
                    }
                    val fallbackAvatar = fallbackRoot?.let { findFirstString(it, "avatarLarger") ?: findFirstString(it, "avatar") }?.let { PublicLinkExtractor.normalizeImageUrl(it, true) }
                    val fallbackName = fallbackRoot?.let { findFirstString(it, "nickname") }
                    base.copy(posts = posts, avatarUrl = base.avatarUrl ?: fallbackAvatar, displayName = if (base.displayName == target.username) fallbackName ?: base.displayName else base.displayName)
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
    var webViewEpoch by remember { mutableIntStateOf(0) }
    var webViewError by remember { mutableStateOf<String?>(null) }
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
                    Text(stringResource(R.string.instagram_sign_in), style = MaterialTheme.typography.titleLarge)
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.close)) }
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
                    val webViewDestroyed = remember(webViewEpoch) { AtomicBoolean(false) }
                    val webViewHolder = remember(webViewEpoch) { arrayOfNulls<WebView>(1) }
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        factory = { ctx ->
                            val container = FrameLayout(ctx)
                            var created: WebView? = null
                            runCatching {
                                val wv = WebView(ctx).also { created = it }
                                wv.apply {
                                    val cm = CookieManager.getInstance()
                                    cm.setAcceptCookie(true)
                                    cm.setAcceptThirdPartyCookies(this, true)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    settings.userAgentString = PublicLinkExtractor.MOBILE_UA
                                    webViewClient = object : WebViewClient() {
                                        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                            webViewDestroyed.set(true)
                                            webViewHolder[0] = null
                                            detachAndDestroyDeadWebView(view)
                                            mainHandler.post { webViewError = context.getString(R.string.webview_unavailable) }
                                            return true
                                        }

                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            val next = request?.url?.toString().orEmpty()
                                            val check = PlatformPolicyGuard.check(next)
                                            val host = runCatching { URI(next).host }.getOrNull()
                                            return !(check is LinkCheckResult.Allowed && ProfileMediaExtractor.isAllowedInstagramAuthHost(host))
                                        }

                                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                            val next = request?.url?.toString().orEmpty()
                                            val scheme = next.substringBefore(':').lowercase(Locale.ROOT)
                                            if (scheme == "data" || scheme == "blob") return null
                                            val status = PlatformPolicyGuard.check(next)
                                            val host = runCatching { URI(next).host }.getOrNull()
                                            if (status !is LinkCheckResult.Allowed || !ProfileMediaExtractor.isAllowedInstagramAuthHost(host)) {
                                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }

                                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                                            val cookies = ProfileMediaExtractor.readLocalInstagramCookies()
                                            if (!cookies.isNullOrBlank()) {
                                                onLoggedIn(cookies)
                                            }
                                        }
                                    }
                                }
                                container.addView(
                                    wv,
                                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                                )
                                webViewHolder[0] = wv
                                wv.loadUrl("https://www.instagram.com/accounts/login/")
                            }.onFailure {
                                webViewDestroyed.set(true)
                                webViewHolder[0] = null
                                detachAndDestroyDeadWebView(created)
                                webViewError = context.getString(R.string.webview_unavailable)
                            }
                            container
                        },
                        onRelease = { container ->
                            val webView = webViewHolder[0]
                            webViewHolder[0] = null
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
