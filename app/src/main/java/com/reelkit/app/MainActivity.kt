package com.reelkit.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import com.reelkit.app.data.prefs.ThemeMode
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.ads.ConsentManager
import com.reelkit.app.ui.navigation.ReelKitApp
import com.reelkit.app.ui.theme.ReelKitTheme

class MainActivity : AppCompatActivity() {
    private var sharedIntent by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            sharedIntent = intent
        }
        val container = (application as ReelKitApplication).container
        setContent {
            LaunchedEffect(Unit) {
                ConsentManager.gatherConsentAndInitializeAds(this@MainActivity)
            }
            val prefsState by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = null)
            ReelKitTheme(prefsState?.themeMode ?: ThemeMode.SYSTEM) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    prefsState?.let {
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
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedIntent = intent
    }
}
