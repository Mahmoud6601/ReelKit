package com.reelkit.app.ui.navigation

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.reelkit.app.R
import com.reelkit.app.di.AppContainer
import com.reelkit.app.links.LinkSaverScreen
import com.reelkit.app.tools.AudioExtractorScreen
import com.reelkit.app.tools.FrameGrabberScreen
import com.reelkit.app.tools.QuickEditScreen
import com.reelkit.app.tools.StatusSplitterScreen
import com.reelkit.app.tools.VerticalBlurScreen
import com.reelkit.app.tools.VideoCompressorScreen
import com.reelkit.app.ui.screens.HomeScreen
import com.reelkit.app.ui.screens.LibraryScreen
import com.reelkit.app.ui.screens.SettingsScreen
import com.reelkit.app.ui.screens.ToolsScreen
import com.reelkit.app.ui.screens.VaultScreen
import com.reelkit.app.whatsapp.status.StatusSaverScreen
import com.reelkit.app.whatsapp.stickers.StickerMakerScreen
import com.reelkit.app.whatsapp.voice.VoiceToolsScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelKitApp(
    container: AppContainer,
    sharedIntent: Intent?,
    onSharedIntentHandled: () -> Unit = {},
) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    var chooserUriString by rememberSaveable { mutableStateOf<String?>(null) }
    val chooserUri = chooserUriString?.toUri()
    val tabs = listOf(
        Triple(ReelKitRoute.Home, R.string.home, Icons.Rounded.Home),
        Triple(ReelKitRoute.Tools, R.string.tools, Icons.Rounded.Build),
        Triple(ReelKitRoute.Library, R.string.library, Icons.Rounded.VideoLibrary),
        Triple(ReelKitRoute.Vault, R.string.vault, Icons.Rounded.Lock),
    )

    fun openUriTool(route: String, uri: Uri) {
        nav.navigate("$route?initialUri=${Uri.encode(uri.toString())}")
    }

    fun navigateToTab(route: ReelKitRoute) {
        if (route == ReelKitRoute.Home) {
            if (!nav.popBackStack(ReelKitRoute.Home.path, inclusive = false)) {
                nav.navigate(ReelKitRoute.Home.path) {
                    popUpTo(0)
                    launchSingleTop = true
                }
            }
        } else {
            nav.navigate(route.path) {
                popUpTo(ReelKitRoute.Home.path) { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    LaunchedEffect(sharedIntent) {
        val intent = sharedIntent ?: return@LaunchedEffect
        val uri = (
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ) ?: intent.data
        when {
            intent.action == Intent.ACTION_SEND && intent.type == "text/plain" -> {
                val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT)).joinToString(" ")
                nav.navigate("${ReelKitRoute.LinkSaver.path}?initialUrl=${Uri.encode(text)}") { launchSingleTop = true }
            }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("video/") == true && uri != null -> chooserUriString = uri.toString()
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("audio/") == true && uri != null -> openUriTool(ReelKitRoute.VoiceTools.path, uri)
            intent.action == Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                uris?.firstOrNull()?.let { chooserUriString = it.toString() }
            }
        }
        onSharedIntentHandled()
    }

    Scaffold(
        bottomBar = {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    val currentBase = current?.substringBefore('?')
                    val itemColors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    tabs.forEach { (route, label, icon) ->
                        NavigationBarItem(
                            modifier = Modifier.testTag("nav_${route.path}"),
                            selected = currentBase == route.path || (route == ReelKitRoute.Tools && currentBase?.startsWith("tool/") == true),
                            onClick = { navigateToTab(route) },
                            icon = { Icon(icon, null) },
                            label = { Text(stringResource(label)) },
                            colors = itemColors,
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = ReelKitRoute.Home.path, Modifier.padding(padding)) {
            composable(ReelKitRoute.Home.path) {
                HomeScreen(
                    container = container,
                    navigate = { dest ->
                        if (dest in listOf(ReelKitRoute.Home, ReelKitRoute.Tools, ReelKitRoute.Library, ReelKitRoute.Vault)) {
                            navigateToTab(dest)
                        } else {
                            nav.navigate(dest.path) { launchSingleTop = true }
                        }
                    },
                    onOpenLink = { url ->
                        if (url.isNullOrBlank()) nav.navigate(ReelKitRoute.LinkSaver.path) { launchSingleTop = true }
                        else nav.navigate("${ReelKitRoute.LinkSaver.path}?initialUrl=${Uri.encode(url)}") { launchSingleTop = true }
                    },
                )
            }
            composable(ReelKitRoute.Tools.path) { ToolsScreen { nav.navigate(it.path) { launchSingleTop = true } } }
            composable(ReelKitRoute.Library.path) { LibraryScreen(container) { route, uri -> openUriTool(route, uri) } }
            composable(
                "${ReelKitRoute.Vault.path}?initialUri={initialUri}",
                arguments = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry -> VaultScreen(container, entry.arguments?.getString("initialUri")?.let(Uri::parse)) }
            composable(ReelKitRoute.Settings.path) { SettingsScreen(container) { nav.popBackStack() } }
            composable(
                "${ReelKitRoute.LinkSaver.path}?initialUrl={initialUrl}",
                arguments = listOf(navArgument("initialUrl") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                LinkSaverScreen(container, entry.arguments?.getString("initialUrl"), { nav.popBackStack() }) { route, uri -> openUriTool(route, uri) }
            }
            composable("${ReelKitRoute.StatusSplitter.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> StatusSplitterScreen(container, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.VideoCompressor.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VideoCompressorScreen(container, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.AudioExtractor.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> AudioExtractorScreen(container, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.VerticalBlur.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VerticalBlurScreen(container, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.QuickEdit.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> QuickEditScreen(container, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.FrameGrabber.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> FrameGrabberScreen(container, argUri(e)) { nav.popBackStack() } }
            composable(ReelKitRoute.StatusSaver.path) { StatusSaverScreen(container.preferences, { route, uri -> openUriTool(route, uri) }) { nav.popBackStack() } }
            composable("${ReelKitRoute.StickerMaker.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> StickerMakerScreen(container.database, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.VoiceTools.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VoiceToolsScreen(argUri(e), container.preferences) { nav.popBackStack() } }
        }
    }

    chooserUri?.let { uri ->
        ModalBottomSheet(onDismissRequest = { chooserUriString = null }) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(stringResource(R.string.choose_reelkit_tool), style = MaterialTheme.typography.titleLarge)
                LazyColumn {
                    listOf(
                        ReelKitRoute.StatusSplitter,
                        ReelKitRoute.VideoCompressor,
                        ReelKitRoute.AudioExtractor,
                        ReelKitRoute.VerticalBlur,
                        ReelKitRoute.QuickEdit,
                        ReelKitRoute.FrameGrabber,
                        ReelKitRoute.StickerMaker,
                        ReelKitRoute.Vault,
                    ).forEach { r ->
                        item {
                            val label = when (r) {
                                ReelKitRoute.StatusSplitter -> R.string.status_splitter
                                ReelKitRoute.VideoCompressor -> R.string.video_compressor
                                ReelKitRoute.AudioExtractor -> R.string.audio_extractor
                                ReelKitRoute.VerticalBlur -> R.string.vertical_blur
                                ReelKitRoute.QuickEdit -> R.string.quick_edit
                                ReelKitRoute.FrameGrabber -> R.string.frame_grabber
                                ReelKitRoute.StickerMaker -> R.string.sticker_maker
                                else -> R.string.vault
                            }
                            TextButton(onClick = { chooserUriString = null; openUriTool(r.path, uri) }) {
                                Text(stringResource(label))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun uriArgs() = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null })
private fun argUri(entry: NavBackStackEntry): Uri? = entry.arguments?.getString("initialUri")?.let(Uri::parse)
