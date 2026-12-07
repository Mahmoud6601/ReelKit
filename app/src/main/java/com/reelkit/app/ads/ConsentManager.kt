package com.reelkit.app.ads

import com.reelkit.app.BuildConfig
import android.app.Activity
import android.content.Context
import android.util.Log
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

internal fun canFallbackToAdsOnUmpError(
    isDebug: Boolean,
    bannerId: String,
    interstitialId: String,
    rewardedId: String,
    consentNotRequired: Boolean,
): Boolean = isDebug || consentNotRequired || listOf(bannerId, interstitialId, rewardedId).all {
    it.startsWith("ca-app-pub-3940256099942544/")
}

object ConsentManager {
    private const val TAG = "ReelKitAds"
    private val mobileAdsInitialized = AtomicBoolean(false)

    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds.asStateFlow()

    private val _privacyOptionsRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    fun gatherConsentAndInitializeAds(activity: Activity) {
        runCatching {
            val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
            val params = ConsentRequestParameters.Builder().build()

            // Initialize immediately when prior consent already permits ad requests.
            refreshAndInit(activity, consentInfo)

            consentInfo.requestConsentInfoUpdate(
                activity,
                params,
                {
                    runCatching {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                                runCatching {
                                    if (formError != null) {
                                        Log.w(TAG, "UMP consent form warning: ${formError.message}")
                                    }
                                    refreshAndInit(activity, consentInfo)
                                }.onFailure { handleConsentUnavailable(activity, it) }
                            }
                        }
                    }.onFailure { handleConsentUnavailable(activity, it) }
                },
                { requestError ->
                    runCatching {
                        Log.w(TAG, "UMP consent info update failed: ${requestError.message}")
                        refreshAndInit(activity, consentInfo)
                        if (canFallbackToAdsOnUmpError(
                                BuildConfig.DEBUG, AdConfig.BANNER, AdConfig.INTERSTITIAL, AdConfig.REWARDED,
                                consentInfo.consentStatus == ConsentInformation.ConsentStatus.NOT_REQUIRED,
                            )) {
                            _canRequestAds.value = true
                            initializeMobileAdsIfAllowed(activity.applicationContext)
                        }
                    }.onFailure { handleConsentUnavailable(activity, it) }
                },
            )
        }.onFailure { handleConsentUnavailable(activity, it) }
    }

    private fun handleConsentUnavailable(activity: Activity, error: Throwable) {
        Log.w(TAG, "UMP consent unavailable; evaluating ad fallback", error)
        runCatching {
            if (canFallbackToAdsOnUmpError(
                    BuildConfig.DEBUG, AdConfig.BANNER, AdConfig.INTERSTITIAL, AdConfig.REWARDED, false,
                )) {
                _canRequestAds.value = true
                initializeMobileAdsIfAllowed(activity.applicationContext)
            }
        }.onFailure { Log.w(TAG, "UMP ad fallback unavailable", it) }
    }

    fun showPrivacyOptionsForm(activity: Activity, onDismissed: (String?) -> Unit = {}) {
        fun notifyDismissed(message: String?) {
            runCatching { onDismissed(message) }
                .onFailure { Log.w(TAG, "UMP privacy options dismissal callback failed", it) }
        }
        runCatching {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                runCatching {
                    val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
                    refreshAndInit(activity, consentInfo)
                    notifyDismissed(formError?.message)
                }.onFailure {
                    Log.w(TAG, "UMP privacy options callback unavailable", it)
                    notifyDismissed(it.message)
                }
            }
        }.onFailure {
            Log.w(TAG, "UMP privacy options unavailable", it)
            notifyDismissed(it.message)
        }
    }

    private fun refreshAndInit(activity: Activity, consentInfo: ConsentInformation) {
        val allowed = consentInfo.canRequestAds()
        _canRequestAds.value = allowed
        _privacyOptionsRequired.value =
            consentInfo.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        if (allowed) {
            initializeMobileAdsIfAllowed(activity.applicationContext)
        }
    }

    private fun initializeMobileAdsIfAllowed(appContext: Context) {
        if (mobileAdsInitialized.compareAndSet(false, true)) {
            try {
                MobileAds.initialize(appContext) {
                    runCatching {
                        AdManager.preloadInterstitial(appContext)
                        AdManager.preloadRewarded(appContext)
                    }.onFailure { Log.w(TAG, "MobileAds preload unavailable", it) }
                }
            } catch (t: Throwable) {
                mobileAdsInitialized.set(false)
                Log.w(TAG, "MobileAds initialization failed", t)
            }
        }
    }
}
