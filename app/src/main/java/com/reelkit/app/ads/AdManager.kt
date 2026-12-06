package com.reelkit.app.ads

import android.app.Activity
import android.content.ContextWrapper
import com.reelkit.app.BuildConfig
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

@Composable
fun AdBannerSlot(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var online by remember(context) { mutableStateOf(AdManager.isOnline(context)) }
    val canRequestAds by ConsentManager.canRequestAds.collectAsStateWithLifecycle()
    var failedAttempts by remember { mutableIntStateOf(0) }
    var bannerVisible by remember { mutableStateOf(false) }
    var adViewRef by remember { mutableStateOf<AdView?>(null) }

    DisposableEffect(context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                online = true
                if (!bannerVisible) {
                    failedAttempts = 0
                    adViewRef?.post { adViewRef?.loadAd(AdRequest.Builder().build()) }
                }
            }

            override fun onLost(network: Network) {
                online = AdManager.isOnline(context)
            }
        }
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        runCatching { cm?.registerNetworkCallback(req, callback) }
        onDispose { runCatching { cm?.unregisterNetworkCallback(callback) } }
    }

    LaunchedEffect(failedAttempts, online, canRequestAds) {
        if (online && canRequestAds && !bannerVisible && failedAttempts in 1..3) {
            val backoffMs = when (failedAttempts) {
                1 -> 5_000L
                2 -> 15_000L
                else -> 30_000L
            }
            delay(backoffMs)
            if (AdManager.isOnline(context)) {
                adViewRef?.loadAd(AdRequest.Builder().build())
            }
        }
    }

    DisposableEffect(owner, adViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> adViewRef?.resume()
                Lifecycle.Event.ON_PAUSE -> adViewRef?.pause()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    if (online && canRequestAds) {
        BoxWithConstraints(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val widthDp = maxWidth.value.toInt().coerceIn(280, 720)
            val adaptiveSize = remember(context, widthDp) {
                AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, widthDp)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (bannerVisible) adaptiveSize.height.dp else 0.dp),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    modifier = Modifier.wrapContentWidth(),
                    factory = { viewContext ->
                        AdView(viewContext).apply {
                            setAdSize(adaptiveSize)
                            adUnitId = AdConfig.BANNER
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            )
                            adListener = object : AdListener() {
                                override fun onAdLoaded() {
                                    failedAttempts = 0
                                    bannerVisible = true
                                    Log.d("ReelKitAds", "Banner loaded (${adaptiveSize.width}x${adaptiveSize.height})")
                                }

                                override fun onAdFailedToLoad(error: LoadAdError) {
                                    bannerVisible = false
                                    failedAttempts++
                                    Log.w("ReelKitAds", "Banner failed (#$failedAttempts): ${error.message}")
                                }
                            }
                            adViewRef = this
                            loadAd(AdRequest.Builder().build())
                        }
                    },
                    onRelease = { view ->
                        if (adViewRef === view) adViewRef = null
                        view.destroy()
                    },
                )
            }
        }
    }
}

fun Context.findActivity(): Activity? {
    var current: Context = this
    val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Context, Boolean>())
    repeat(20) {
        if (current is Activity) return current as Activity
        if (!seen.add(current)) return null
        current = (current as? ContextWrapper)?.baseContext ?: return null
    }
    return null
}

object AdManager {
    private const val TAG = "ReelKitAds"
    const val MAX_INTERSTITIALS_PER_SESSION = 15
    val FIRST_LAUNCH_GRACE_MS: Long get() = AdConfig.FIRST_LAUNCH_GRACE_MS
    internal val sessionStartMs: Long = System.currentTimeMillis()
    @Volatile internal var sessionShownCount: Int = 0
    @Volatile private var preloadedInterstitial: InterstitialAd? = null
    @Volatile private var loadingInterstitial = false
    @Volatile private var showingInterstitial = false
    @Volatile internal var lastDismissedAtMs: Long = 0L
    @Volatile private var interstitialRetryCount = 0
    @Volatile private var preloadedRewarded: RewardedAd? = null
    @Volatile private var loadingRewarded = false

    fun shouldShowInterstitial(
        nowMs: Long,
        lastShownMs: Long,
        cooldownMs: Long = AdConfig.INTERSTITIAL_COOLDOWN_MS,
        hasLoadedAd: Boolean,
        isOnline: Boolean,
        sessionShownCount: Int = 0,
        maxPerSession: Int = MAX_INTERSTITIALS_PER_SESSION,
        sessionStartMs: Long = Long.MIN_VALUE,
        gracePeriodMs: Long = AdConfig.FIRST_LAUNCH_GRACE_MS,
    ): Boolean {
        if (!isOnline || !hasLoadedAd) return false
        if (sessionShownCount >= maxPerSession) return false
        if (sessionStartMs != Long.MIN_VALUE && nowMs - sessionStartMs < gracePeriodMs) return false
        return lastShownMs <= 0L || nowMs - lastShownMs >= cooldownMs
    }

    fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun preloadInterstitial(context: Context) {
        val appContext = context.applicationContext
        if (!ConsentManager.canRequestAds.value || preloadedInterstitial != null || loadingInterstitial || !isOnline(appContext)) return
        loadingInterstitial = true
        CoroutineScope(Dispatchers.Main.immediate).launch {
            InterstitialAd.load(
                appContext,
                AdConfig.INTERSTITIAL,
                AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        loadingInterstitial = false
                        preloadedInterstitial = ad
                        interstitialRetryCount = 0
                        Log.d(TAG, "Interstitial preloaded")
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        loadingInterstitial = false
                        preloadedInterstitial = null
                        Log.w(TAG, "Interstitial preload failed: ${error.message}")
                        if (interstitialRetryCount < 2 && isOnline(appContext)) {
                            val retry = ++interstitialRetryCount
                            CoroutineScope(Dispatchers.Main.immediate).launch {
                                delay(if (retry == 1) 5_000L else 15_000L)
                                preloadInterstitial(appContext)
                            }
                        }
                    }
                },
            )
        }
    }

    fun preloadRewarded(context: Context) {
        val appContext = context.applicationContext
        if (!ConsentManager.canRequestAds.value || preloadedRewarded != null || loadingRewarded || !isOnline(appContext)) return
        loadingRewarded = true
        CoroutineScope(Dispatchers.Main.immediate).launch {
            RewardedAd.load(
                appContext,
                AdConfig.REWARDED,
                AdRequest.Builder().build(),
                object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        loadingRewarded = false
                        preloadedRewarded = ad
                        Log.d(TAG, "Rewarded ad preloaded")
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        loadingRewarded = false
                        preloadedRewarded = null
                        Log.w(TAG, "Rewarded preload failed: ${error.message}")
                    }
                },
            )
        }
    }

    suspend fun showInterstitialBeforeAction(context: Context, action: () -> Unit) {
        maybeShowInterstitial(context)
        action()
    }

    suspend fun maybeShowInterstitial(context: Context): Boolean = context.findActivity()?.let { maybeShowInterstitial(it) } ?: false

    suspend fun maybeShowInterstitial(activity: Activity): Boolean = withContext(Dispatchers.Main.immediate) {
        if (showingInterstitial || !ConsentManager.canRequestAds.value || activity.isFinishing || activity.isDestroyed) return@withContext false
        val app = activity.application as? ReelKitApplication ?: return@withContext false
        val online = isOnline(activity)
        val now = System.currentTimeMillis()
        val storedLastShown = app.container.preferences.preferences.first().lastInterstitialTimestampMs
        val lastShown = maxOf(lastDismissedAtMs, if (BuildConfig.DEBUG) (storedLastShown.takeIf { it >= sessionStartMs } ?: 0L) else storedLastShown)
        if (!shouldShowInterstitial(
                nowMs = now,
                lastShownMs = lastShown,
                cooldownMs = AdConfig.INTERSTITIAL_COOLDOWN_MS,
                hasLoadedAd = true,
                isOnline = online,
                sessionShownCount = sessionShownCount,
                maxPerSession = MAX_INTERSTITIALS_PER_SESSION,
                sessionStartMs = sessionStartMs,
                gracePeriodMs = FIRST_LAUNCH_GRACE_MS,
            )
        ) {
            if (preloadedInterstitial == null && online) preloadInterstitial(activity)
            return@withContext false
        }
        if (preloadedInterstitial == null) {
            preloadInterstitial(activity)
            val deadline = android.os.SystemClock.elapsedRealtime() + 2_500L
            while (preloadedInterstitial == null && loadingInterstitial && !activity.isFinishing && !activity.isDestroyed && android.os.SystemClock.elapsedRealtime() < deadline) delay(100L)
        }
        if (showingInterstitial || activity.isFinishing || activity.isDestroyed) return@withContext false
        val ad = preloadedInterstitial ?: return@withContext false
        preloadedInterstitial = null
        showingInterstitial = true
        suspendCancellableCoroutine { continuation ->
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            var showed = false
            val watchdog = Runnable {
                if (!showed && continuation.isActive) {
                    showingInterstitial = false
                    Log.w(TAG, "Interstitial show timed out before callback; continuing action")
                    preloadInterstitial(activity)
                    continuation.resume(false)
                }
            }
            val lifecycleOwner = activity as? androidx.lifecycle.LifecycleOwner
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY && continuation.isActive) {
                    showingInterstitial = false
                    handler.removeCallbacks(watchdog)
                    continuation.resume(false)
                }
            }
            lifecycleOwner?.lifecycle?.addObserver(observer)
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    showed = true
                    handler.removeCallbacks(watchdog)
                    sessionShownCount++

                }

                override fun onAdDismissedFullScreenContent() {
                    showingInterstitial = false
                    val dismissedAt = System.currentTimeMillis()
                    lastDismissedAtMs = dismissedAt
                    CoroutineScope(Dispatchers.IO).launch { app.container.preferences.setLastInterstitialTimestamp(dismissedAt) }
                    handler.removeCallbacks(watchdog)
                    lifecycleOwner?.lifecycle?.removeObserver(observer)
                    preloadInterstitial(activity)
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onAdFailedToShowFullScreenContent(error: AdError) {
                    showingInterstitial = false
                    handler.removeCallbacks(watchdog)
                    lifecycleOwner?.lifecycle?.removeObserver(observer)
                    preloadInterstitial(activity)
                    if (continuation.isActive) continuation.resume(false)
                }
            }
            continuation.invokeOnCancellation {
                showingInterstitial = false
                handler.removeCallbacks(watchdog)
                lifecycleOwner?.lifecycle?.removeObserver(observer)
                ad.fullScreenContentCallback = null
            }
            handler.postDelayed(watchdog, 5_000L)
            try { ad.show(activity) } catch (_: Exception) {
                showingInterstitial = false
                handler.removeCallbacks(watchdog)
                lifecycleOwner?.lifecycle?.removeObserver(observer)
                if (continuation.isActive) continuation.resume(false)
            }
        }
    }

    fun showRewardedAd(
        activity: Activity,
        onReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit,
    ) {
        if (!ConsentManager.canRequestAds.value || activity.isFinishing || activity.isDestroyed || !isOnline(activity)) {
            onUnavailable()
            return
        }
        val cached = preloadedRewarded
        if (cached != null) {
            preloadedRewarded = null
            presentRewarded(activity, cached, onReward, onDismissedWithoutReward, onUnavailable)
            return
        }
        RewardedAd.load(
            activity,
            AdConfig.REWARDED,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    if (activity.isFinishing || activity.isDestroyed) {
                        preloadedRewarded = ad
                        return
                    }
                    presentRewarded(activity, ad, onReward, onDismissedWithoutReward, onUnavailable)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    Log.w(TAG, "Rewarded load failed: ${error.message}")
                    onUnavailable()
                }
            },
        )
    }

    private fun presentRewarded(
        activity: Activity,
        ad: RewardedAd,
        onReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit,
    ) {
        var rewardEarned = false
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                preloadRewarded(activity)
                if (!rewardEarned) onDismissedWithoutReward()
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                preloadRewarded(activity)
                onUnavailable()
            }
        }
        ad.show(activity) {
            rewardEarned = true
            onReward()
        }
    }
}
