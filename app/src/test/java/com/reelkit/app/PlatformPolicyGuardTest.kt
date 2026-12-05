package com.reelkit.app

import com.reelkit.app.links.*
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class PlatformPolicyGuardTest {
    @Test fun blocksEveryYouTubeHostAndShareForm() {
        listOf(
            "https://youtube.com/watch?v=abc", "https://www.youtube.com/shorts/abc",
            "https://m.youtube.com/watch?v=abc", "https://youtu.be/abc", "https://music.youtube.com/watch?v=abc",
            "https://www.youtube-nocookie.com/embed/abc", "https://yt.be/abc", "https://rr1---sn.googlevideo.com/video.mp4",
            "HTTPS://YOUTUBE.COM/shorts/123", "  https://youtu.be/abc  ", "Watch this https://youtu.be/abc123",
            "http://youtube.com/embed/abc", "https://www.youtube.com/live/abc", "https://gaming.youtube.com/abc",
            "https://youtube-nocookie.com/embed/abc", "https://sub.yt.be/abc", "https://sub.youtu.be/abc",
            "https://googlevideo.com/video.mp4?x=1", "https://www.youtube.com/playlist?list=abc",
            "https://youtubekids.com/watch?v=abc", "https://youtubei.googleapis.com/youtubei/v1/player",
            "https://i.ytimg.com/vi/abc/hqdefault.jpg", "https://youtube.googleapis.com/youtube/v3/videos"
        ).forEach {
            assertEquals(it, LinkCheckResult.BlockedYouTube, PlatformPolicyGuard.check(it))
            assertTrue(it, PlatformPolicyGuard.isBlockedUrl(it))
        }
    }

    @Test fun classifiesSupportedPlatformsAndDirectMedia() {
        mapOf(
            LinkPlatform.INSTAGRAM to listOf("https://instagram.com/reel/123", "https://www.instagram.com/p/123"),
            LinkPlatform.TIKTOK to listOf("https://tiktok.com/@user/video/123", "https://vm.tiktok.com/abc"),
            LinkPlatform.FACEBOOK to listOf("https://facebook.com/reel/123", "https://fb.watch/abc"),
            LinkPlatform.X_TWITTER to listOf("https://x.com/user/status/123", "https://twitter.com/user/status/123"),
            LinkPlatform.REDDIT to listOf("https://reddit.com/r/test/comments/123", "https://redd.it/123"),
            LinkPlatform.PINTEREST to listOf("https://pinterest.com/pin/123", "https://pin.it/abc"),
            LinkPlatform.DIRECT_MEDIA to listOf(
                "https://cdn.example.org/video.mp4",
                "https://cdn.example.org/VIDEO.MP4?token=abc",
                "https://cdn.example.org/photo.jpg",
                "https://cdn.example.org/photo.png?size=orig",
                "https://cdn.example.org/anim.webp",
            ),
            LinkPlatform.OTHER_PUBLIC to listOf("https://example.org/page", "https://youtube.com.example.org/watch", "https://notyoutube.com/watch")
        ).forEach { (platform, urls) -> urls.forEach { url ->
            val result = PlatformPolicyGuard.check(url)
            assertTrue(url, result is LinkCheckResult.Allowed)
            assertEquals(url, platform, (result as LinkCheckResult.Allowed).platform)
        } }
    }

    @Test fun rejectsInvalidInputAndTrimsSharePunctuation() {
        listOf("", "  ", "not a URL", "youtube.com/watch", "ftp://example.org/a.mp4", "https://", "https://[bad", "https://exa[mple.org").forEach {
            assertEquals(it, LinkCheckResult.Invalid, PlatformPolicyGuard.check(it))
        }
        assertEquals("https://example.org/a.mp4", PlatformPolicyGuard.extractFirstUrl("Watch (https://example.org/a.mp4)."))
    }

    @Test fun rejectsCleartextAndInternalSsrfTargets() {
        listOf(
            "http://example.org/a.mp4",
            "https://localhost/a.mp4",
            "https://sub.localhost/a.mp4",
            "https://127.0.0.1/a.mp4",
            "https://10.0.0.1/a.mp4",
            "https://172.16.0.1/a.mp4",
            "https://192.168.1.1/a.mp4",
            "https://169.254.169.254/latest/meta-data",
            "https://[::1]/a.mp4",
        ).forEach { url ->
            assertEquals(url, LinkCheckResult.Invalid, PlatformPolicyGuard.check(url))
        }
        assertFalse(PlatformPolicyGuard.isSafePublicInetAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        assertFalse(PlatformPolicyGuard.isSafePublicInetAddress(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))))
        assertFalse(PlatformPolicyGuard.isSafePublicInetAddress(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))))
        assertFalse(PlatformPolicyGuard.isSafePublicInetAddress(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))))
        assertTrue(PlatformPolicyGuard.isSafePublicInetAddress(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))))
    }

    @Test fun rejectsEncodedDecimalHexOctalAndShorthandPrivateIps() {
        listOf(
            "https://2130706433/a.mp4",
            "https://0x7f000001/a.mp4",
            "https://0177.0.0.1/a.mp4",
            "https://0x7f.0.0.1/a.mp4",
            "https://127.1/a.mp4",
            "https://10.1/a.mp4",
            "https://192.168.1/a.mp4",
            "https://[0:0:0:0:0:ffff:127.0.0.1]/a.mp4",
        ).forEach { url ->
            assertEquals(url, LinkCheckResult.Invalid, PlatformPolicyGuard.check(url))
        }
        assertThrows(SecurityException::class.java) {
            PlatformPolicyGuard.validateHostDns("127.0.0.1")
        }
    }

    @Test fun allowsLegitHostsStartingWithFcOrFdWhileBlockingIpv6Ula() {
        listOf(
            "https://fcm.googleapis.com/media/clip.mp4",
            "https://fdroid.org/repo/demo.mp4",
        ).forEach { url ->
            assertTrue(url, PlatformPolicyGuard.check(url) is LinkCheckResult.Allowed)
        }
        listOf(
            "https://[fc00::1]/a.mp4",
            "https://[fd12:3456::1]/a.mp4",
        ).forEach { url ->
            assertEquals(url, LinkCheckResult.Invalid, PlatformPolicyGuard.check(url))
        }
    }
    @Test fun extractorFallbackCannotSubstituteDashForProgressiveOrAcceptBlockedCdn() {
        val parser = com.reelkit.app.links.PublicLinkExtractor
        val facebook = com.reelkit.app.links.LinkPlatform.FACEBOOK
        assertNull(parser.progressiveFallback("""{"representations":[{"base_url":"https://cdn.test/video-only.mp4"}]}""", facebook))
        assertNull(parser.progressiveFallback("""{"browser_native_hd_url":"https://googlevideo.com/blocked.mp4"}""", facebook))
        assertEquals("https://cdn.test/hd.mp4", parser.progressiveFallback("""{"browser_native_sd_url":"https://cdn.test/sd.mp4","browser_native_hd_url":"https://cdn.test/hd.mp4"}""", facebook))
    }
}
