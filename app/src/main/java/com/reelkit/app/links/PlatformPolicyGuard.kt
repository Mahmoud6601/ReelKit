package com.reelkit.app.links

import okhttp3.Dns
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

    internal fun isBlockedHost(host: String): Boolean {
        val rawHost = host.trim().trimEnd('.').lowercase(Locale.ROOT).removePrefix("www.")
        return blocked.any { rawHost == it || rawHost.endsWith(".$it") }
    }

    fun isSafePublicInetAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) return false
        val bytes = addr.address
        // Block carrier-grade NAT 100.64.0.0/10, 0.0.0.0/8, 192.0.0.0/24, and IPv6 unique-local fc00::/7
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0 || b0 == 10 || b0 == 127) return false
            if (b0 == 100 && b1 in 64..127) return false
            if (b0 == 169 && b1 == 254) return false
            if (b0 == 172 && b1 in 16..31) return false
            if (b0 == 192 && b1 == 168) return false
            if (b0 >= 224) return false
        } else if (bytes.size == 16) {
            val first = bytes[0].toInt() and 0xFE
            if (first == 0xFC) return false
        }
        return true
    }

    /**
     * Resolves [host] and validates all returned addresses against public-IP rules.
     * Fails closed (throws [SecurityException]) if resolution fails, returns empty, or yields any private/reserved IP.
     */
    fun validateHostDns(host: String): List<InetAddress> {
        val addrs = try {
            InetAddress.getAllByName(host).toList()
        } catch (e: Exception) {
            throw SecurityException("DNS validation failed for host", e)
        }
        if (addrs.isEmpty() || addrs.any { !isSafePublicInetAddress(it) }) {
            throw SecurityException("Private or local network hosts are blocked")
        }
        return addrs
    }

    /** Parses decimal, hex, octal, and shorthand IPv4 hostforms into 4 unsigned octets if valid. */
    private fun parseEncodedIpv4(host: String): IntArray? {
        fun parsePart(part: String): Long? {
            if (part.isEmpty()) return null
            return when {
                part.startsWith("0x") -> part.substring(2).takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }?.toLongOrNull(16)
                part.length > 1 && part.startsWith("0") -> part.substring(1).takeIf { it.all { c -> c in '0'..'7' } }?.toLongOrNull(8)
                part.all { it in '0'..'9' } -> part.toLongOrNull(10)
                else -> null
            }
        }

        val parts = host.split('.')
        if (parts.size !in 1..4) return null
        val nums = parts.map { parsePart(it) ?: return null }
        return when (nums.size) {
            1 -> {
                val v = nums[0]
                if (v !in 0L..0xFFFF_FFFFL) return null
                intArrayOf(((v ushr 24) and 0xFF).toInt(), ((v ushr 16) and 0xFF).toInt(), ((v ushr 8) and 0xFF).toInt(), (v and 0xFF).toInt())
            }
            2 -> {
                val (a, b) = nums
                if (a !in 0..255 || b !in 0..0xFF_FFFFL) return null
                intArrayOf(a.toInt(), ((b ushr 16) and 0xFF).toInt(), ((b ushr 8) and 0xFF).toInt(), (b and 0xFF).toInt())
            }
            3 -> {
                val (a, b, c) = nums
                if (a !in 0..255 || b !in 0..255 || c !in 0..0xFFFFL) return null
                intArrayOf(a.toInt(), b.toInt(), ((c ushr 8) and 0xFF).toInt(), (c and 0xFF).toInt())
            }
            4 -> {
                if (nums.any { it !in 0..255 }) return null
                intArrayOf(nums[0].toInt(), nums[1].toInt(), nums[2].toInt(), nums[3].toInt())
            }
            else -> null
        }
    }

    private fun isDisallowedIpv4Octets(octets: IntArray): Boolean {
        val a = octets[0]
        val b = octets[1]
        if (a == 0 || a == 10 || a == 127) return true
        if (a == 169 && b == 254) return true
        if (a == 172 && b in 16..31) return true
        if (a == 192 && b == 168) return true
        if (a == 100 && b in 64..127) return true
        return a >= 224
    }

    internal fun isDisallowedLiteralHost(host: String): Boolean {
        val h = host.trim('[', ']').lowercase(Locale.ROOT)
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) return true
        parseEncodedIpv4(h)?.let { octets ->
            return isDisallowedIpv4Octets(octets)
        }
        val isIpv6 = h.contains(':')
        if (h == "::1" || h == "::" || (isIpv6 && (h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd") ||
                h.startsWith("::ffff:") || h.startsWith("0:0:0:0:0:ffff:")))
        ) {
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
            rawHost == "instagram.com" || rawHost.endsWith(".instagram.com") || rawHost == "instagr.am" -> LinkPlatform.INSTAGRAM
            rawHost == "tiktok.com" || rawHost.endsWith(".tiktok.com") -> LinkPlatform.TIKTOK
            rawHost == "facebook.com" || rawHost.endsWith(".facebook.com") || rawHost == "fb.watch" || rawHost.endsWith(".fb.watch") || rawHost == "fb.com" -> LinkPlatform.FACEBOOK
            rawHost == "x.com" || rawHost.endsWith(".x.com") || rawHost == "twitter.com" || rawHost.endsWith(".twitter.com") -> LinkPlatform.X_TWITTER
            rawHost == "reddit.com" || rawHost.endsWith(".reddit.com") || rawHost == "redd.it" -> LinkPlatform.REDDIT
            rawHost == "pinterest.com" || rawHost.endsWith(".pinterest.com") || rawHost == "pin.it" -> LinkPlatform.PINTEREST
            uri.path?.substringAfterLast('.')?.lowercase() in setOf("mp4", "webm", "m4a", "mov", "jpg", "jpeg", "png", "webp", "gif") -> LinkPlatform.DIRECT_MEDIA
            else -> LinkPlatform.OTHER_PUBLIC
        }
        return LinkCheckResult.Allowed(uri.toASCIIString(), platform)
    }
}

/**
 * OkHttp DNS implementation that validates every resolved address and pins the exact validated
 * address list for that connection, eliminating DNS-rebinding TOCTOU on OkHttp sockets.
 * Limitation: Chromium WebView (used only for interactive fallback page inspection) resolves DNS
 * through Android's system stack internally, so WebView navigation checks remain subject to TOCTOU.
 */
object ValidatedPublicDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = PlatformPolicyGuard.validateHostDns(hostname)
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
        PlatformPolicyGuard.validateHostDns(request.url.host)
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
