package com.reelkit.app.ui.navigation

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelKitApp(
    container: AppContainer,
    sharedIntent: Intent?,
    onSharedIntentHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    var sharedQueue by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sharedQueueIsAudio by rememberSaveable { mutableStateOf(false) }
    var chooserVisible by rememberSaveable { mutableStateOf(false) }
    val chooserUri = sharedQueue.firstOrNull()?.toUri()
    val tabs = listOf(
        Triple(ReelKitRoute.Home, R.string.home, Icons.Rounded.Home),
        Triple(ReelKitRoute.Tools, R.string.tools, Icons.Rounded.Build),
        Triple(ReelKitRoute.Library, R.string.library, Icons.Rounded.VideoLibrary),
        Triple(ReelKitRoute.Vault, R.string.vault, Icons.Rounded.Lock),
    )
    val tabPaths = remember { setOf(ReelKitRoute.Home.path, ReelKitRoute.Tools.path, ReelKitRoute.Library.path, ReelKitRoute.Vault.path) }

    fun openUriTool(route: String, uri: Uri) {
        nav.navigate("$route?initialUri=${Uri.encode(uri.toString())}")
    }

    LaunchedEffect(current, sharedQueue) {
        val currentBase = current?.substringBefore('?')
        if (sharedQueue.isNotEmpty() && (currentBase == null || currentBase in tabPaths)) {
            chooserVisible = true
        }
    }

    fun navigateToTab(route: ReelKitRoute) {
        val currentBase = nav.currentDestination?.route?.substringBefore('?')
        if (currentBase == route.path) return
        while (nav.currentDestination?.route?.substringBefore('?') !in tabPaths && nav.popBackStack()) {
            // Unwind transient tool/settings routes cleanly back to their host tab.
        }
        if (nav.currentDestination?.route?.substringBefore('?') == route.path) return
        nav.navigate(route.path) {
            popUpTo(nav.graph.findStartDestination().id) {
                inclusive = false
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(sharedIntent) {
        val intent = sharedIntent ?: return@LaunchedEffect
        val uri = (
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            ) ?: intent.data
        var consumed = false
        when {
            intent.action == Intent.ACTION_SEND && intent.type == "text/plain" -> {
                val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT))
                    .joinToString(" ")
                    .trim()
                if (text.isNotEmpty()) {
                    nav.navigate("${ReelKitRoute.LinkSaver.path}?initialUrl=${Uri.encode(text)}") { launchSingleTop = true }
                    consumed = true
                }
            }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("video/") == true && uri != null -> {
                val staged = stageSharedUri(context, intent, uri, 0)
                sharedQueueIsAudio = false
                sharedQueue = listOf(staged)
                chooserVisible = true
                consumed = true
            }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("audio/") == true && uri != null -> {
                val staged = stageSharedUri(context, intent, uri, 0)
                sharedQueueIsAudio = true
                sharedQueue = listOf(staged)
                chooserVisible = true
                consumed = true
            }
            intent.action == Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                val list = uris.orEmpty()
                if (list.isNotEmpty()) {
                    val staged = list.mapIndexed { idx, itemUri -> stageSharedUri(context, intent, itemUri, idx) }
                    sharedQueueIsAudio = intent.type?.startsWith("audio/") == true
                    sharedQueue = staged
                    chooserVisible = true
                    consumed = true
                }
            }
        }
        if (consumed) onSharedIntentHandled()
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

    if (chooserVisible) {
        chooserUri?.let { uri ->
            ModalBottomSheet(onDismissRequest = { sharedQueue = emptyList(); chooserVisible = false }) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.choose_reelkit_tool), style = MaterialTheme.typography.titleLarge)
                    if (sharedQueue.size > 1) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.shared_queue_count, sharedQueue.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = {
                                if (sharedQueue.size <= 1) chooserVisible = false
                                sharedQueue = sharedQueue.drop(1)
                            }) {
                                Text(stringResource(R.string.skip_item))
                            }
                        }
                    }
                    LazyColumn {
                        val toolChoices = if (sharedQueueIsAudio) {
                            listOf(
                                ReelKitRoute.VoiceTools,
                                ReelKitRoute.AudioExtractor,
                                ReelKitRoute.Vault,
                            )
                        } else {
                            listOf(
                                ReelKitRoute.StatusSplitter,
                                ReelKitRoute.VideoCompressor,
                                ReelKitRoute.AudioExtractor,
                                ReelKitRoute.VerticalBlur,
                                ReelKitRoute.QuickEdit,
                                ReelKitRoute.FrameGrabber,
                                ReelKitRoute.StickerMaker,
                                ReelKitRoute.VoiceTools,
                                ReelKitRoute.Vault,
                            )
                        }
                        toolChoices.forEach { r ->
                            item {
                                val label = when (r) {
                                    ReelKitRoute.StatusSplitter -> R.string.status_splitter
                                    ReelKitRoute.VideoCompressor -> R.string.video_compressor
                                    ReelKitRoute.AudioExtractor -> R.string.audio_extractor
                                    ReelKitRoute.VerticalBlur -> R.string.vertical_blur
                                    ReelKitRoute.QuickEdit -> R.string.quick_edit
                                    ReelKitRoute.FrameGrabber -> R.string.frame_grabber
                                    ReelKitRoute.StickerMaker -> R.string.sticker_maker
                                    ReelKitRoute.VoiceTools -> R.string.voice_tools
                                    else -> R.string.vault
                                }
                                TextButton(onClick = {
                                    chooserVisible = false
                                    sharedQueue = sharedQueue.drop(1)
                                    openUriTool(r.path, uri)
                                }) {
                                    Text(stringResource(label))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun stageSharedUri(
    context: android.content.Context,
    intent: Intent,
    uri: Uri,
    index: Int,
): String {
    if ((intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
        val persisted = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
        if (persisted) return uri.toString()
    }
    if (!uri.scheme.equals("content", ignoreCase = true)) {
        return uri.toString()
    }
    return withContext(Dispatchers.IO) {
        runCatching {
            val mime = context.contentResolver.getType(uri).orEmpty()
            val ext = when {
                mime.startsWith("audio/") -> "m4a"
                mime.startsWith("image/") -> "jpg"
                else -> "mp4"
            }
            val intakeDir = File(context.cacheDir, "shared_intake").apply { mkdirs() }
            val dest = File(intakeDir, "shared_${System.currentTimeMillis()}_$index.$ext")
            val assetSize = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull() ?: -1L
            if (assetSize > 0L && intakeDir.usableSpace < assetSize + 16L * 1024 * 1024) {
                return@runCatching uri.toString()
            }
            context.contentResolver.openInputStream(uri)?.use { src ->
                dest.outputStream().use { dst -> src.copyTo(dst) }
            } ?: return@runCatching uri.toString()
            Uri.fromFile(dest).toString()
        }.getOrDefault(uri.toString())
    }
}

private fun uriArgs() = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null })
private fun argUri(entry: NavBackStackEntry): Uri? = entry.arguments?.getString("initialUri")?.let(Uri::parse)
