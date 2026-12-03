package com.reelkit.app.ads

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.ViewGroup
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.reelkit.app.ReelKitApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

@Composable
fun AdBannerSlot(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            factory = { viewContext ->
                AdView(viewContext).apply {
                    setAdSize(AdSize.BANNER)
                    adUnitId = AdConfig.BANNER
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    loadAd(AdRequest.Builder().build())
                }
            },
            onRelease = { it.destroy() },
        )
    }
}

object AdManager {
    private fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun maybeShowInterstitial(activity: Activity): Boolean = withContext(Dispatchers.Main) {
        val app = activity.application as? ReelKitApplication ?: return@withContext false
        if (!isOnline(activity)) return@withContext false
        val now = System.currentTimeMillis()
        val lastShown = app.container.preferences.preferences.first().lastInterstitialTimestampMs
        if (now - lastShown < AdConfig.INTERSTITIAL_COOLDOWN_MS) return@withContext false
        suspendCancellableCoroutine<Boolean> { continuation ->
            InterstitialAd.load(activity, AdConfig.INTERSTITIAL, AdRequest.Builder().build(), object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdDismissedFullScreenContent() { if (continuation.isActive) continuation.resume(true) }
                        override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) { if (continuation.isActive) continuation.resume(false) }
                    }
                    CoroutineScope(Dispatchers.IO).launch { app.container.preferences.setLastInterstitialTimestamp(now) }
                    ad.show(activity)
                }
                override fun onAdFailedToLoad(error: LoadAdError) { if (continuation.isActive) continuation.resume(false) }
            })
        }
    }

    fun showRewardedAd(activity: Activity, onReward: () -> Unit, onFallback: () -> Unit) {
        if (!isOnline(activity)) { onFallback(); return }
        RewardedAd.load(activity, AdConfig.REWARDED, AdRequest.Builder().build(), object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                    override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) = onFallback()
                }
                ad.show(activity) { onReward() }
            }
            override fun onAdFailedToLoad(error: LoadAdError) = onFallback()
        })
    }
}
