package com.reelkit.app.links

import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ExtractedMedia(val mediaUrl: String, val platform: LinkPlatform, val audioUrl: String? = null, val fallbackRequired: Boolean = false)
object PublicLinkExtractor {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).followRedirects(true).build()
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
    private fun normalizeUrl(raw: String): String? = raw.replace("\\u0026", "&").replace("\\/", "/").replace("&amp;", "&").takeIf { it.startsWith("http://") || it.startsWith("https://") }

    suspend fun extract(url: String, platform: LinkPlatform): Result<ExtractedMedia> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            if (platform == LinkPlatform.DIRECT_MEDIA) return@runCatching ExtractedMedia(url, platform)
            val page = if (platform == LinkPlatform.REDDIT && !url.endsWith(".json")) url.trimEnd('/') + ".json" else url
            val tweetId = if (platform == LinkPlatform.X_TWITTER) Regex("/(?:status|statuses)/(\\d+)").find(url)?.groupValues?.get(1) else null
            val targets = listOfNotNull(tweetId?.let { "https://cdn.syndication.twimg.com/tweet-result?id=$it&lang=en" }, page)
            var media: String? = null
            var redditPair: Pair<String?, String?>? = null
            for (target in targets) {
                runCatching {
                    val request = Request.Builder().url(target).header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/123.0.0.0 Safari/537.36").header("Accept", "text/html,application/json,*/*").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        val body = response.body?.string().orEmpty()
                        if (platform == LinkPlatform.REDDIT) redditPair = parseRedditJson(body)
                        media = when (platform) {
                            LinkPlatform.TIKTOK -> parseTikTokHtmlOrJson(body)
                            LinkPlatform.INSTAGRAM -> parseInstagramHtmlOrJson(body)
                            LinkPlatform.REDDIT -> redditPair?.first ?: redditPair?.second
                            LinkPlatform.X_TWITTER -> parseTwitterJsonOrHtml(body)
                            LinkPlatform.FACEBOOK -> parseFacebookHtml(body)
                            LinkPlatform.PINTEREST -> parsePinterestHtmlOrJson(body)
                            else -> null
                        }
                    }
                }
                if (media != null) break
            }
            if (media == null) ExtractedMedia("", platform, fallbackRequired = platform in setOf(LinkPlatform.INSTAGRAM, LinkPlatform.FACEBOOK))
            else ExtractedMedia(media!!, platform, audioUrl = redditPair?.second?.takeIf { redditPair?.first != null })
        }
    }
}
