package com.reelkit.app

import com.reelkit.app.links.*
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
            LinkPlatform.DIRECT_MEDIA to listOf("https://cdn.example.org/video.mp4", "https://cdn.example.org/VIDEO.MP4?token=abc"),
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
}
