package com.reelkit.app

import android.net.Uri
import com.reelkit.app.links.InMemoryCookieJar
import com.reelkit.app.links.ProfileMediaExtractor
import com.reelkit.app.links.PublicLinkExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass11InstagramAuthFlowTest {

    @Test
    fun sessionCookieParserRejectsEmptyDeletedAndSubstringMatches() {
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie(null))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie(""))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("csrftoken=abc; ds_user_id=123456"))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("other_sessionid=1234567890abcdef"))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("sessionid=; csrftoken=abc"))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("sessionid=\"\"; csrftoken=abc"))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("sessionid=deleted; ds_user_id=123"))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("sessionid=null"))
        assertFalse(ProfileMediaExtractor.hasValidInstagramSessionCookie("sessionid=short"))

        assertTrue(ProfileMediaExtractor.hasValidInstagramSessionCookie("csrftoken=xyz; sessionid=12345678%3Aabcd%3A1"))
        assertTrue(ProfileMediaExtractor.hasValidInstagramSessionCookie("sessionid=\"12345678%3Aabcd\""))
        val map = ProfileMediaExtractor.parseInstagramCookieMap(" csrftoken = tok123 ; sessionid = 9876543210%3A1 ")
        assertEquals("tok123", map["csrftoken"])
        assertEquals("9876543210%3A1", map["sessionid"])
    }

    @Test
    fun authUrlClassifierHandlesIntentDeepLinksAndJsonQueryCharsWithoutBlocking() {
        val openAppIntent = "intent://instagram.com/_n/mainfeed#Intent;package=com.instagram.android;scheme=https;end"
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.RedirectMainFrame(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL),
            ProfileMediaExtractor.classifyInstagramAuthUrl(openAppIntent, isMainFrame = true),
        )

        val fallbackLogin = "https://www.instagram.com/accounts/login/?next=%2F"
        val intentWithLoginFallback =
            "intent://instagram.com/#Intent;package=com.instagram.android;S.browser_fallback_url=${Uri.encode(fallbackLogin)};end"
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.RedirectMainFrame(fallbackLogin),
            ProfileMediaExtractor.classifyInstagramAuthUrl(intentWithLoginFallback, isMainFrame = true),
        )

        val intentWithRootFallback =
            "intent://instagram.com/#Intent;package=com.instagram.android;S.browser_fallback_url=${Uri.encode("https://www.instagram.com/")};end"
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.RedirectMainFrame(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL),
            ProfileMediaExtractor.classifyInstagramAuthUrl(intentWithRootFallback, isMainFrame = true),
        )

        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.RedirectMainFrame(ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL),
            ProfileMediaExtractor.classifyInstagramAuthUrl("instagram://mainfeed", isMainFrame = true),
        )
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.Block,
            ProfileMediaExtractor.classifyInstagramAuthUrl("instagram://mainfeed", isMainFrame = false),
        )

        // Regression test: WHATWG-valid URLs containing {, }, | must not fail java.net.URI parsing.
        val graphqlUrl = "https://www.instagram.com/graphql/query/?doc_id=123&variables={\"id\":\"42\"}|v1"
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.Allow,
            ProfileMediaExtractor.classifyInstagramAuthUrl(graphqlUrl, isMainFrame = false),
        )
        val recaptchaUrl = "https://www.google.com/recaptcha/enterprise/reload?k=abc|def"
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.Allow,
            ProfileMediaExtractor.classifyInstagramAuthUrl(recaptchaUrl, isMainFrame = false),
        )
        assertEquals(
            ProfileMediaExtractor.InstagramAuthUrlAction.Block,
            ProfileMediaExtractor.classifyInstagramAuthUrl(recaptchaUrl, isMainFrame = true),
        )

        for (blocked in listOf(
            "http://www.instagram.com/accounts/login/",
            "https://www.youtube.com/watch?v=123",
            "https://127.0.0.1/accounts/login/",
            "https://evil-instagram.example.org/login",
        )) {
            assertEquals(blocked, ProfileMediaExtractor.InstagramAuthUrlAction.Block, ProfileMediaExtractor.classifyInstagramAuthUrl(blocked, isMainFrame = true))
            assertEquals(blocked, ProfileMediaExtractor.InstagramAuthUrlAction.Block, ProfileMediaExtractor.classifyInstagramAuthUrl(blocked, isMainFrame = false))
        }
    }

    @Test
    fun unauthenticatedRootLandingDetectorIgnoresChallengeAndLoginUrls() {
        assertTrue(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://www.instagram.com/"))
        assertTrue(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://m.instagram.com/?utm_source=ig_web"))
        assertFalse(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://www.instagram.com/accounts/login/"))
        assertFalse(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://www.instagram.com/accounts/onetap/"))
        assertFalse(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://www.instagram.com/challenge/"))
        assertFalse(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://www.instagram.com/checkpoint/"))
        assertFalse(ProfileMediaExtractor.isUnauthenticatedInstagramRootLanding("https://www.instagram.com/?__coig_challenged=1"))
    }

    @Test
    fun seedInstagramCookiesPreservesDomainIsolationAndLoginRequiredDetection() {
        val jar = InMemoryCookieJar()
        ProfileMediaExtractor.seedInstagramSessionCookies(jar, "csrftoken=csrf123; sessionid=validSession12345")

        val igHeader = jar.cookieHeaderFor("https://www.instagram.com/api/v1/media/1/info/", "https://www.instagram.com/reel/abc/")
        assertTrue(igHeader.orEmpty().contains("sessionid=validSession12345"))
        assertTrue(igHeader.orEmpty().contains("csrftoken=csrf123"))

        val cdnHeader = jar.cookieHeaderFor("https://scontent.cdninstagram.com/v/video.mp4", "https://www.instagram.com/reel/abc/")
        assertTrue(cdnHeader.orEmpty().contains("sessionid=validSession12345"))

        val externalHeader = jar.cookieHeaderFor("https://evil.example.org/collect", "https://www.instagram.com/reel/abc/")
        assertNull(externalHeader)

        assertTrue(ProfileMediaExtractor.isInstagramLoginRequiredPayload("""{"message":"login_required","status":"fail"}"""))
        assertTrue(ProfileMediaExtractor.isInstagramLoginRequiredPayload("{}", "https://www.instagram.com/accounts/login/?next=/"))
        assertFalse(ProfileMediaExtractor.isInstagramLoginRequiredPayload("""{"status":"ok","reels_media":[]}""", "https://www.instagram.com/api/v1/feed/reels_media/"))
    }

    @Test
    fun instagramShortcodeConversionAndBounds() {
        // Base64 URL alphabet: 'B'=1, 'A'=0, 'C'=2 => "BAAAAB" = 1*64^5 + 1 = 1073741825
        assertEquals("1073741825", PublicLinkExtractor.instagramShortcodeToMediaId("BAAAAB"))
        assertEquals("68719476738", PublicLinkExtractor.instagramShortcodeToMediaId("BAAAAAC"))
        assertNull(PublicLinkExtractor.instagramShortcodeToMediaId("abc"))
        assertNull(PublicLinkExtractor.instagramShortcodeToMediaId("invalid!char"))
        assertNull(PublicLinkExtractor.instagramShortcodeToMediaId("TooLongShortcode123"))
    }
}
