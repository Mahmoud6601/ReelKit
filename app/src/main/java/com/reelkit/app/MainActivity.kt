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
    private var sharedIntentConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        sharedIntentConsumed = savedInstanceState?.getBoolean("shared_intent_consumed", false) ?: false
        if (!sharedIntentConsumed) {
            if (!intent.hasExtra("reelkit_share_id")) intent.putExtra("reelkit_share_id", java.util.UUID.randomUUID().toString())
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
                                sharedIntentConsumed = true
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
        sharedIntentConsumed = false
        intent.putExtra("reelkit_share_id", java.util.UUID.randomUUID().toString())
        setIntent(intent)
        sharedIntent = intent
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("shared_intent_consumed", sharedIntentConsumed)
        super.onSaveInstanceState(outState)
    }
}
