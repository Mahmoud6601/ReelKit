package com.reelkit.app

import android.app.Application
import com.google.android.gms.ads.MobileAds
import com.reelkit.app.ads.AdManager
import com.reelkit.app.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class ReelKitApplication : Application() {
    lateinit var container: AppContainer
        private set
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        cleanupStaleCache()
        MobileAds.initialize(this) {
            AdManager.preloadInterstitial(this)
            AdManager.preloadRewarded(this)
        }
    }

    private fun cleanupStaleCache() {
        appScope.launch {
            runCatching { File(cacheDir, "vault_play").deleteRecursively() }
            runCatching {
                cacheDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("vault_source_") || f.name.endsWith(".part")) f.deleteRecursively()
                }
            }
            val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
            runCatching {
                File(cacheDir, "share").listFiles()?.forEach { f ->
                    if (f.lastModified() < cutoff) f.deleteRecursively()
                }
            }
        }
    }
}
