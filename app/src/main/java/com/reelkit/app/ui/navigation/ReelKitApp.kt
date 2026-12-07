package com.reelkit.app.ui.navigation

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reelkit.app.ui.theme.ReelKitPalette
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
    var pendingMergeAudioUris by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sharedQueueIsImage by rememberSaveable { mutableStateOf(false) }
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
                if (staged != null) {
                    sharedQueueIsImage = false
                    sharedQueueIsAudio = false
                    sharedQueue = listOf(staged)
                    chooserVisible = true
                }
                consumed = true
            }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("audio/") == true && uri != null -> {
                val staged = stageSharedUri(context, intent, uri, 0)
                if (staged != null) {
                    sharedQueueIsImage = false
                    sharedQueueIsAudio = true
                    sharedQueue = listOf(staged)
                    chooserVisible = true
                }
                consumed = true
            }
            intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true && uri != null -> {
                val staged = stageSharedUri(context, intent, uri, 0)
                if (staged != null) {
                    sharedQueue = listOf(staged)
                    sharedQueueIsImage = true
                    sharedQueueIsAudio = false
                    chooserVisible = true
                }
                consumed = true
            }
            intent.action == Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                val list = uris.orEmpty()
                val staged = list.mapIndexedNotNull { idx, itemUri -> stageSharedUri(context, intent, itemUri, idx) }
                if (staged.isNotEmpty()) {
                    sharedQueueIsAudio = intent.type?.startsWith("audio/") == true
                    sharedQueueIsImage = intent.type?.startsWith("image/") == true || (!sharedQueueIsAudio && staged.all { File(Uri.parse(it).path.orEmpty()).extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif") })
                    if (sharedQueueIsAudio && staged.size >= 2) {
                        pendingMergeAudioUris = staged
                        chooserVisible = false
                        sharedQueue = emptyList()
                        nav.navigate(ReelKitRoute.VoiceTools.path) { launchSingleTop = true }
                    } else {
                        sharedQueue = staged
                        chooserVisible = true
                    }
                }
                consumed = true
            }
        }
        if (consumed) onSharedIntentHandled()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            val currentBase = current?.substringBefore('?')
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 4.dp,
                    shadowElevation = 10.dp,
                    border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        tabs.forEach { (route, label, icon) ->
                            val isSelected = currentBase == route.path ||
                                (route == ReelKitRoute.Tools && currentBase?.startsWith("tool/") == true)
                            val pillShape = RoundedCornerShape(22.dp)
                            val itemModifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .testTag("nav_${route.path}")
                                .clip(pillShape)
                                .let { base ->
                                    if (isSelected) base.background(ReelKitPalette.brandGradient)
                                    else base
                                }
                                .semantics { this.selected = isSelected }
                                .clickable(role = Role.Tab, onClick = { navigateToTab(route) })
                                .padding(horizontal = 6.dp, vertical = 6.dp)

                            Column(
                                modifier = itemModifier,
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                            ) {
                                val contentColor = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = contentColor,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(label),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    color = contentColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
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
            composable("${ReelKitRoute.VoiceTools.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VoiceToolsScreen(argUri(e), container.preferences, initialMergeUris = pendingMergeAudioUris.map(Uri::parse), onConsumeMergeUris = { pendingMergeAudioUris = emptyList() }) { nav.popBackStack() } }
        }
    }

    if (chooserVisible) {
        chooserUri?.let { uri ->
            ModalBottomSheet(onDismissRequest = { sharedQueue = emptyList(); chooserVisible = false }) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        val toolChoices = if (sharedQueueIsImage) {
                            listOf(ReelKitRoute.StickerMaker, ReelKitRoute.Vault)
                        } else if (sharedQueueIsAudio) {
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

internal suspend fun stageSharedUri(
    context: android.content.Context,
    intent: Intent,
    uri: Uri,
    index: Int,
): String? {
    if (uri.scheme.equals("file", ignoreCase = true)) {
        return uri.toString().takeIf {
            uri.path?.let(::File)?.let { file -> file.isFile && file.canRead() } == true
        }
    }
    if (!uri.scheme.equals("content", ignoreCase = true)) return null
    return withContext(Dispatchers.IO) {
        var dest: File? = null
        try {
            val mime = context.contentResolver.getType(uri)?.takeIf { it.isNotBlank() } ?: intent.type.orEmpty()
            val pathExt = uri.path.orEmpty().substringAfterLast('.', "").lowercase()
            val ext = when {
                pathExt in setOf("jpg", "jpeg", "png", "webp", "gif", "mp3", "m4a", "ogg", "opus", "wav", "webm", "mov", "mp4") -> pathExt
                mime.startsWith("audio/") -> "m4a"
                mime.startsWith("image/") -> "jpg"
                else -> "mp4"
            }
            val intakeDir = File(context.cacheDir, "shared_intake").apply { mkdirs() }
            val target = File(intakeDir, "shared_${System.currentTimeMillis()}_${index}_${java.util.UUID.randomUUID()}.$ext")
            dest = target
            val assetSize = context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            val reserveBytes = 16L * 1024 * 1024
            val availableBytes = intakeDir.usableSpace - reserveBytes
            if (availableBytes < 0L || (assetSize > 0L && assetSize > availableBytes)) return@withContext null
            context.contentResolver.openInputStream(uri)?.use { src ->
                target.outputStream().use { dst ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val count = src.read(buffer)
                        if (count < 0) break
                        if (count.toLong() > availableBytes - copied || intakeDir.usableSpace < count + reserveBytes) {
                            throw java.io.IOException("Insufficient shared intake space")
                        }
                        dst.write(buffer, 0, count)
                        copied += count
                    }
                }
            } ?: return@withContext null
            Uri.fromFile(target).toString()
        } catch (e: kotlinx.coroutines.CancellationException) {
            dest?.delete()
            throw e
        } catch (_: Exception) {
            dest?.delete()
            null
        }
    }
}

private fun uriArgs() = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null })
private fun argUri(entry: NavBackStackEntry): Uri? = entry.arguments?.getString("initialUri")?.let(Uri::parse)
