package com.reelkit.app.ui.navigation

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.reelkit.app.R
import com.reelkit.app.di.AppContainer
import com.reelkit.app.ui.screens.HomeScreen
import com.reelkit.app.ui.screens.LibraryScreen
import com.reelkit.app.ui.screens.SettingsScreen
import com.reelkit.app.ui.screens.ToolScreen
import com.reelkit.app.ui.screens.ToolsScreen
import com.reelkit.app.ui.screens.VaultScreen

@Composable
fun ReelKitApp(container: AppContainer, sharedIntent: Intent?) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val tabs = listOf(
        Triple(ReelKitRoute.Home, R.string.home, Icons.Rounded.Home),
        Triple(ReelKitRoute.Tools, R.string.tools, Icons.Rounded.Build),
        Triple(ReelKitRoute.Library, R.string.library, Icons.Rounded.VideoLibrary),
        Triple(ReelKitRoute.Vault, R.string.vault, Icons.Rounded.Lock),
    )
    Scaffold(bottomBar = {
        NavigationBar {
            tabs.forEach { (route, label, icon) ->
                NavigationBarItem(
                    selected = current == route.path || (route == ReelKitRoute.Tools && current?.startsWith("tool/") == true),
                    onClick = { navController.navigate(route.path) { popUpTo(navController.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } },
                    icon = { Icon(icon, contentDescription = null) }, label = { Text(androidx.compose.ui.res.stringResource(label)) },
                )
            }
        }
    }) { padding ->
        val startDestination = if (sharedIntent?.action == Intent.ACTION_SEND) ReelKitRoute.LinkSaver.path else ReelKitRoute.Home.path
        NavHost(navController = navController, startDestination = startDestination, modifier = androidx.compose.ui.Modifier.padding(padding)) {
            composable(ReelKitRoute.Home.path) { HomeScreen(container) { navController.navigate(it.path) } }
            composable(ReelKitRoute.Tools.path) { ToolsScreen { navController.navigate(it.path) } }
            composable(ReelKitRoute.Library.path) { LibraryScreen(container) }
            composable(ReelKitRoute.Vault.path) { VaultScreen(container) }
            composable(ReelKitRoute.Settings.path) { SettingsScreen(container) { navController.popBackStack() } }
            listOf(
                ReelKitRoute.LinkSaver, ReelKitRoute.StatusSplitter, ReelKitRoute.VideoCompressor,
                ReelKitRoute.AudioExtractor, ReelKitRoute.VerticalBlur, ReelKitRoute.QuickEdit,
                ReelKitRoute.FrameGrabber, ReelKitRoute.StatusSaver, ReelKitRoute.StickerMaker, ReelKitRoute.VoiceTools,
            ).forEach { route -> composable(route.path) { ToolScreen(route, sharedIntent) { navController.popBackStack() } } }
        }
    }
}
