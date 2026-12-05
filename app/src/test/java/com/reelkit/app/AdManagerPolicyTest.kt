package com.reelkit.app

import com.reelkit.app.ads.AdConfig
import com.reelkit.app.ads.AdManager
import org.junit.Assert.*
import org.junit.Test

class AdManagerPolicyTest {
    @Test fun serviceActionFrequencyUsesRequestedBounds() {
        assertEquals(30_000L, AdConfig.INTERSTITIAL_COOLDOWN_MS)
        assertEquals(5_000L, AdManager.FIRST_LAUNCH_GRACE_MS)
        assertEquals(25, AdManager.MAX_INTERSTITIALS_PER_SESSION)
    }

    @Test fun interstitialRespectsCooldownOnlineAndLoadedState() {
        val cooldown = AdConfig.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AdManager.shouldShowInterstitial(nowMs = 1_000L, lastShownMs = 0L, cooldownMs = cooldown, hasLoadedAd = true, isOnline = true))
        assertFalse(AdManager.shouldShowInterstitial(nowMs = 1_000L, lastShownMs = 0L, cooldownMs = cooldown, hasLoadedAd = false, isOnline = true))
        assertFalse(AdManager.shouldShowInterstitial(nowMs = 1_000L, lastShownMs = 0L, cooldownMs = cooldown, hasLoadedAd = true, isOnline = false))

        val last = 500_000L
        assertFalse(AdManager.shouldShowInterstitial(nowMs = last + cooldown - 1, lastShownMs = last, cooldownMs = cooldown, hasLoadedAd = true, isOnline = true))
        assertTrue(AdManager.shouldShowInterstitial(nowMs = last + cooldown, lastShownMs = last, cooldownMs = cooldown, hasLoadedAd = true, isOnline = true))
    }

    @Test fun interstitialEnforcesSessionCapAndFirstLaunchGracePeriod() {
        val cooldown = AdConfig.INTERSTITIAL_COOLDOWN_MS
        val start = 1_000_000L
        assertFalse(
            AdManager.shouldShowInterstitial(
                nowMs = start + AdManager.FIRST_LAUNCH_GRACE_MS - 1L,
                lastShownMs = 0L,
                cooldownMs = cooldown,
                hasLoadedAd = true,
                isOnline = true,
                sessionStartMs = start,
            ),
        )
        assertTrue(
            AdManager.shouldShowInterstitial(
                nowMs = start + AdManager.FIRST_LAUNCH_GRACE_MS,
                lastShownMs = 0L,
                cooldownMs = cooldown,
                hasLoadedAd = true,
                isOnline = true,
                sessionStartMs = start,
            ),
        )
        assertFalse(
            AdManager.shouldShowInterstitial(
                nowMs = start + AdManager.FIRST_LAUNCH_GRACE_MS,
                lastShownMs = 0L,
                cooldownMs = cooldown,
                hasLoadedAd = true,
                isOnline = true,
                sessionShownCount = AdManager.MAX_INTERSTITIALS_PER_SESSION,
                sessionStartMs = start,
            ),
        )
    }

    @Test fun debugBuildUsesGoogleTestAdUnits() {
        val testPrefix = "ca-app-pub-3940256099942544/"
        assertTrue(AdConfig.BANNER.startsWith(testPrefix))
        assertTrue(AdConfig.INTERSTITIAL.startsWith(testPrefix))
        assertTrue(AdConfig.REWARDED.startsWith(testPrefix))
    }
}
