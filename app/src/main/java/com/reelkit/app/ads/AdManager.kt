package com.reelkit.app.ads

import android.app.Activity
import android.content.ContextWrapper
import com.reelkit.app.BuildConfig
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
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
import kotlinx.coroutines.SupervisorJob
import java.util.concurrent.atomic.AtomicBoolean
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
                    runCatching {
                        adViewRef?.post {
                            runCatching { adViewRef?.loadAd(AdRequest.Builder().build()) }
                        }
                    }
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
                runCatching { adViewRef?.loadAd(AdRequest.Builder().build()) }
            }
        }
    }

    DisposableEffect(owner, adViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> runCatching { adViewRef?.resume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { adViewRef?.pause() }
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
                runCatching { AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, widthDp) }
                    .getOrDefault(AdSize.BANNER)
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
                        val container = FrameLayout(viewContext)
                        var created: AdView? = null
                        runCatching {
                            val view = AdView(viewContext)
                            created = view
                            view.apply {
                                setAdSize(adaptiveSize)
                                adUnitId = AdConfig.BANNER
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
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
                            }
                            container.addView(view, FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                            ))
                            adViewRef = view
                            view.loadAd(AdRequest.Builder().build())
                        }.onFailure {
                            Log.w("ReelKitAds", "Banner AdView unavailable", it)
                            adViewRef = null
                            bannerVisible = false
                            runCatching { created?.destroy() }
                            runCatching { container.removeAllViews() }
                        }
                        container
                    },
                    onRelease = { container ->
                        val views = (0 until container.childCount).mapNotNull { container.getChildAt(it) as? AdView }
                        views.forEach { view ->
                            if (adViewRef === view) adViewRef = null
                            runCatching { view.destroy() }
                        }
                        runCatching { container.removeAllViews() }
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

internal class TimedActionGate(
    private val staleTimeoutMs: Long = 90_000L,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var nextToken = 0L
    private var heldToken: Long? = null
    private var acquiredAtMs = 0L

    init { require(staleTimeoutMs > 0L) }

    @Synchronized
    fun tryAcquire(): Long? {
        val now = clock()
        if (heldToken != null && now - acquiredAtMs < staleTimeoutMs) return null
        return (++nextToken).also {
            heldToken = it
            acquiredAtMs = now
        }
    }

    @Synchronized
    fun release(token: Long) {
        if (heldToken == token) heldToken = null
    }
}

private class AdPresentationWatchdog(
    activity: Activity,
    private val enforceMaxHold: Boolean = true,
    private val onUnavailable: () -> Unit,
    private val onFinished: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val owner = activity as? androidx.lifecycle.LifecycleOwner
    private val stopped = AtomicBoolean(false)
    var showed = false
        private set
    private var paused = false
    private val preShowTimeout = Runnable { if (!stopped.get() && !showed) onUnavailable() }
    private val resumeTimeout = Runnable { if (!stopped.get()) onFinished() }
    private val maxHoldTimeout = Runnable { if (!stopped.get()) onFinished() }
    private val observer = LifecycleEventObserver { _, event ->
        if (!stopped.get()) {
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    paused = true
                    handler.removeCallbacks(resumeTimeout)
                }
                Lifecycle.Event.ON_RESUME -> if (paused) {
                    handler.removeCallbacks(resumeTimeout)
                    handler.postDelayed(resumeTimeout, 1_500L)
                }
                Lifecycle.Event.ON_DESTROY -> onFinished()
                else -> Unit
            }
        }
    }

    fun start() {
        if (stopped.get()) return
        handler.postDelayed(preShowTimeout, 5_000L)
        if (enforceMaxHold) handler.postDelayed(maxHoldTimeout, 90_000L)
        owner?.lifecycle?.addObserver(observer)
    }

    fun markShown() {
        if (stopped.get()) return
        showed = true
        handler.removeCallbacks(preShowTimeout)
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        handler.removeCallbacks(preShowTimeout)
        handler.removeCallbacks(resumeTimeout)
        handler.removeCallbacks(maxHoldTimeout)
        if (Looper.myLooper() == Looper.getMainLooper()) owner?.lifecycle?.removeObserver(observer)
        else handler.post { owner?.lifecycle?.removeObserver(observer) }
    }
}

object AdManager {
    private const val TAG = "ReelKitAds"
    const val MAX_INTERSTITIALS_PER_SESSION = 15
    val FIRST_LAUNCH_GRACE_MS: Long get() = AdConfig.FIRST_LAUNCH_GRACE_MS
    internal val sessionStartMs: Long = System.currentTimeMillis()
    @Volatile internal var sessionShownCount: Int = 0
    @Volatile private var preloadedInterstitial: InterstitialAd? = null
    @Volatile private var loadingInterstitial = false
    internal val showingInterstitial = AtomicBoolean(false)
    private val actionGate = TimedActionGate()
    private val mainScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val ioScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    @Volatile internal var lastDismissedAtMs: Long = 0L
    @Volatile private var interstitialRetryCount = 0
    @Volatile private var preloadedRewarded: RewardedAd? = null
    @Volatile private var loadingRewarded = false
    internal val showingRewarded = AtomicBoolean(false)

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
        mainScope.launch {
            runCatching {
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
                                mainScope.launch {
                                    delay(if (retry == 1) 5_000L else 15_000L)
                                    preloadInterstitial(appContext)
                                }
                            }
                        }
                    },
                )
            }.onFailure {
                loadingInterstitial = false
                preloadedInterstitial = null
                Log.w(TAG, "Interstitial preload unavailable", it)
            }
        }
    }

    fun preloadRewarded(context: Context) {
        val appContext = context.applicationContext
        if (!ConsentManager.canRequestAds.value || preloadedRewarded != null || loadingRewarded || !isOnline(appContext)) return
        loadingRewarded = true
        mainScope.launch {
            val handler = Handler(Looper.getMainLooper())
            val loadFinished = AtomicBoolean(false)
            val timeout = Runnable {
                if (loadFinished.compareAndSet(false, true)) loadingRewarded = false
            }
            handler.postDelayed(timeout, 8_000L)
            runCatching {
                RewardedAd.load(
                    appContext,
                    AdConfig.REWARDED,
                    AdRequest.Builder().build(),
                    object : RewardedAdLoadCallback() {
                        override fun onAdLoaded(ad: RewardedAd) {
                            if (!loadFinished.compareAndSet(false, true)) return
                            handler.removeCallbacks(timeout)
                            loadingRewarded = false
                            preloadedRewarded = ad
                            Log.d(TAG, "Rewarded ad preloaded")
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            if (!loadFinished.compareAndSet(false, true)) return
                            handler.removeCallbacks(timeout)
                            loadingRewarded = false
                            preloadedRewarded = null
                            Log.w(TAG, "Rewarded preload failed: ${error.message}")
                        }
                    },
                )
            }.onFailure {
                if (loadFinished.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeout)
                    loadingRewarded = false
                    preloadedRewarded = null
                    Log.w(TAG, "Rewarded preload unavailable", it)
                }
            }
        }
    }

    suspend fun showInterstitialBeforeAction(context: Context, action: () -> Unit) {
        val token = actionGate.tryAcquire() ?: return
        try {
            maybeShowInterstitial(context)
            action()
        } finally {
            actionGate.release(token)
        }
    }

    suspend fun maybeShowInterstitial(context: Context): Boolean = context.findActivity()?.let { maybeShowInterstitial(it) } ?: false

    suspend fun maybeShowInterstitial(activity: Activity): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!showingInterstitial.compareAndSet(false, true)) return@withContext false
        var handedToCallback = false
        try {
            if (!ConsentManager.canRequestAds.value || activity.isFinishing || activity.isDestroyed) return@withContext false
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
            val ad = preloadedInterstitial ?: run {
                if (online) preloadInterstitial(activity)
                return@withContext false
            }
            if (activity.isFinishing || activity.isDestroyed) return@withContext false
            preloadedInterstitial = null
            suspendCancellableCoroutine { continuation ->
                val released = AtomicBoolean(false)
                lateinit var watchdog: AdPresentationWatchdog
                fun release(): Boolean {
                    // A late callback from an expired ad must not unlock a newer ad.
                    if (!released.compareAndSet(false, true)) return false
                    showingInterstitial.set(false)
                    watchdog.stop()
                    mainScope.launch {
                        runCatching { ad.fullScreenContentCallback = null }
                    }
                    return true
                }
                fun finish(wasShown: Boolean) {
                    if (!release()) return
                    if (wasShown) {
                        val dismissedAt = System.currentTimeMillis()
                        lastDismissedAtMs = dismissedAt
                        ioScope.launch { app.container.preferences.setLastInterstitialTimestamp(dismissedAt) }
                    }
                    runCatching { preloadInterstitial(activity.applicationContext) }
                    if (continuation.isActive) continuation.resume(wasShown)
                }
                watchdog = AdPresentationWatchdog(
                    activity = activity,
                    onUnavailable = { finish(false) },
                    onFinished = { finish(watchdog.showed) },
                )
                runCatching {
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdShowedFullScreenContent() {
                            if (released.get() || watchdog.showed) return
                            watchdog.markShown()
                            sessionShownCount++
                        }

                        override fun onAdDismissedFullScreenContent() {
                            finish(true)
                        }

                        override fun onAdFailedToShowFullScreenContent(error: AdError) {
                            finish(false)
                        }
                    }
                    continuation.invokeOnCancellation { release() }
                    if (continuation.isActive) {
                        handedToCallback = true
                        watchdog.start()
                        if (!released.get()) ad.show(activity)
                    }
                }.onFailure {
                    Log.w(TAG, "Interstitial show unavailable", it)
                    finish(false)
                }
            }
        } finally {
            if (!handedToCallback) showingInterstitial.set(false)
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
        if (!showingRewarded.compareAndSet(false, true)) {
            onUnavailable()
            return
        }
        mainScope.launch {
            val handler = Handler(Looper.getMainLooper())
            val loadFinished = AtomicBoolean(false)
            val finished = AtomicBoolean(false)
            lateinit var timeout: Runnable
            fun finishUnavailable() {
                if (!finished.compareAndSet(false, true)) return
                showingRewarded.set(false)
                onUnavailable()
            }
            timeout = Runnable {
                if (loadFinished.compareAndSet(false, true)) finishUnavailable()
            }
            fun present(ad: RewardedAd) {
                handler.removeCallbacks(timeout)
                if (activity.isFinishing || activity.isDestroyed) {
                    finishUnavailable()
                    return
                }
                presentRewarded(activity, ad, onReward, onDismissedWithoutReward, onUnavailable) {
                    // Only this request may release its guard; expired load callbacks are ignored.
                    if (finished.compareAndSet(false, true)) showingRewarded.set(false)
                }
            }
            if (activity.isFinishing || activity.isDestroyed || !ConsentManager.canRequestAds.value) {
                finishUnavailable()
                return@launch
            }
            val cached = preloadedRewarded
            if (cached != null) {
                preloadedRewarded = null
                loadFinished.set(true)
                present(cached)
                return@launch
            }
            handler.postDelayed(timeout, 8_000L)
            runCatching {
                RewardedAd.load(
                    activity.applicationContext,
                    AdConfig.REWARDED,
                    AdRequest.Builder().build(),
                    object : RewardedAdLoadCallback() {
                        override fun onAdLoaded(ad: RewardedAd) {
                            if (!loadFinished.compareAndSet(false, true)) return
                            present(ad)
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            if (!loadFinished.compareAndSet(false, true)) return
                            handler.removeCallbacks(timeout)
                            Log.w(TAG, "Rewarded load failed: ${error.message}")
                            finishUnavailable()
                        }
                    },
                )
            }.onFailure {
                if (loadFinished.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeout)
                    Log.w(TAG, "Rewarded load unavailable", it)
                    finishUnavailable()
                }
            }
        }
    }

    private fun presentRewarded(
        activity: Activity,
        ad: RewardedAd,
        onReward: () -> Unit,
        onDismissedWithoutReward: () -> Unit,
        onUnavailable: () -> Unit,
        onPresentationClosed: () -> Unit,
    ) {
        val released = AtomicBoolean(false)
        val callbackDelivered = AtomicBoolean(false)
        lateinit var watchdog: AdPresentationWatchdog
        fun deliver(callback: () -> Unit) {
            if (callbackDelivered.compareAndSet(false, true)) callback()
        }
        fun finish(unavailable: Boolean) {
            if (!released.compareAndSet(false, true)) return
            watchdog.stop()
            runCatching { ad.fullScreenContentCallback = null }
            onPresentationClosed()
            runCatching { preloadRewarded(activity.applicationContext) }
            deliver(if (unavailable) onUnavailable else onDismissedWithoutReward)
        }
        watchdog = AdPresentationWatchdog(
            activity = activity,
            enforceMaxHold = false,
            onUnavailable = { finish(true) },
            onFinished = { finish(!watchdog.showed) },
        )
        runCatching {
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    if (!released.get()) watchdog.markShown()
                }

                override fun onAdDismissedFullScreenContent() {
                    finish(false)
                }

                override fun onAdFailedToShowFullScreenContent(error: AdError) {
                    finish(true)
                }
            }
            watchdog.start()
            if (!released.get()) {
                ad.show(activity) {
                    if (!released.get()) deliver(onReward)
                }
            }
        }.onFailure {
            Log.w(TAG, "Rewarded show unavailable", it)
            finish(true)
        }
    }
}
