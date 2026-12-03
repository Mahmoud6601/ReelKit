package com.reelkit.app

import android.os.Bundle
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.ui.navigation.ReelKitApp
import com.reelkit.app.ui.theme.ReelKitTheme

class MainActivity : AppCompatActivity() {
    private var sharedIntent by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedIntent = intent
        val container = (application as ReelKitApplication).container
        setContent {
            val preferences = container.preferences.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences()).value
            ReelKitTheme(preferences.themeMode) {
                ReelKitApp(container = container, sharedIntent = sharedIntent)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedIntent = intent
    }
}
