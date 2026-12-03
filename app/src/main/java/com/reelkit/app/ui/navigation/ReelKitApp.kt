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
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.reelkit.app.R
import com.reelkit.app.di.AppContainer
import com.reelkit.app.ui.screens.HomeScreen
import com.reelkit.app.ui.screens.LibraryScreen
import com.reelkit.app.ui.screens.SettingsScreen
import com.reelkit.app.ui.screens.ToolScreen
import com.reelkit.app.ui.screens.ToolsScreen
import com.reelkit.app.ui.screens.VaultScreen
import com.reelkit.app.tools.StatusSplitterScreen
import com.reelkit.app.tools.VideoCompressorScreen
import com.reelkit.app.tools.AudioExtractorScreen
import com.reelkit.app.tools.VerticalBlurScreen
import com.reelkit.app.tools.QuickEditScreen
import com.reelkit.app.tools.FrameGrabberScreen
import com.reelkit.app.whatsapp.status.StatusSaverScreen
import com.reelkit.app.whatsapp.stickers.StickerMakerScreen
import com.reelkit.app.whatsapp.voice.VoiceToolsScreen
import android.net.Uri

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
        val startDestination = when {
            sharedIntent?.action == Intent.ACTION_SEND_MULTIPLE -> ReelKitRoute.StatusSplitter.path
            sharedIntent?.action == Intent.ACTION_SEND && sharedIntent.type?.startsWith("video/") == true -> ReelKitRoute.VideoCompressor.path
            sharedIntent?.action == Intent.ACTION_SEND && sharedIntent.type?.startsWith("audio/") == true -> ReelKitRoute.AudioExtractor.path
            sharedIntent?.action == Intent.ACTION_SEND -> ReelKitRoute.LinkSaver.path
            else -> ReelKitRoute.Home.path
        }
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
            ).forEach { route ->
                val acceptsUri = route == ReelKitRoute.StatusSplitter || route == ReelKitRoute.VideoCompressor || route == ReelKitRoute.AudioExtractor || route == ReelKitRoute.StickerMaker || route == ReelKitRoute.VoiceTools
                val destination = if (acceptsUri) "${route.path}?initialUri={initialUri}" else route.path
                val arguments = if (acceptsUri) listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null }) else emptyList()
                composable(destination, arguments = arguments) { entry ->
                val incoming = sharedIntent?.let { intent ->
                    if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                        if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.firstOrNull()
                        else @Suppress("DEPRECATION") (intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.firstOrNull())
                    } else if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                } ?: sharedIntent?.data ?: entry.arguments?.getString("initialUri")?.let(Uri::parse)
                val back: () -> Unit = { navController.popBackStack(); Unit }
                when (route) {
                    ReelKitRoute.StatusSplitter -> StatusSplitterScreen(container, incoming, back)
                    ReelKitRoute.VideoCompressor -> VideoCompressorScreen(container, incoming, back)
                    ReelKitRoute.AudioExtractor -> AudioExtractorScreen(container, incoming, back)
                    ReelKitRoute.VerticalBlur -> VerticalBlurScreen(container, incoming, back)
                    ReelKitRoute.QuickEdit -> QuickEditScreen(container, incoming, back)
                    ReelKitRoute.FrameGrabber -> FrameGrabberScreen(container, incoming, back)
                    ReelKitRoute.StatusSaver -> StatusSaverScreen(container.preferences) { tool, uri -> navController.navigate("$tool?initialUri=${Uri.encode(uri.toString())}") }
                    ReelKitRoute.StickerMaker -> StickerMakerScreen(container.database, incoming)
                    ReelKitRoute.VoiceTools -> VoiceToolsScreen(incoming, container.preferences, back)
                    else -> ToolScreen(route, sharedIntent, back)
                }
            } }
        }
    }
}


