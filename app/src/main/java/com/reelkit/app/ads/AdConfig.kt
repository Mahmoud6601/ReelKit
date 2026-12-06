package com.reelkit.app.ads

import com.reelkit.app.BuildConfig

object AdConfig {
    val BANNER: String = BuildConfig.ADMOB_BANNER_ID
    val INTERSTITIAL: String = BuildConfig.ADMOB_INTERSTITIAL_ID
    val REWARDED: String = BuildConfig.ADMOB_REWARDED_ID
    val INTERSTITIAL_COOLDOWN_MS: Long = if (BuildConfig.DEBUG) 5_000L else 60_000L
    val FIRST_LAUNCH_GRACE_MS: Long = if (BuildConfig.DEBUG) 0L else 15_000L
}
