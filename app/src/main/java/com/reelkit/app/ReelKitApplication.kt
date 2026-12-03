package com.reelkit.app

import android.app.Application
import com.google.android.gms.ads.MobileAds
import com.reelkit.app.di.AppContainer

class ReelKitApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        MobileAds.initialize(this)
    }
}
