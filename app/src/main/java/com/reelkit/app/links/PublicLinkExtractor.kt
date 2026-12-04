package com.reelkit.app.links

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ExtractedMedia(val mediaUrl: String, val platform: LinkPlatform, val audioUrl: String? = null, val fallbackRequired: Boolean = false)

object PublicLinkExtractor {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .dns(ValidatedPublicDns)
        .addNetworkInterceptor(YouTubeRedirectGuardInterceptor)
        .build()
    private val mediaPattern = Regex("""https?://[^"'\s<>]+?\.(?:mp4|webm|m4a)(?:\?[^"'\s<>]*)?""", RegexOption.IGNORE_CASE)
    private val htmlUrl = Regex("""(?:og:video(?::url)?|video_url|playAddr|contentUrl|fallback_url|downloadAddr|playable_url)[^>]{0,240}?(?:content|=|:)\s*["']([^"']+)""", RegexOption.IGNORE_CASE)

    fun parseTikTokHtmlOrJson(body: String): String? = findMedia(body, listOf("playAddr", "downloadAddr", "contentUrl"))
    fun parseInstagramHtmlOrJson(body: String): String? = findMedia(body, listOf("video_url", "og:video", "contentUrl"))
    fun parseRedditJson(body: String): Pair<String?, String?> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val data = root?.let { findKey(it, "secure_media") ?: findKey(it, "media") } ?: root
        return primitive(data, "fallback_url") to primitive(data, "dash_url")
    }
    fun parseTwitterJsonOrHtml(body: String): String? = findMedia(body, listOf("video_url", "contentUrl", "playbackUrl", "og:video"))
    fun parseFacebookHtml(body: String): String? = findMedia(body, listOf("og:video", "playable_url", "browser_native_hd_url", "browser_native_sd_url"))
    fun parsePinterestHtmlOrJson(body: String): String? = findMedia(body, listOf("contentUrl", "playAddr", "downloadAddr", "url"))

    private fun findMedia(body: String, keys: List<String>): String? {
        val normalized = body.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        val root = runCatching { json.parseToJsonElement(normalized) }.getOrNull()
        keys.forEach { key -> findString(root, key)?.let { normalizeUrl(it)?.let { url -> return url } } }
        htmlUrl.findAll(normalized).forEach { m -> normalizeUrl(m.groupValues[1])?.let { return it } }
        mediaPattern.find(normalized)?.value?.let { normalizeUrl(it)?.let { url -> return url } }
        return null
    }

    private fun findString(element: JsonElement?, key: String): String? = when (element) {
        is JsonObject -> (element[key] as? JsonPrimitive)?.contentOrNull ?: element.values.firstNotNullOfOrNull { findString(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findString(it, key) }
        else -> null
    }

    private fun primitive(root: JsonElement?, key: String) = findString(root, key)

    private fun findKey(element: JsonElement?, key: String): JsonElement? = when (element) {
        is JsonObject -> element[key] ?: element.values.firstNotNullOfOrNull { findKey(it, key) }
        is JsonArray -> element.firstNotNullOfOrNull { findKey(it, key) }
        else -> null
    }

    private fun normalizeUrl(raw: String): String? =
        raw.replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&")
            .takeIf { PlatformPolicyGuard.check(it) is LinkCheckResult.Allowed }

    private fun readUtf8Capped(body: okhttp3.ResponseBody?, maxBytes: Int = 2 * 1024 * 1024): String {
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
                    .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/123.0.0.0 Safari/537.36")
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

    suspend fun extract(url: String, platform: LinkPlatform): Result<ExtractedMedia> = withContext(Dispatchers.IO) {
        runCatching {
            if (PlatformPolicyGuard.isBlockedUrl(url)) throw SecurityException("YouTube links are blocked by policy")
            if (platform == LinkPlatform.DIRECT_MEDIA) return@runCatching ExtractedMedia(url, platform)
            val page = if (platform == LinkPlatform.REDDIT) buildRedditJsonUrl(url) else url
            val tweetId = if (platform == LinkPlatform.X_TWITTER) Regex("/(?:status|statuses)/(\\d+)").find(url)?.groupValues?.get(1) else null
            val targets = listOfNotNull(tweetId?.let { "https://cdn.syndication.twimg.com/tweet-result?id=$it&lang=en" }, page)
            var media: String? = null
            var redditPair: Pair<String?, String?>? = null
            var lastSecurityError: SecurityException? = null
            for (target in targets) {
                try {
                    val request = Request.Builder().url(target)
                        .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/123.0.0.0 Safari/537.36")
                        .header("Accept", "text/html,application/json,*/*")
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        val body = readUtf8Capped(response.body)
                        if (platform == LinkPlatform.REDDIT) redditPair = parseRedditJson(body)
                        media = when (platform) {
                            LinkPlatform.TIKTOK -> parseTikTokHtmlOrJson(body)
                            LinkPlatform.INSTAGRAM -> parseInstagramHtmlOrJson(body)
                            LinkPlatform.REDDIT -> normalizeUrl(redditPair?.first.orEmpty()) ?: normalizeUrl(redditPair?.second.orEmpty())
                            LinkPlatform.X_TWITTER -> parseTwitterJsonOrHtml(body)
                            LinkPlatform.FACEBOOK -> parseFacebookHtml(body)
                            LinkPlatform.PINTEREST -> parsePinterestHtmlOrJson(body)
                            else -> findMedia(body, listOf("og:video", "contentUrl", "video_url", "playbackUrl"))
                        }
                    }
                } catch (sec: SecurityException) {
                    lastSecurityError = sec
                } catch (_: Exception) {
                    // Try remaining targets or allow WebView fallback below.
                }
                if (media != null) break
            }
            if (media == null && lastSecurityError != null) {
                throw lastSecurityError
            }
            val safeMedia = media?.takeIf { PlatformPolicyGuard.check(it) is LinkCheckResult.Allowed }
            if (safeMedia == null) {
                ExtractedMedia("", platform, fallbackRequired = true)
            } else {
                val resolvedAudio = if (platform == LinkPlatform.REDDIT && redditPair?.first != null) {
                    resolveRedditAudioUrl(safeMedia)?.takeIf { PlatformPolicyGuard.check(it) is LinkCheckResult.Allowed }
                } else null
                ExtractedMedia(safeMedia, platform, audioUrl = resolvedAudio)
            }
        }
    }
}
