package com.reelkit.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.reelkit.app.links.ProfileMediaExtractor
import com.reelkit.app.links.PublicLinkExtractor
import com.reelkit.app.tools.PitchPreservingSpeedAudioProcessor
import com.reelkit.app.tools.QuickEditEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = android.app.Application::class)
class Pass10FixesTest {

    @Test
    fun pitchPreservingSpeedProcessorTimeStretchesWithoutShiftingPitchAcrossResets() {
        for (speed in listOf(0.5f, 1.5f, 2.0f)) {
            val (audioProcessors, _) = QuickEditEngine.synchronizedSpeedEffects(speed)
            val processor = audioProcessors.single() as PitchPreservingSpeedAudioProcessor

            repeat(2) {
                val format = AudioProcessor.AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)
                processor.configure(format)
                processor.flush()
                assertTrue("Expected active Sonic processor for speed=$speed", processor.isActive)

                val delegate = processor.delegateForTesting()
                assertEquals(speed, ReflectionHelpers.getField<Float>(delegate, "speed"), 0f)
                assertEquals(1.0f, ReflectionHelpers.getField<Float>(delegate, "pitch"), 0f)

                val totalSamples = 22_050 // 0.5s of 220 Hz mono tone
                val inputBytes = ByteBuffer.allocateDirect(totalSamples * 2).order(ByteOrder.nativeOrder())
                for (i in 0 until totalSamples) {
                    val sample = (sin(2.0 * Math.PI * 220.0 * i / 44_100.0) * 18_000.0).toInt().toShort()
                    inputBytes.putShort(sample)
                }
                inputBytes.flip()

                var producedBytes = 0
                processor.queueInput(inputBytes)
                while (true) {
                    val out = processor.output
                    if (!out.hasRemaining()) break
                    producedBytes += out.remaining()
                    out.position(out.limit())
                }
                processor.queueEndOfStream()
                while (!processor.isEnded) {
                    val out = processor.output
                    if (!out.hasRemaining()) break
                    producedBytes += out.remaining()
                    out.position(out.limit())
                }

                val expectedBytes = (totalSamples * 2 / speed).toDouble()
                assertTrue(
                    "Unexpected stretched byte count=$producedBytes for speed=$speed (expected ~$expectedBytes)",
                    producedBytes in (expectedBytes * 0.85).toInt()..(expectedBytes * 1.15).toInt(),
                )

                // Verify reset() re-applies configured speed and natural 1.0f pitch instead of reverting to 1.0x speed.
                processor.reset()
                assertEquals(speed, ReflectionHelpers.getField<Float>(delegate, "speed"), 0f)
                assertEquals(1.0f, ReflectionHelpers.getField<Float>(delegate, "pitch"), 0f)
            }
        }
    }

    @Test
    fun threadsHdAvatarParserHandlesThreadsComAndHtmlEncodedAtEntity() {
        val html = """
            <html>
            <head>
              <link rel="canonical" href="https://www.threads.com/&#064;instagram" />
              <meta property="og:url" content="https://www.threads.com/&#064;instagram" />
              <meta property="og:image" content="https://scontent.cdninstagram.com/v/t51.82787-19/avatar_640.jpg?stp=dst-jpg_s640x640_tt6&amp;_nc_cat=105" />
            </head>
            <body>
              <script>{"hd_profile_pic_versions":[
                {"width":320,"height":320,"url":"https:\/\/scontent.cdninstagram.com\/v\/t51.82787-19\/avatar_320.jpg?stp=dst-jpg_s320x320_tt6"},
                {"width":1080,"height":1080,"url":"https:\/\/scontent.cdninstagram.com\/v\/t51.82787-19\/avatar_1080.jpg"}
              ]}</script>
            </body>
            </html>
        """.trimIndent()

        val extracted = ProfileMediaExtractor.parseThreadsHdAvatarIfMatching(html, "instagram")
        assertEquals("https://scontent.cdninstagram.com/v/t51.82787-19/avatar_1080.jpg", extracted)

        // Must reject when canonical handle belongs to a different user or login redirect
        assertNull(ProfileMediaExtractor.parseThreadsHdAvatarIfMatching(html, "someone_else"))
        val loginRedirectHtml = """<html><head><link rel="canonical" href="https://www.threads.com/login" /><meta property="og:image" content="https://scontent.cdninstagram.com/logo.jpg" /></head></html>"""
        assertNull(ProfileMediaExtractor.parseThreadsHdAvatarIfMatching(loginRedirectHtml, "instagram"))
    }

    @Test
    fun mobileUserInfoRequestAndAvatarResolutionRankingAvoidWebHeaderMismatch() {
        val anonReq = ProfileMediaExtractor.igMobileUserInfoRequest("25025320", null)
        assertEquals("567067343", anonReq.header("x-ig-app-id"))
        assertNull(anonReq.header("Sec-Fetch-Mode"))
        assertNull(anonReq.header("X-Requested-With"))
        assertNull(anonReq.header("Cookie"))
        assertTrue(anonReq.header("User-Agent").orEmpty().startsWith("Instagram "))

        val authReq = ProfileMediaExtractor.igMobileUserInfoRequest("25025320", "sessionid=xyz")
        assertEquals("sessionid=xyz", authReq.header("Cookie"))

        assertEquals(0, ProfileMediaExtractor.avatarResolutionRank(null))
        assertEquals(150, ProfileMediaExtractor.avatarResolutionRank("https://scontent.cdninstagram.com/pic.jpg?stp=dst-jpg_s150x150_tt6"))
        assertEquals(320, ProfileMediaExtractor.avatarResolutionRank("https://scontent.cdninstagram.com/pic.jpg?stp=dst-jpg_s320x320_tt6"))
        assertEquals(640, ProfileMediaExtractor.avatarResolutionRank("https://scontent.cdninstagram.com/pic.jpg?stp=dst-jpg_s640x640_tt6"))
        assertEquals(1080, ProfileMediaExtractor.avatarResolutionRank("https://scontent.cdninstagram.com/pic_original_1080.jpg"))
    }

    @Test
    fun instagramAuthHostAllowlistPermitsRecaptchaSubresourcesWithoutAllowingArbitraryNavigation() {
        for (navHost in listOf("www.instagram.com", "m.facebook.com", "auth.meta.com", "www.threads.com")) {
            assertTrue(navHost, ProfileMediaExtractor.isAllowedInstagramAuthNavigationHost(navHost))
            assertTrue(navHost, ProfileMediaExtractor.isAllowedInstagramAuthResourceHost(navHost))
        }
        for (recaptchaHost in listOf("www.google.com", "www.gstatic.com", "www.recaptcha.net", "connect.facebook.net", "fonts.googleapis.com")) {
            assertFalse("Main-frame navigation should not leave auth domains: $recaptchaHost", ProfileMediaExtractor.isAllowedInstagramAuthNavigationHost(recaptchaHost))
            assertTrue("Subframe/subresource must be allowed for reCAPTCHA Enterprise: $recaptchaHost", ProfileMediaExtractor.isAllowedInstagramAuthResourceHost(recaptchaHost))
        }
        for (blockedHost in listOf("www.youtube.com", "googlevideo.com", "evil-instagram.com", "phishing.example.org", null, "")) {
            assertFalse(blockedHost.orEmpty(), ProfileMediaExtractor.isAllowedInstagramAuthNavigationHost(blockedHost))
            assertFalse(blockedHost.orEmpty(), ProfileMediaExtractor.isAllowedInstagramAuthResourceHost(blockedHost))
        }
    }

    @Test
    fun cleanWebViewAuthUserAgentStripsWebViewMarkersWhilePreservingDeviceAndChromiumVersion() {
        val rawHonorWv = "Mozilla/5.0 (Linux; Android 17; AAP-AN00 Build/HONORAAP-AN00; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/134.0.6998.135 Mobile Safari/537.36"
        val cleaned = ProfileMediaExtractor.cleanWebViewAuthUserAgent(rawHonorWv)
        assertFalse(cleaned.contains("; wv", ignoreCase = true))
        assertFalse(cleaned.contains("Version/4.0"))
        assertTrue(cleaned.contains("AAP-AN00"))
        assertTrue(cleaned.contains("Chrome/134.0.6998.135"))
        assertEquals(PublicLinkExtractor.MOBILE_UA, ProfileMediaExtractor.cleanWebViewAuthUserAgent(null))
        assertEquals(PublicLinkExtractor.MOBILE_UA, ProfileMediaExtractor.cleanWebViewAuthUserAgent("  "))
    }
}
