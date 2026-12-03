package com.reelkit.app.links

import android.net.Uri
import java.net.URI
import java.util.Locale

enum class LinkPlatform { INSTAGRAM, TIKTOK, FACEBOOK, X_TWITTER, REDDIT, PINTEREST, DIRECT_MEDIA, OTHER_PUBLIC, INVALID }
sealed interface LinkCheckResult {
    data class Allowed(val url: String, val platform: LinkPlatform) : LinkCheckResult
    data object BlockedYouTube : LinkCheckResult
    data object Invalid : LinkCheckResult
}
object PlatformPolicyGuard {
    private val urlPattern = Regex("https?://[^\\s<>\\\"']+", RegexOption.IGNORE_CASE)
    private val blocked = setOf("youtube.com", "youtube-nocookie.com", "youtu.be", "yt.be", "googlevideo.com")
    fun extractFirstUrl(text: String): String? = urlPattern.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')
    fun check(sharedTextOrUrl: String): LinkCheckResult {
        val candidate = extractFirstUrl(sharedTextOrUrl.trim()) ?: return LinkCheckResult.Invalid
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return LinkCheckResult.Invalid
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return LinkCheckResult.Invalid
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return LinkCheckResult.Invalid
        if (blocked.any { host == it || host.endsWith(".$it") }) return LinkCheckResult.BlockedYouTube
        val platform = when {
            host == "instagram.com" || host.endsWith(".instagram.com") -> LinkPlatform.INSTAGRAM
            host == "tiktok.com" || host.endsWith(".tiktok.com") -> LinkPlatform.TIKTOK
            host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.watch" || host.endsWith(".fb.watch") -> LinkPlatform.FACEBOOK
            host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com") -> LinkPlatform.X_TWITTER
            host == "reddit.com" || host.endsWith(".reddit.com") || host == "redd.it" -> LinkPlatform.REDDIT
            host == "pinterest.com" || host.endsWith(".pinterest.com") || host == "pin.it" -> LinkPlatform.PINTEREST
            uri.path?.substringAfterLast('.')?.lowercase() in setOf("mp4", "webm", "m4a", "mov") -> LinkPlatform.DIRECT_MEDIA
            else -> LinkPlatform.OTHER_PUBLIC
        }
        return LinkCheckResult.Allowed(uri.toASCIIString(), platform)
    }
}
