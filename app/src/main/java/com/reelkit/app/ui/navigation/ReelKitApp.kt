package com.reelkit.app.ui.navigation

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.reelkit.app.R
import com.reelkit.app.di.AppContainer
import com.reelkit.app.links.LinkSaverScreen
import com.reelkit.app.ui.screens.*
import com.reelkit.app.tools.*
import com.reelkit.app.whatsapp.status.StatusSaverScreen
import com.reelkit.app.whatsapp.stickers.StickerMakerScreen
import com.reelkit.app.whatsapp.voice.VoiceToolsScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReelKitApp(container: AppContainer, sharedIntent: Intent?) {
    val nav = rememberNavController(); val backStack by nav.currentBackStackEntryAsState(); val current = backStack?.destination?.route
    var chooserUri by remember { mutableStateOf<Uri?>(null) }
    val tabs = listOf(Triple(ReelKitRoute.Home, R.string.home, Icons.Rounded.Home), Triple(ReelKitRoute.Tools, R.string.tools, Icons.Rounded.Build), Triple(ReelKitRoute.Library, R.string.library, Icons.Rounded.VideoLibrary), Triple(ReelKitRoute.Vault, R.string.vault, Icons.Rounded.Lock))
    fun openUriTool(route: String, uri: Uri) { nav.navigate("$route?initialUri=${Uri.encode(uri.toString())}") }
    LaunchedEffect(sharedIntent) {
        val intent = sharedIntent ?: return@LaunchedEffect
        val uri = (if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))) ?: intent.data
        when {
            intent.action == Intent.ACTION_SEND && intent.type == "text/plain" -> {
                val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT)).joinToString(" ")
                nav.navigate("${ReelKitRoute.LinkSaver.path}?initialUrl=${Uri.encode(text)}") { launchSingleTop = true }
            }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("video/") == true && uri != null -> chooserUri = uri
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("audio/") == true && uri != null -> openUriTool(ReelKitRoute.VoiceTools.path, uri)
            intent.action == Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") (intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
                uris?.firstOrNull()?.let { chooserUri = it }
            }
        }
    }
    Scaffold(bottomBar = { NavigationBar { tabs.forEach { (route, label, icon) -> NavigationBarItem(selected = current == route.path || (route == ReelKitRoute.Tools && current?.startsWith("tool/") == true), onClick = { nav.navigate(route.path) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } }, icon = { Icon(icon, null) }, label = { Text(androidx.compose.ui.res.stringResource(label)) }) } } }) { padding ->
        NavHost(nav, startDestination = ReelKitRoute.Home.path, Modifier.padding(padding)) {
            composable(ReelKitRoute.Home.path) { HomeScreen(container) { nav.navigate(it.path) } }
            composable(ReelKitRoute.Tools.path) { ToolsScreen { nav.navigate(it.path) } }
            composable(ReelKitRoute.Library.path) { LibraryScreen(container) { route, uri -> openUriTool(route, uri) } }
            composable("${ReelKitRoute.Vault.path}?initialUri={initialUri}", arguments = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null })) { entry -> VaultScreen(container, entry.arguments?.getString("initialUri")?.let(Uri::parse)) }
            composable(ReelKitRoute.Settings.path) { SettingsScreen(container) { nav.popBackStack() } }
            composable("${ReelKitRoute.LinkSaver.path}?initialUrl={initialUrl}", arguments = listOf(navArgument("initialUrl") { type = NavType.StringType; nullable = true; defaultValue = null })) { entry -> LinkSaverScreen(container, entry.arguments?.getString("initialUrl"), { nav.popBackStack() }) { route, uri -> openUriTool(route, uri) } }
            composable("${ReelKitRoute.StatusSplitter.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> StatusSplitterScreen(container, argUri(e), { nav.popBackStack() }) }
            composable("${ReelKitRoute.VideoCompressor.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VideoCompressorScreen(container, argUri(e), { nav.popBackStack() }) }
            composable("${ReelKitRoute.AudioExtractor.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> AudioExtractorScreen(container, argUri(e), { nav.popBackStack() }) }
            composable("${ReelKitRoute.VerticalBlur.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VerticalBlurScreen(container, argUri(e), { nav.popBackStack() }) }
            composable("${ReelKitRoute.QuickEdit.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> QuickEditScreen(container, argUri(e), { nav.popBackStack() }) }
            composable("${ReelKitRoute.FrameGrabber.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> FrameGrabberScreen(container, argUri(e), { nav.popBackStack() }) }
            composable(ReelKitRoute.StatusSaver.path) { StatusSaverScreen(container.preferences, { route, uri -> openUriTool(route, uri) }, { nav.popBackStack() }) }
            composable("${ReelKitRoute.StickerMaker.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> StickerMakerScreen(container.database, argUri(e), { nav.popBackStack() }) }
            composable("${ReelKitRoute.VoiceTools.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VoiceToolsScreen(argUri(e), container.preferences, { nav.popBackStack() }) }
            composable("tool/{name}") { ToolScreen(ReelKitRoute.LinkSaver, null) { nav.popBackStack() } }
        }
    }
    chooserUri?.let { uri -> ModalBottomSheet(onDismissRequest = { chooserUri = null }) { Column(Modifier.fillMaxWidth().padding(20.dp)) { Text(androidx.compose.ui.res.stringResource(R.string.choose_reelkit_tool), style = MaterialTheme.typography.titleLarge); LazyColumn { listOf(ReelKitRoute.StatusSplitter, ReelKitRoute.VideoCompressor, ReelKitRoute.AudioExtractor, ReelKitRoute.VerticalBlur, ReelKitRoute.QuickEdit, ReelKitRoute.FrameGrabber, ReelKitRoute.StickerMaker, ReelKitRoute.Vault).forEach { r -> item { val label = when (r) { ReelKitRoute.StatusSplitter -> R.string.status_splitter; ReelKitRoute.VideoCompressor -> R.string.video_compressor; ReelKitRoute.AudioExtractor -> R.string.audio_extractor; ReelKitRoute.VerticalBlur -> R.string.vertical_blur; ReelKitRoute.QuickEdit -> R.string.quick_edit; ReelKitRoute.FrameGrabber -> R.string.frame_grabber; ReelKitRoute.StickerMaker -> R.string.sticker_maker; else -> R.string.vault }; TextButton(onClick = { chooserUri = null; openUriTool(r.path, uri) }) { Text(androidx.compose.ui.res.stringResource(label)) } } } } } } }
}

private fun uriArgs() = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null })
private fun argUri(entry: androidx.navigation.NavBackStackEntry): Uri? = entry.arguments?.getString("initialUri")?.let(Uri::parse)
