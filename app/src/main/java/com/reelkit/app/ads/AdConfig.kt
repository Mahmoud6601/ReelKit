package com.reelkit.app.ads

import com.reelkit.app.BuildConfig

object AdConfig {
    val BANNER: String = BuildConfig.ADMOB_BANNER_ID
    val INTERSTITIAL: String = BuildConfig.ADMOB_INTERSTITIAL_ID
    val REWARDED: String = BuildConfig.ADMOB_REWARDED_ID
    const val INTERSTITIAL_COOLDOWN_MS = 180_000L
}
