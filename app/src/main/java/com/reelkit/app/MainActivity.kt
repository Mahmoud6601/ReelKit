package com.reelkit.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.ads.ConsentManager
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.ui.navigation.ReelKitApp
import com.reelkit.app.ui.theme.ReelKitTheme

class MainActivity : AppCompatActivity() {
    private var sharedIntent by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            sharedIntent = intent
        }
        ConsentManager.gatherConsentAndInitializeAds(this)
        val container = (application as ReelKitApplication).container
        setContent {
            val preferences = container.preferences.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences()).value
            ReelKitTheme(preferences.themeMode) {
                ReelKitApp(
                    container = container,
                    sharedIntent = sharedIntent,
                    onSharedIntentHandled = {
                        sharedIntent = null
                        setIntent(Intent(Intent.ACTION_MAIN))
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedIntent = intent
    }
}
