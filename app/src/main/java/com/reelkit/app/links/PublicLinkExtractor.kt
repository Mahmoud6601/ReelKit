package com.reelkit.app.links

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class ExtractedMediaKind { VIDEO, AUDIO, IMAGE }

data class ExtractedMedia(
    val mediaUrl: String,
    val platform: LinkPlatform,
    val audioUrl: String? = null,
    val fallbackRequired: Boolean = false,
    val referer: String? = null,
    val cookies: String? = null,
    val userAgent: String? = null,
    val mediaKind: ExtractedMediaKind = ExtractedMediaKind.VIDEO,
)

private class InMemoryCookieJar : CookieJar {
    private val cookiesByKey = LinkedHashMap<String, Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        cookies.forEach { cookie ->
            val key = "${cookie.domain}|${cookie.path}|${cookie.name}"
            cookiesByKey[key] = cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookiesByKey.entries.removeIf { it.value.expiresAt < now }
        return cookiesByKey.values.filter { it.matches(url) }
    }

    @Synchronized
    fun cookieHeaderFor(targetUrl: String, pageUrl: String): String? {
        val now = System.currentTimeMillis()
        cookiesByKey.entries.removeIf { it.value.expiresAt < now }
        val target = targetUrl.toHttpUrlOrNull()
        val page = pageUrl.toHttpUrlOrNull()
        val matched = LinkedHashMap<String, String>()
        if (target != null) {
            cookiesByKey.values.filter { it.matches(target) }.forEach { matched[it.name] = it.value }
            // Also include parent-domain session cookies if CDN host shares the root domain.
            val targetRoot = rootDomain(target.host)
            cookiesByKey.values
                .filter { rootDomain(it.domain) == targetRoot }
                .forEach { matched.putIfAbsent(it.name, it.value) }
        }
        if (matched.isEmpty() && page != null) {
            cookiesByKey.values.filter { it.matches(page) }.forEach { matched[it.name] = it.value }
        }
        if (matched.isEmpty()) return null
        return matched.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun rootDomain(host: String): String {
        val parts = host.trimStart('.').lowercase(Locale.ROOT).split('.')
        return if (parts.size >= 2) parts.takeLast(2).joinToString(".") else host.lowercase(Locale.ROOT)
    }
}

object PublicLinkExtractor {
    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()

    private val mediaPattern = Regex("""https?://[^"'\s<>\\]+?\.(?:mp4|webm|m4a)(?:\?[^"'\s<>\\]*)?""", RegexOption.IGNORE_CASE)
    private val htmlUrl = Regex("""(?:og:video(?::url|:secure_url)?|video_url|playAddr|contentUrl|fallback_url|downloadAddr|playable_url(?:_quality_hd)?|browser_native_(?:hd|sd)_url|playbackUrl)[^>]{0,240}?(?:content|=|:)\s*["']([^"']+)""", RegexOption.IGNORE_CASE)
    private val metaVideoPatterns = listOf(
        Regex("""<meta[^>]+(?:property|name)=["']og:video(?::url|:secure_url)?["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+content=["']([^"']+)["'][^>]*(?:property|name)=["']og:video(?::url|:secure_url)?["']""", RegexOption.IGNORE_CASE),
    )
    private val metaImagePatterns = listOf(
        Regex("""<meta[^>]+(?:property|name)=["'](?:og:image(?::url|:secure_url)?|twitter:image(?::src)?)["'][^>]*content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]+content=["']([^"']+)["'][^>]*(?:property|name)=["'](?:og:image(?::url|:secure_url)?|twitter:image(?::src)?)["']""", RegexOption.IGNORE_CASE),
    )
    private val scriptTagPatterns = listOf(
        Regex("""<script[^>]+id=["']__UNIVERSAL_DATA_FOR_REHYDRATION__["'][^>]*>(.*?)</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        Regex("""<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
    )
    private val nonVideoExtensions = setOf("m3u8", "mpd", "jpg", "jpeg", "png", "webp", "gif", "svg", "css", "js", "ico", "woff", "woff2", "ttf")
    private val nonImageExtensions = setOf("js", "css", "svg", "ico", "woff", "woff2", "ttf", "m3u8", "mpd", "html", "htm", "mp4", "webm", "m4a", "mov")
    private val imageNoiseMarkers = listOf(
        "rsrc.php",
        "static.xx.fbcdn.net",
        "static.cdninstagram.com",
        "/profile_images/",
        "s150x150",
        "s100x100",
        "p50x50",
        "favicon",
        "sprite",
        "/emoji",
        "default_profile",
    )

    fun parseTikTokHtmlOrJson(body: String): String? =
        findMedia(body, listOf("playAddr", "downloadAddr", "contentUrl"))

    fun parseTikTokImageHtmlOrJson(body: String): String? {
        for (candidateJson in jsonCandidates(body)) {
            val root = runCatching { json.parseToJsonElement(candidateJson) }.getOrNull() ?: continue
            val imagePost = findKey(root, "imagePost")
            val images = imagePost?.let { findKey(it, "images") as? JsonArray }
            val urlList = images?.firstOrNull()?.let { firstImg ->
                (findKey(firstImg, "imageURL") ?: findKey(firstImg, "displayImage"))
                    ?.let { findKey(it, "urlList") as? JsonArray }
            }
            val found = urlList?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull?.let(::normalizeImageUrl) }
            if (found != null) return found
        }
        return null
    }

    fun parseInstagramHtmlOrJson(body: String): String? =
        findMedia(body, listOf("video_url", "playable_url_quality_hd", "playable_url", "og:video", "contentUrl"))

    fun parseInstagramImageHtmlOrJson(body: String): String? {
        val embedImgPatterns = listOf(
            Regex("""<img[^>]+class=["'][^"']*EmbeddedMediaImage[^"']*["'][^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<img[^>]+src=["']([^"']+)["'][^>]*class=["'][^"']*EmbeddedMediaImage[^"']*["']""", RegexOption.IGNORE_CASE),
        )
        embedImgPatterns.forEach { pat ->
            pat.findAll(body).forEach { match ->
                normalizeImageUrl(match.groupValues[1])?.let { return it }
            }
        }
        val normalized = unescapeBody(body)
        listOf("display_url", "display_src").forEach { key ->
            val keyPat = Regex("""["']${Regex.escape(key)}["']\s*:\s*["'](https?://[^"'\s<>]+)["']""", RegexOption.IGNORE_CASE)
            keyPat.findAll(normalized).forEach { match ->
                normalizeImageUrl(match.groupValues[1])?.let { return it }
            }
        }
        for (candidateJson in jsonCandidates(body)) {
            val root = runCatching { json.parseToJsonElement(candidateJson) }.getOrNull() ?: continue
            (findKey(root, "image_versions2")?.let { findKey(it, "candidates") as? JsonArray })
                ?.firstNotNullOfOrNull { c -> findString(c, "url")?.let(::normalizeImageUrl) }
                ?.let { return it }
        }
        metaImagePatterns.forEach { pat ->
            pat.findAll(normalized).forEach { match ->
                normalizeImageUrl(match.groupValues[1])?.let { return it }
            }
        }
        return null
    }

    fun parseRedditJson(body: String): Pair<String?, String?> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val data = root?.let { findKey(it, "secure_media") ?: findKey(it, "media") } ?: root
        return primitive(data, "fallback_url") to primitive(data, "dash_url")
    }

    fun parseRedditImageJsonOrHtml(body: String): String? {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
        if (root != null) {
            listOf("url_overridden_by_dest", "url").forEach { key ->
                findAllStrings(root, key).forEach { raw ->
                    if ("i.redd.it" in raw.lowercase(Locale.ROOT) || raw.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("jpg", "jpeg", "png", "webp", "gif")) {
                        normalizeImageUrl(raw)?.let { return it }
                    }
                }
            }
            val sourceUrl = findKey(root, "preview")?.let { findKey(it, "source") }?.let { findString(it, "url") }
            if (sourceUrl != null) normalizeImageUrl(sourceUrl)?.let { return it }
        }
        val normalized = unescapeBody(body)
        Regex("""https?://i\.redd\.it/[^"'\s<>)]+""", RegexOption.IGNORE_CASE).findAll(normalized).forEach { m ->
            normalizeImageUrl(m.value)?.let { return it }
        }
        metaImagePatterns.forEach { pat ->
            pat.findAll(normalized).forEach { match ->
                normalizeImageUrl(match.groupValues[1])?.let { return it }
            }
        }
        return null
    }

    fun parseTwitterJsonOrHtml(body: String): String? {
        val root = runCatching { json.parseToJsonElement(unescapeUrl(body)) }.getOrNull()
            ?: runCatching { json.parseToJsonElement(body) }.getOrNull()
        bestTwitterVariantUrl(root)?.let { return it }
        return findMedia(body, listOf("video_url", "playbackUrl", "contentUrl", "og:video"))
    }

    fun parseTwitterImageJsonOrHtml(body: String): String? {
        val root = runCatching { json.parseToJsonElement(unescapeUrl(body)) }.getOrNull()
            ?: runCatching { json.parseToJsonElement(body) }.getOrNull()
        if (root != null) {
            val photos = findKey(root, "photos") as? JsonArray
            photos?.firstNotNullOfOrNull { item ->
                findString(item, "url")?.let(::normalizeImageUrl)
            }?.let { return it }

            val mediaDetails = findKey(root, "mediaDetails") as? JsonArray
            mediaDetails?.mapNotNull { it as? JsonObject }?.forEach { item ->
                val type = (item["type"] as? JsonPrimitive)?.contentOrNull.orEmpty().lowercase(Locale.ROOT)
                if (type == "photo") {
                    (item["media_url_https"] as? JsonPrimitive)?.contentOrNull?.let(::normalizeImageUrl)?.let { return it }
                }
            }
        }
        val normalized = unescapeBody(body)
        Regex("""https?://pbs\.twimg\.com/media/[^"'\s<>)]+""", RegexOption.IGNORE_CASE).findAll(normalized).forEach { m ->
            normalizeImageUrl(m.value)?.let { return it }
        }
        metaImagePatterns.forEach { pat ->
            pat.findAll(normalized).forEach { m -> normalizeImageUrl(m.groupValues[1])?.let { return it } }
        }
        return null
    }

    fun parseFacebookHtml(body: String): String? =
        findMedia(body, listOf("browser_native_hd_url", "playable_url_quality_hd", "browser_native_sd_url", "playable_url", "og:video"))

    fun parseFacebookImageHtml(body: String): String? {
        val normalized = unescapeBody(body)
        listOf(
            Regex(""""viewer_image"\s*:\s*\{[^}]*"uri"\s*:\s*"(https?://[^"]+)""""),
            Regex(""""photo_image"\s*:\s*\{[^}]*"uri"\s*:\s*"(https?://[^"]+)""""),
            Regex(""""image"\s*:\s*\{\s*"uri"\s*:\s*"(https?://scontent[^"]+)""""),
        ).forEach { pat ->
            pat.findAll(normalized).forEach { m -> normalizeImageUrl(m.groupValues[1])?.let { return it } }
        }
        metaImagePatterns.forEach { pat ->
            pat.findAll(normalized).forEach { m -> normalizeImageUrl(m.groupValues[1])?.let { return it } }
        }
        Regex("""https?://scontent[^"'\s<>]+\.fbcdn\.net/v/t(?:39|1)\.[^"'\s<>]+""", RegexOption.IGNORE_CASE)
            .findAll(normalized)
            .forEach { m -> normalizeImageUrl(m.value)?.let { return it } }
        return null
    }

    fun parsePinterestHtmlOrJson(body: String): String? {
        for (candidateJson in jsonCandidates(body)) {
            val root = runCatching { json.parseToJsonElement(candidateJson) }.getOrNull() ?: continue
            findKey(root, "video_list")?.let { vList ->
                listOf("V_720P", "V_480P", "V_EXP7").forEach { preset ->
                    findKey(vList, preset)?.let { findString(it, "url")?.let(::normalizeUrl)?.let { u -> return u } }
                }
                findString(vList, "url")?.let(::normalizeUrl)?.let { return it }
            }
            (findKey(root, "videos") as? JsonArray)?.firstNotNullOfOrNull {
                findString(it, "url")?.let(::normalizeUrl)
            }?.let { return it }
        }
        val normalized = unescapeBody(body)
        Regex("""https?://v\d*\.pinimg\.com/videos/[^"'\s<>)]+\.mp4(?:\?[^"'\s<>)]*)?""", RegexOption.IGNORE_CASE)
            .findAll(normalized).forEach { m -> normalizeUrl(m.value)?.let { return it } }
        return findMedia(body, listOf("contentUrl", "playAddr", "downloadAddr", "url"))
    }

    fun parsePinterestImageHtmlOrJson(body: String): String? {
        val normalized = unescapeBody(body)
        Regex(""""orig"\s*:\s*\{[^}]*"url"\s*:\s*"(https?://i\.pinimg\.com/[^"'\s<>)]+)"""").findAll(normalized).forEach { m ->
            normalizeImageUrl(m.groupValues[1])?.let { return it }
        }
        Regex("""https?://i\.pinimg\.com/(?:originals|1200x|736x)/[^"'\s<>\\)]+""", RegexOption.IGNORE_CASE)
            .findAll(normalized).forEach { m ->
                normalizeImageUrl(m.value)?.let { return it }
            }
        metaImagePatterns.forEach { pat ->
            pat.findAll(normalized).forEach { m -> normalizeImageUrl(m.groupValues[1])?.let { return it } }
        }
        return null
    }

    private fun bestTwitterVariantUrl(root: JsonElement?): String? {
        if (root == null) return null
        val variants = findKey(root, "variants") as? JsonArray ?: return null
        return variants
            .mapNotNull { it as? JsonObject }
            .filter { obj ->
                val mime = ((obj["content_type"] ?: obj["type"]) as? JsonPrimitive)?.contentOrNull.orEmpty().lowercase(Locale.ROOT)
                mime.contains("mp4") || mime.isEmpty()
            }
            .sortedByDescending { obj -> (obj["bitrate"] as? JsonPrimitive)?.longOrNull ?: 0L }
            .firstNotNullOfOrNull { obj ->
                val raw = ((obj["url"] ?: obj["src"]) as? JsonPrimitive)?.contentOrNull ?: return@firstNotNullOfOrNull null
                normalizeUrl(raw)
            }
    }

    private fun jsonCandidates(body: String): List<String> = buildList {
        add(body)
        scriptTagPatterns.forEach { pat ->
            pat.findAll(body).forEach { match -> add(match.groupValues[1]) }
        }
    }

    private fun findMedia(body: String, keys: List<String>): String? {
        if (body.isBlank()) return null

        for (candidateJson in jsonCandidates(body)) {
            val root = runCatching { json.parseToJsonElement(candidateJson) }.getOrNull()
            if (root != null) {
                for (key in keys) {
                    findString(root, key)?.let { raw ->
                        normalizeUrl(raw)?.let { return it }
                    }
                }
            }
        }

        val normalized = unescapeBody(body)

        for (key in keys) {
            if (key == "og:video") {
                metaVideoPatterns.forEach { pattern ->
                    pattern.findAll(normalized).forEach { match ->
                        normalizeUrl(match.groupValues[1])?.let { return it }
                    }
                }
            } else {
                val keyPattern = Regex("""["']${Regex.escape(key)}["']\s*:\s*["'](https?://[^"'\s<>]+)["']""", RegexOption.IGNORE_CASE)
                keyPattern.findAll(normalized).forEach { match ->
                    normalizeUrl(match.groupValues[1])?.let { return it }
                }
            }
        }

        htmlUrl.findAll(normalized).forEach { m -> normalizeUrl(m.groupValues[1])?.let { return it } }
        mediaPattern.findAll(normalized).forEach { m -> normalizeUrl(m.value)?.let { return it } }
        return null
    }

    private fun findString(element: JsonElement?, key: String): String? = when (element) {
        is JsonObject -> (element[key] as? JsonPrimitive)?.contentOrNull ?: element.values.firstNotNullOfOrNull { findString(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findString(it, key) }
        else -> null
    }

    private fun findAllStrings(element: JsonElement?, key: String): List<String> = when (element) {
        is JsonObject -> buildList {
            (element[key] as? JsonPrimitive)?.contentOrNull?.let(::add)
            element.values.forEach { addAll(findAllStrings(it, key)) }
        }
        is JsonArray -> element.flatMap { findAllStrings(it, key) }
        else -> emptyList()
    }

    private fun primitive(root: JsonElement?, key: String) = findString(root, key)

    private fun findKey(element: JsonElement?, key: String): JsonElement? = when (element) {
        is JsonObject -> element[key] ?: element.values.firstNotNullOfOrNull { findKey(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findKey(it, key) }
        else -> null
    }

    private fun unescapeBody(raw: String): String = raw
        .replace("""\\\/""", "/")
        .replace("""\/""", "/")
        .replace("""\"""", "\"")
        .replace("""\u002F""", "/", ignoreCase = true)
        .replace("""\u0026""", "&", ignoreCase = true)
        .replace("""\u003D""", "=", ignoreCase = true)
        .replace("""\u003F""", "?", ignoreCase = true)
        .replace("""\u0025""", "%", ignoreCase = true)
        .replace("&amp;", "&")

    private fun unescapeUrl(raw: String): String = raw
        .replace("""\\\/""", "/")
        .replace("""\/""", "/")
        .replace("""\u002F""", "/", ignoreCase = true)
        .replace("""\u0026""", "&", ignoreCase = true)
        .replace("""\u003D""", "=", ignoreCase = true)
        .replace("""\u003F""", "?", ignoreCase = true)
        .replace("""\u0025""", "%", ignoreCase = true)
        .replace("&amp;", "&")
        .trim()

    private fun normalizeUrl(raw: String): String? {
        val cleaned = unescapeUrl(raw).trimEnd(')', '}', ']', ';', ',')
        if (PlatformPolicyGuard.check(cleaned) !is LinkCheckResult.Allowed) return null
        val pathExt = cleaned.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (pathExt in nonVideoExtensions) return null
        return cleaned
    }

    internal fun normalizeImageUrl(raw: String): String? {
        val cleaned = unescapeUrl(raw).trimEnd(')', '}', ']', ';', ',')
        if (PlatformPolicyGuard.check(cleaned) !is LinkCheckResult.Allowed) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (imageNoiseMarkers.any { it in lower }) return null
        val pathExt = lower.substringBefore('?').substringBefore('#').substringAfterLast('.', "")
        if (pathExt in nonImageExtensions) return null
        return cleaned
    }

    private fun readUtf8Capped(body: okhttp3.ResponseBody?, maxBytes: Int = 4 * 1024 * 1024): String {
        if (body == null) return ""
        val source = body.source()
        source.request(maxBytes.toLong())
        val buffer = source.buffer.clone()
        val count = minOf(buffer.size, maxBytes.toLong())
        return buffer.readString(count, Charsets.UTF_8)
    }

    private fun resolveRedditAudioUrl(videoUrl: String): String? {
        val base = videoUrl.substringBefore('?').substringBeforeLast('/')
        val candidates = listOf("DASH_AUDIO_128.mp4", "DASH_audio.mp4", "DASH_AUDIO_64.mp4").map { "$base/$it" }
        return candidates.firstOrNull { candidate ->
            runCatching {
                val head = Request.Builder().url(candidate).head()
                    .header("User-Agent", DESKTOP_UA)
                    .build()
                client.newCall(head).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
    }

    internal fun buildRedditJsonUrl(url: String): String {
        val hashIdx = url.indexOf('#')
        val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
        val withoutHash = if (hashIdx >= 0) url.substring(0, hashIdx) else url
        val qIdx = withoutHash.indexOf('?')
        val query = if (qIdx >= 0) withoutHash.substring(qIdx) else ""
        val base = (if (qIdx >= 0) withoutHash.substring(0, qIdx) else withoutHash).trimEnd('/')
        val jsonBase = if (base.endsWith(".json", ignoreCase = true)) base else "$base.json"
        return jsonBase + query + fragment
    }

    internal fun buildInstagramEmbedUrls(url: String): List<String> {
        val match = Regex("""/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE).find(url)
        val code = match?.groupValues?.getOrNull(1)
        return buildList {
            if (!code.isNullOrBlank()) {
                add("https://www.instagram.com/reel/$code/embed/captioned/")
                add("https://www.instagram.com/p/$code/embed/captioned/")
            }
            add(url)
        }.distinct()
    }

    internal fun computeTwitterSyndicationToken(tweetId: String): String {
        val idNum = tweetId.toDoubleOrNull() ?: return ""
        val value = (idNum / 1e15) * Math.PI
        val intPart = value.toLong()
        val frac = value - intPart
        val intB36 = intPart.toString(36)
        val sb = StringBuilder(intB36)
        var rem = frac
        repeat(12) {
            rem *= 36.0
            val digit = rem.toInt().coerceIn(0, 35)
            sb.append(Character.forDigit(digit, 36))
            rem -= digit
        }
        return sb.toString().replace("0", "").ifBlank { "1" }
    }

    private data class FetchAttempt(val targetUrl: String, val userAgent: String, val isApi: Boolean = false)

    private fun buildAttempts(url: String, platform: LinkPlatform, localClient: OkHttpClient): List<FetchAttempt> {
        return when (platform) {
            LinkPlatform.TIKTOK -> listOf(
                FetchAttempt(url, MOBILE_UA),
                FetchAttempt(url, DESKTOP_UA),
            )
            LinkPlatform.INSTAGRAM -> {
                val directEmbeds = buildInstagramEmbedUrls(url)
                val resolvedUrl = if (directEmbeds.size == 1) resolveRedirectUrl(localClient, url, MOBILE_UA) else null
                val allTargets = if (resolvedUrl != null && resolvedUrl != url) {
                    (buildInstagramEmbedUrls(resolvedUrl) + directEmbeds).distinct()
                } else {
                    directEmbeds
                }
                allTargets.map { FetchAttempt(it, DESKTOP_UA) }
            }
            LinkPlatform.FACEBOOK -> listOf(
                FetchAttempt(url, DESKTOP_UA),
                FetchAttempt(url, MOBILE_UA),
            )
            LinkPlatform.X_TWITTER -> {
                val tweetId = Regex("""/(?:status|statuses)/(\d+)""").find(url)?.groupValues?.get(1)
                buildList {
                    if (tweetId != null) {
                        val token = computeTwitterSyndicationToken(tweetId)
                        add(FetchAttempt("https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&lang=en&token=$token", DESKTOP_UA, isApi = true))
                    }
                    add(FetchAttempt(url, DESKTOP_UA))
                }
            }
            LinkPlatform.REDDIT -> {
                val canonical = if (url.contains("redd.it", ignoreCase = true) || url.contains("/s/", ignoreCase = true)) {
                    resolveRedirectUrl(localClient, url, DESKTOP_UA) ?: url
                } else url
                val jsonUrl = buildRedditJsonUrl(canonical)
                val oldJsonUrl = jsonUrl.replace("://www.reddit.com", "://old.reddit.com", ignoreCase = true)
                    .replace("://reddit.com", "://old.reddit.com", ignoreCase = true)
                val oldHtmlUrl = canonical.replace("://www.reddit.com", "://old.reddit.com", ignoreCase = true)
                    .replace("://reddit.com", "://old.reddit.com", ignoreCase = true)
                listOf(oldJsonUrl, jsonUrl).distinct().map { FetchAttempt(it, DESKTOP_UA, isApi = true) } +
                    listOf(FetchAttempt(oldHtmlUrl, DESKTOP_UA, isApi = false))
            }
            else -> listOf(FetchAttempt(url, DESKTOP_UA))
        }
    }

    private fun resolveRedirectUrl(localClient: OkHttpClient, url: String, userAgent: String): String? = runCatching {
        val req = buildNavigationRequest(url, userAgent, isApi = false)
        localClient.newCall(req).execute().use { resp -> resp.request.url.toString() }
    }.getOrNull()

    private fun buildNavigationRequest(url: String, userAgent: String, isApi: Boolean): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Language", "en-US,en;q=0.9")
        if (isApi) {
            builder.header("Accept", "application/json,text/plain,*/*")
        } else {
            builder
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .header("Sec-Fetch-User", "?1")
                .header("Upgrade-Insecure-Requests", "1")
        }
        return builder.build()
    }

    private fun defaultRefererFor(platform: LinkPlatform, pageUrl: String): String = when (platform) {
        LinkPlatform.TIKTOK -> "https://www.tiktok.com/"
        LinkPlatform.INSTAGRAM -> "https://www.instagram.com/"
        LinkPlatform.FACEBOOK -> "https://www.facebook.com/"
        LinkPlatform.X_TWITTER -> "https://x.com/"
        LinkPlatform.REDDIT -> "https://www.reddit.com/"
        LinkPlatform.PINTEREST -> "https://www.pinterest.com/"
        else -> pageUrl
    }

    private fun parseImageFallback(body: String, platform: LinkPlatform): String? = when (platform) {
        LinkPlatform.TIKTOK -> parseTikTokImageHtmlOrJson(body)
        LinkPlatform.INSTAGRAM -> parseInstagramImageHtmlOrJson(body)
        LinkPlatform.REDDIT -> parseRedditImageJsonOrHtml(body)
        LinkPlatform.X_TWITTER -> parseTwitterImageJsonOrHtml(body)
        LinkPlatform.FACEBOOK -> parseFacebookImageHtml(body)
        LinkPlatform.PINTEREST -> parsePinterestImageHtmlOrJson(body)
        else -> {
            val normalized = unescapeBody(body)
            metaImagePatterns.firstNotNullOfOrNull { pat ->
                pat.findAll(normalized).firstNotNullOfOrNull { m -> normalizeImageUrl(m.groupValues[1]) }
            }
        }
    }

    suspend fun extract(url: String, platform: LinkPlatform): Result<ExtractedMedia> = withContext(Dispatchers.IO) {
        runCatching {
            if (PlatformPolicyGuard.isBlockedUrl(url)) throw SecurityException("YouTube links are blocked by policy")
            if (platform == LinkPlatform.DIRECT_MEDIA) {
                val pathExt = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.ROOT)
                val directKind = when (pathExt) {
                    in setOf("jpg", "jpeg", "png", "webp", "gif") -> ExtractedMediaKind.IMAGE
                    in setOf("m4a", "mp3", "ogg", "wav", "flac") -> ExtractedMediaKind.AUDIO
                    else -> ExtractedMediaKind.VIDEO
                }
                return@runCatching ExtractedMedia(url, platform, userAgent = DESKTOP_UA, mediaKind = directKind)
            }
            val jar = InMemoryCookieJar()
            val localClient = client.newBuilder().cookieJar(jar).build()
            val attempts = buildAttempts(url, platform, localClient)

            var videoUrl: String? = null
            var imageUrl: String? = null
            var usedUa = DESKTOP_UA
            var usedPageUrl = url
            var redditPair: Pair<String?, String?>? = null
            var lastSecurityError: SecurityException? = null

            for (attempt in attempts) {
                try {
                    val request = buildNavigationRequest(attempt.targetUrl, attempt.userAgent, attempt.isApi)
                    localClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        usedPageUrl = response.request.url.toString()
                        usedUa = attempt.userAgent
                        val body = readUtf8Capped(response.body)
                        if (platform == LinkPlatform.REDDIT) redditPair = parseRedditJson(body)
                        videoUrl = when (platform) {
                            LinkPlatform.TIKTOK -> parseTikTokHtmlOrJson(body)
                            LinkPlatform.INSTAGRAM -> parseInstagramHtmlOrJson(body)
                            LinkPlatform.REDDIT -> normalizeUrl(redditPair?.first.orEmpty()) ?: normalizeUrl(redditPair?.second.orEmpty()) ?: findMedia(body, listOf("fallback_url", "contentUrl", "og:video"))
                            LinkPlatform.X_TWITTER -> parseTwitterJsonOrHtml(body)
                            LinkPlatform.FACEBOOK -> parseFacebookHtml(body)
                            LinkPlatform.PINTEREST -> parsePinterestHtmlOrJson(body)
                            else -> findMedia(body, listOf("og:video", "contentUrl", "video_url", "playbackUrl"))
                        }
                        if (videoUrl == null && imageUrl == null) {
                            imageUrl = parseImageFallback(body, platform)
                        }
                    }
                } catch (sec: SecurityException) {
                    lastSecurityError = sec
                } catch (_: Exception) {
                    // Try remaining targets or allow WebView fallback below.
                }
                if (videoUrl != null) break
            }

            if (videoUrl == null && imageUrl == null && lastSecurityError != null) {
                throw lastSecurityError
            }
            val safeVideo = videoUrl?.takeIf { PlatformPolicyGuard.check(it) is LinkCheckResult.Allowed }
            val safeImage = imageUrl?.takeIf { PlatformPolicyGuard.check(it) is LinkCheckResult.Allowed }
            when {
                safeVideo != null -> {
                    val resolvedAudio = if (platform == LinkPlatform.REDDIT && redditPair?.first != null) {
                        resolveRedditAudioUrl(safeVideo)?.takeIf { PlatformPolicyGuard.check(it) is LinkCheckResult.Allowed }
                    } else null
                    val cookieHeader = jar.cookieHeaderFor(safeVideo, usedPageUrl)
                    ExtractedMedia(
                        mediaUrl = safeVideo,
                        platform = platform,
                        audioUrl = resolvedAudio,
                        referer = defaultRefererFor(platform, usedPageUrl),
                        cookies = cookieHeader,
                        userAgent = usedUa,
                        mediaKind = ExtractedMediaKind.VIDEO,
                    )
                }
                safeImage != null -> {
                    val cookieHeader = jar.cookieHeaderFor(safeImage, usedPageUrl)
                    ExtractedMedia(
                        mediaUrl = safeImage,
                        platform = platform,
                        referer = defaultRefererFor(platform, usedPageUrl),
                        cookies = cookieHeader,
                        userAgent = usedUa,
                        mediaKind = ExtractedMediaKind.IMAGE,
                    )
                }
                else -> ExtractedMedia("", platform, fallbackRequired = true, userAgent = usedUa)
            }
        }
    }
}
