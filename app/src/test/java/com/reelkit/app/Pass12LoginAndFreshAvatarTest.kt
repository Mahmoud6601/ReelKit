package com.reelkit.app

import com.reelkit.app.links.ProfileMediaExtractor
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
class Pass12LoginAndFreshAvatarTest {

    @Test
    fun loginUrlDropsAuthSwitcherAndResourceAllowlistIncludesMetaAndChallengeCdns() {
        assertEquals("https://www.instagram.com/accounts/login/", ProfileMediaExtractor.INSTAGRAM_WEB_LOGIN_URL)

        for (cdnHost in listOf(
            "instagramstatic-a.akamaihd.net",
            "scontent.xx.fbcdn.net",
            "static.xx.fbcdn.net",
            "challenges.cloudflare.com",
            "l.ig.me",
            "lookaside.fbsbx.com",
        )) {
            assertTrue("Expected allowed resource host: $cdnHost", ProfileMediaExtractor.isAllowedInstagramAuthResourceHost(cdnHost))
            assertFalse("Main-frame navigation must not leave core auth hosts: $cdnHost", ProfileMediaExtractor.isAllowedInstagramAuthNavigationHost(cdnHost))
        }

        for (blocked in listOf("www.youtube.com", "googlevideo.com", "evil-instagram.com")) {
            assertFalse(blocked, ProfileMediaExtractor.isAllowedInstagramAuthResourceHost(blocked))
            assertFalse(blocked, ProfileMediaExtractor.isAllowedInstagramAuthNavigationHost(blocked))
        }
    }

    @Test
    fun splashRedirectNeverResetsLoginAfterCredentialsAndCaptcha() {
        // After the user already saw/submitted the login form and solved a CAPTCHA, Meta navigates to `/`
        // while hydrating session state. Auto-redirecting `/` back to `/accounts/login/` must NEVER fire.
        assertFalse(
            ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(
                sawLoginForm = true,
                didPreLoginSplashRedirect = false,
                hasAuthInput = false,
                hasChallenge = false,
                hasSplashActionLink = true,
                currentUrl = "https://www.instagram.com/",
            ),
        )

        // While React root `/` is still hydrating without splash action links, never interrupt it.
        assertFalse(
            ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(
                sawLoginForm = false,
                didPreLoginSplashRedirect = false,
                hasAuthInput = false,
                hasChallenge = false,
                hasSplashActionLink = false,
                currentUrl = "https://www.instagram.com/",
            ),
        )

        // Never interrupt when an auth input or CAPTCHA challenge is present.
        assertFalse(
            ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(
                sawLoginForm = false,
                didPreLoginSplashRedirect = false,
                hasAuthInput = true,
                hasChallenge = false,
                hasSplashActionLink = true,
                currentUrl = "https://www.instagram.com/",
            ),
        )
        assertFalse(
            ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(
                sawLoginForm = false,
                didPreLoginSplashRedirect = false,
                hasAuthInput = false,
                hasChallenge = true,
                hasSplashActionLink = true,
                currentUrl = "https://www.instagram.com/",
            ),
        )

        // Initial unauthenticated splash with explicit "Log in" / "Open Instagram" action redirects at most once.
        assertTrue(
            ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(
                sawLoginForm = false,
                didPreLoginSplashRedirect = false,
                hasAuthInput = false,
                hasChallenge = false,
                hasSplashActionLink = true,
                currentUrl = "https://www.instagram.com/",
            ),
        )
        assertFalse(
            ProfileMediaExtractor.shouldAutoRedirectPreLoginSplash(
                sawLoginForm = false,
                didPreLoginSplashRedirect = true,
                hasAuthInput = false,
                hasChallenge = false,
                hasSplashActionLink = true,
                currentUrl = "https://www.instagram.com/",
            ),
        )
    }

    @Test
    fun staleThreadsOrCachedEmbedAvatarDoesNotOverwriteNewerLiveInstagramAvatar() {
        val liveUpdated640 = "https://scontent.cdninstagram.com/v/t51.2885-19/491112223_999_888_n.jpg?stp=dst-jpg_s640x640_tt6&_nc_ht=scontent.cdninstagram.com"
        val threadsStale1080 = "https://scontent.cdninstagram.com/v/t51.2885-19/350001112_111_222_n.jpg?_nc_ht=scontent.cdninstagram.com"
        val matchingEmbed1080 = "https://scontent-iad3-1.cdninstagram.com/v/t51.2885-19/491112223_999_888_n.jpg?oh=fresh"

        assertEquals("491112223_999_888_n", ProfileMediaExtractor.extractAvatarAssetId(liveUpdated640))
        assertEquals("350001112_111_222_n", ProfileMediaExtractor.extractAvatarAssetId(threadsStale1080))
        assertNull(ProfileMediaExtractor.extractAvatarAssetId("   "))

        assertFalse(
            "Different asset ID from Threads/embed must never overwrite live Instagram avatar",
            ProfileMediaExtractor.canAcceptSecondaryAvatarUpgrade(liveUpdated640, threadsStale1080),
        )
        assertTrue(
            "Same asset ID at higher resolution should upgrade safely",
            ProfileMediaExtractor.canAcceptSecondaryAvatarUpgrade(liveUpdated640, matchingEmbed1080),
        )
        assertTrue(
            "Secondary avatar is accepted when live extraction found no avatar",
            ProfileMediaExtractor.canAcceptSecondaryAvatarUpgrade(null, threadsStale1080),
        )
    }
}
