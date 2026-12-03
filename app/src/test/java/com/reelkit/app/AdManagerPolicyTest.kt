package com.reelkit.app

import com.reelkit.app.ads.AdConfig
import com.reelkit.app.ads.AdManager
import org.junit.Assert.*
import org.junit.Test

class AdManagerPolicyTest {
    @Test fun interstitialRespectsCooldownOnlineAndLoadedState() {
        val cooldown = AdConfig.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AdManager.shouldShowInterstitial(nowMs = 1_000L, lastShownMs = 0L, cooldownMs = cooldown, hasLoadedAd = true, isOnline = true))
        assertFalse(AdManager.shouldShowInterstitial(nowMs = 1_000L, lastShownMs = 0L, cooldownMs = cooldown, hasLoadedAd = false, isOnline = true))
        assertFalse(AdManager.shouldShowInterstitial(nowMs = 1_000L, lastShownMs = 0L, cooldownMs = cooldown, hasLoadedAd = true, isOnline = false))

        val last = 500_000L
        assertFalse(AdManager.shouldShowInterstitial(nowMs = last + cooldown - 1, lastShownMs = last, cooldownMs = cooldown, hasLoadedAd = true, isOnline = true))
        assertTrue(AdManager.shouldShowInterstitial(nowMs = last + cooldown, lastShownMs = last, cooldownMs = cooldown, hasLoadedAd = true, isOnline = true))
    }
}
