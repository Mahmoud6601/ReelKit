package com.reelkit.app

import com.reelkit.app.links.InstagramSessionStore
import com.reelkit.app.links.ProfileMediaExtractor
import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass13MuseAuditHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun instagramSessionStoreEncryptsPersistsRecoversFromCorruptionAndSurvivesClear() {
        val filesDir = tempFolder.newFolder("files")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sampleCookies = "csrftoken=csrf_tok_1; ds_user_id=25025320; sessionid=25025320%3AvalidSession%3A17"

        // Empty or deleted sessionid must never be persisted
        assertFalse(InstagramSessionStore.save("csrftoken=abc; sessionid=deleted", filesDir) { key })
        assertNull(InstagramSessionStore.read(filesDir) { key })

        // Valid cookies persist encrypted on disk with .nomedia
        assertTrue(InstagramSessionStore.save(sampleCookies, filesDir) { key })
        val encryptedFile = File(filesDir, "auth/ig_session.enc")
        assertTrue(encryptedFile.isFile)
        assertTrue(File(filesDir, "auth/.nomedia").isFile)
        val ciphertext = encryptedFile.readText(Charsets.UTF_8)
        assertFalse("Session cookie must not be stored in plaintext", ciphertext.contains("validSession"))
        assertTrue(ciphertext.startsWith("enc1:"))
        assertEquals(sampleCookies, InstagramSessionStore.read(filesDir) { key })

        // Corrupted file recovers cleanly by returning null and removing damaged store file
        encryptedFile.writeText("enc1:corrupted_invalid_base64", Charsets.UTF_8)
        assertNull(InstagramSessionStore.read(filesDir) { key })
        assertFalse(encryptedFile.exists())

        // Re-save then clear removes file cleanly
        assertTrue(InstagramSessionStore.save(sampleCookies, filesDir) { key })
        InstagramSessionStore.clear(filesDir)
        assertFalse(encryptedFile.exists())
        assertNull(InstagramSessionStore.read(filesDir) { key })

        // Persistence failure (e.g., unwritable directory) must propagate false instead of claiming success
        val blockedBaseDir = tempFolder.newFolder("blocked_files")
        File(blockedBaseDir, "auth").writeText("blocker")
        assertFalse(InstagramSessionStore.save(sampleCookies, blockedBaseDir) { key })
        assertNull(InstagramSessionStore.read(blockedBaseDir) { key })
    }

    @Test
    fun transientFailuresAreDistinguishedFromAuthRejectionsForRetry() {
        assertEquals(
            ProfileMediaExtractor.SessionVerificationResult.VERIFIED,
            ProfileMediaExtractor.classifyInstagramSessionProbeResult(
                200,
                """{"status":"ok","tray":[]}""",
                "https://www.instagram.com/api/v1/feed/reels_tray/",
            ),
        )
        assertEquals(
            ProfileMediaExtractor.SessionVerificationResult.REJECTED_AUTH,
            ProfileMediaExtractor.classifyInstagramSessionProbeResult(
                401,
                """{"message":"login_required","status":"fail"}""",
                "https://www.instagram.com/api/v1/feed/reels_tray/",
            ),
        )
        assertEquals(
            ProfileMediaExtractor.SessionVerificationResult.TRANSIENT_FAILURE,
            ProfileMediaExtractor.classifyInstagramSessionProbeResult(
                503,
                """{"message":"Please wait a few minutes before you try again."}""",
                "https://www.instagram.com/api/v1/feed/reels_tray/",
            ),
        )
    }

    @Test
    fun pendingAuthRouteGuardBlocksMidChallengeAndAllowsPostAuthLanding() {
        for (pendingUrl in listOf(
            null,
            "",
            "http://www.instagram.com/",
            "https://www.instagram.com/challenge/123456/",
            "https://www.instagram.com/checkpoint/rm?next=%2F",
            "https://www.instagram.com/accounts/login/",
            "https://www.instagram.com/accounts/login/two_factor?next=%2F",
            "https://www.instagram.com/?__coig_challenged=1",
            "https://m.facebook.com/login.php",
        )) {
            assertTrue("Expected pending auth route: $pendingUrl", ProfileMediaExtractor.isPendingInstagramAuthRoute(pendingUrl))
        }

        for (readyUrl in listOf(
            "https://www.instagram.com/",
            "https://www.instagram.com/?variant=home",
            "https://www.instagram.com/accounts/onetap/?next=%2F",
            "https://www.instagram.com/instagram/",
        )) {
            assertFalse("Expected post-auth settled route: $readyUrl", ProfileMediaExtractor.isPendingInstagramAuthRoute(readyUrl))
        }
    }

    @Test
    fun verifiedApiSessionResponseRejectsCheckpointAndLoginRequired() {
        assertTrue(
            ProfileMediaExtractor.isVerifiedInstagramApiSessionResponse(
                200,
                """{"tray":[],"story_ranking_token":"abc","status":"ok"}""",
                "https://www.instagram.com/api/v1/feed/reels_tray/",
            ),
        )
        assertTrue(
            ProfileMediaExtractor.isVerifiedInstagramApiSessionResponse(
                200,
                """{"user":{"pk":"25025320","username":"instagram"},"status":"ok"}""",
                "https://i.instagram.com/api/v1/users/25025320/info/",
            ),
        )

        assertFalse(
            ProfileMediaExtractor.isVerifiedInstagramApiSessionResponse(
                401,
                """{"message":"login_required","status":"fail"}""",
                "https://www.instagram.com/api/v1/feed/reels_tray/",
            ),
        )
        assertFalse(
            ProfileMediaExtractor.isVerifiedInstagramApiSessionResponse(
                200,
                """{"message":"checkpoint_required","require_login":true,"status":"fail"}""",
                "https://www.instagram.com/api/v1/feed/reels_tray/",
            ),
        )
        assertFalse(
            ProfileMediaExtractor.isVerifiedInstagramApiSessionResponse(
                200,
                """{"status":"ok"}""",
                "https://www.instagram.com/accounts/login/?next=/api/v1/feed/reels_tray/",
            ),
        )
        assertFalse(
            ProfileMediaExtractor.isVerifiedInstagramApiSessionResponse(
                200,
                "<html><body>Login required</body></html>",
                "https://www.instagram.com/",
            ),
        )
    }

    @Test
    fun safeLoginSubresourcePolicyPermitsRegionalRecaptchaAndBlocksYoutubeAndPrivateIps() {
        for (allowed in listOf(
            "about:blank",
            "blob:https://www.instagram.com/1234-5678",
            "data:image/png;base64,AAAA",
            "https://www.google.com.eg/recaptcha/enterprise/anchor?k=123",
            "https://lh3.googleusercontent.com/avatar.png",
            "https://www.instagram.com/graphql/query/?variables={\"id\":\"1\"}|v2",
        )) {
            assertTrue("Expected allowed subresource: $allowed", ProfileMediaExtractor.isSafeInstagramLoginSubresourceUrl(allowed))
        }

        for (blocked in listOf(
            "",
            "http://www.instagram.com/script.js",
            "https://www.youtube.com/embed/abc",
            "https://i.ytimg.com/vi/abc/hqdefault.jpg",
            "https://127.0.0.1/collect",
            "https://192.168.1.1/collect",
        )) {
            assertFalse("Expected blocked subresource: $blocked", ProfileMediaExtractor.isSafeInstagramLoginSubresourceUrl(blocked))
        }
    }
}
