package com.reelkit.app.links

import okhttp3.Interceptor
import okhttp3.Response
import java.net.InetAddress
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
    private val blocked = setOf(
        "youtube.com",
        "youtube-nocookie.com",
        "youtubekids.com",
        "youtubei.googleapis.com",
        "youtube.googleapis.com",
        "ytimg.com",
        "youtu.be",
        "yt.be",
        "googlevideo.com",
    )

    fun extractFirstUrl(text: String): String? =
        urlPattern.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')

    fun isBlockedUrl(url: String): Boolean = check(url) == LinkCheckResult.BlockedYouTube

    fun isSafePublicInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) return false
        val bytes = addr.address
        // Block carrier-grade NAT 100.64.0.0/10 and IPv6 unique-local fc00::/7
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 100 && b1 in 64..127) return false
        } else if (bytes.size == 16) {
            val first = bytes[0].toInt() and 0xFE
            if (first == 0xFC) return false
        }
        return true
    }

    private fun isDisallowedLiteralHost(host: String): Boolean {
        val h = host.trim('[', ']').lowercase(Locale.ROOT)
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) return true
        val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(h)
        if (ipv4 != null) {
            val a = ipv4.groupValues[1].toIntOrNull() ?: return true
            val b = ipv4.groupValues[2].toIntOrNull() ?: return true
            if (a == 0 || a == 10 || a == 127) return true
            if (a == 169 && b == 254) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
            if (a == 100 && b in 64..127) return true
            if (a >= 224) return true
        }
        if (h == "::1" || h == "::" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("::ffff:")) {
            return true
        }
        return false
    }

    fun check(sharedTextOrUrl: String): LinkCheckResult {
        val candidate = extractFirstUrl(sharedTextOrUrl.trim()) ?: return LinkCheckResult.Invalid
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return LinkCheckResult.Invalid
        val rawHost = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return LinkCheckResult.Invalid
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https")) return LinkCheckResult.Invalid
        if (blocked.any { rawHost == it || rawHost.endsWith(".$it") }) return LinkCheckResult.BlockedYouTube
        if (scheme != "https") return LinkCheckResult.Invalid
        if (isDisallowedLiteralHost(rawHost)) return LinkCheckResult.Invalid
        val platform = when {
            rawHost == "instagram.com" || rawHost.endsWith(".instagram.com") -> LinkPlatform.INSTAGRAM
            rawHost == "tiktok.com" || rawHost.endsWith(".tiktok.com") -> LinkPlatform.TIKTOK
            rawHost == "facebook.com" || rawHost.endsWith(".facebook.com") || rawHost == "fb.watch" || rawHost.endsWith(".fb.watch") -> LinkPlatform.FACEBOOK
            rawHost == "x.com" || rawHost.endsWith(".x.com") || rawHost == "twitter.com" || rawHost.endsWith(".twitter.com") -> LinkPlatform.X_TWITTER
            rawHost == "reddit.com" || rawHost.endsWith(".reddit.com") || rawHost == "redd.it" -> LinkPlatform.REDDIT
            rawHost == "pinterest.com" || rawHost.endsWith(".pinterest.com") || rawHost == "pin.it" -> LinkPlatform.PINTEREST
            uri.path?.substringAfterLast('.')?.lowercase() in setOf("mp4", "webm", "m4a", "mov") -> LinkPlatform.DIRECT_MEDIA
            else -> LinkPlatform.OTHER_PUBLIC
        }
        return LinkCheckResult.Allowed(uri.toASCIIString(), platform)
    }
}

object YouTubeRedirectGuardInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val urlStr = request.url.toString()
        when (PlatformPolicyGuard.check(urlStr)) {
            LinkCheckResult.BlockedYouTube -> throw SecurityException("YouTube links are blocked by policy")
            LinkCheckResult.Invalid -> throw SecurityException("Unsafe or unsupported URL")
            is LinkCheckResult.Allowed -> Unit
        }
        val addrs = runCatching { InetAddress.getAllByName(request.url.host) }.getOrNull().orEmpty()
        if (addrs.any { !PlatformPolicyGuard.isSafePublicInetAddress(it) }) {
            throw SecurityException("Private or local network hosts are blocked")
        }
        val response = chain.proceed(request)
        val location = response.header("Location")
        if (!location.isNullOrBlank()) {
            val resolved = request.url.resolve(location)?.toString() ?: location
            when (PlatformPolicyGuard.check(resolved)) {
                LinkCheckResult.BlockedYouTube -> {
                    response.close()
                    throw SecurityException("Redirects to YouTube are blocked by policy")
                }
                LinkCheckResult.Invalid -> {
                    response.close()
                    throw SecurityException("Unsafe redirect target blocked")
                }
                is LinkCheckResult.Allowed -> Unit
            }
        }
        return response
    }
}
