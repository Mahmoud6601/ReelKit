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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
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
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.vault.VaultIntakeItem
import com.reelkit.app.vault.writeVaultIntakeManifest
import com.reelkit.app.di.AppContainer
import com.reelkit.app.links.LinkSaverScreen
import com.reelkit.app.tools.AudioExtractorScreen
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
import kotlinx.coroutines.ensureActive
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
    var sharedQueueKinds by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sharedQueueDeleteUris by rememberSaveable { mutableStateOf(listOf<String?>()) }
    val sharedQueueIsImage = sharedQueueKinds.firstOrNull() == SharedMediaKind.IMAGE.name
    val sharedQueueIsAudio = sharedQueueKinds.firstOrNull() == SharedMediaKind.AUDIO.name
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val intake: ShareIntakeViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return ShareIntakeViewModel(context.applicationContext) as T
            }
        },
    )
    var chooserVisible by rememberSaveable { mutableStateOf(false) }
    var openingSharedTool by remember { mutableStateOf(false) }
    val chooserUri = sharedQueue.firstOrNull()?.toUri()
    val tabs = listOf(
        Triple(ReelKitRoute.Home, R.string.home, Icons.Rounded.Home),
        Triple(ReelKitRoute.Tools, R.string.tools, Icons.Rounded.Build),
        Triple(ReelKitRoute.Library, R.string.library, Icons.Rounded.VideoLibrary),
        Triple(ReelKitRoute.Vault, R.string.vault, Icons.Rounded.Lock),
    )
    val tabPaths = remember { setOf(ReelKitRoute.Home.path, ReelKitRoute.Tools.path, ReelKitRoute.Library.path, ReelKitRoute.Vault.path) }

    fun canOpenTool(route: String): Boolean {
        val hasActiveJob = container.processingJobs.state.value is com.reelkit.app.service.ProcessingJobState.Running
        if (canOpenSharedToolRoute(hasActiveJob, current?.substringBefore('?') == route)) return true
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.job_already_running)) }
        return false
    }

    fun openUriTool(route: String, uri: Uri): Boolean {
        if (!canOpenTool(route)) return false
        nav.navigate("$route?initialUri=${Uri.encode(uri.toString())}")
        return true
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
        when {
            intent.action == Intent.ACTION_SEND && intent.type == "text/plain" && !intent.hasExtra(Intent.EXTRA_STREAM) -> {
                val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT)).joinToString(" ").trim()
                if (text.isNotEmpty() && canOpenTool(ReelKitRoute.LinkSaver.path)) {
                    nav.navigate("${ReelKitRoute.LinkSaver.path}?initialUrl=${Uri.encode(text)}") { launchSingleTop = true }
                }
                onSharedIntentHandled()
            }
            intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE -> intake.submit(intent)
        }
    }

    LaunchedEffect(intake.completedBatches) {
        val batch = intake.completedBatches.firstOrNull() ?: return@LaunchedEffect
        val staged = batch.items
        if (staged.isNotEmpty()) {
            sharedQueue = staged.map { it.uriString }
            sharedQueueKinds = staged.map { it.kind.name }
            sharedQueueDeleteUris = staged.map { it.sourceMediaStoreDeleteUri }
            if (isAllAudioSharedBatch(staged) && canOpenTool(ReelKitRoute.VoiceTools.path)) {
                pendingMergeAudioUris = sharedQueue
                sharedQueue = emptyList()
                sharedQueueKinds = emptyList()
                sharedQueueDeleteUris = emptyList()
                chooserVisible = false
                nav.navigate(ReelKitRoute.VoiceTools.path) { launchSingleTop = true }
            } else {
                chooserVisible = true
            }
        }
        intake.acknowledge(batch)
        if (batch.id == shareIntakeId(sharedIntent)) onSharedIntentHandled()
        batch.failures.distinct().forEach { failure ->
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(if (failure == ShareStageFailure.INSUFFICIENT_STORAGE) R.string.not_enough_storage_space else R.string.read_media_failed))
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
            composable(ReelKitRoute.StatusSaver.path) { StatusSaverScreen(container.preferences, { route, uri -> openUriTool(route, uri) }) { nav.popBackStack() } }
            composable("${ReelKitRoute.StickerMaker.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> StickerMakerScreen(container.database, argUri(e)) { nav.popBackStack() } }
            composable("${ReelKitRoute.VoiceTools.path}?initialUri={initialUri}", arguments = uriArgs()) { e -> VoiceToolsScreen(argUri(e), container.preferences, initialMergeUris = pendingMergeAudioUris.map(Uri::parse), onConsumeMergeUris = { pendingMergeAudioUris = emptyList() }) { nav.popBackStack() } }
        }
    }

    if (chooserVisible) {
        chooserUri?.let { uri ->
            ModalBottomSheet(onDismissRequest = {
                if (!openingSharedTool) {
                    sharedQueue = emptyList(); sharedQueueKinds = emptyList(); sharedQueueDeleteUris = emptyList(); chooserVisible = false
                }
            }) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.choose_reelkit_tool), style = MaterialTheme.typography.titleLarge)
                    if (sharedQueue.size > 1) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.shared_queue_count, sharedQueue.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(enabled = !openingSharedTool, onClick = {
                                if (openingSharedTool) return@TextButton
                                if (sharedQueue.size <= 1) chooserVisible = false
                                sharedQueue = sharedQueue.drop(1)
                                sharedQueueKinds = sharedQueueKinds.drop(1)
                                sharedQueueDeleteUris = sharedQueueDeleteUris.drop(1)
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
                                    ReelKitRoute.StickerMaker -> R.string.sticker_maker
                                    ReelKitRoute.VoiceTools -> R.string.voice_tools
                                    else -> R.string.vault
                                }
                                TextButton(enabled = !openingSharedTool, onClick = {
                                    if (openingSharedTool) return@TextButton
                                    openingSharedTool = true
                                    val deleteUri = sharedQueueDeleteUris.firstOrNull()
                                    val sharedKind = sharedQueueKinds.firstOrNull()
                                    scope.launch {
                                        try {
                                            val toolUri = if (r == ReelKitRoute.Vault) {
                                                if (!canOpenTool(r.path)) return@launch
                                                val manifest = withContext(Dispatchers.IO) {
                                                    writeVaultIntakeManifest(context, listOf(VaultIntakeItem(
                                                        sourceUriOrPath = uri.toString(),
                                                        deleteFilePathsAfterImport = stagedCachePathsForDeletion(context.cacheDir, uri),
                                                        mediaStoreDeleteUri = deleteUri,
                                                    )))
                                                }
                                                Uri.fromFile(manifest)
                                            } else uri
                                            if (openUriTool(r.path, toolUri)) {
                                                // A new incoming batch may replace the chooser while IO is running.
                                                if (sharedQueue.firstOrNull() == uri.toString() &&
                                                    sharedQueueKinds.firstOrNull() == sharedKind &&
                                                    sharedQueueDeleteUris.firstOrNull() == deleteUri
                                                ) {
                                                    chooserVisible = false
                                                    sharedQueue = sharedQueue.drop(1)
                                                    sharedQueueKinds = sharedQueueKinds.drop(1)
                                                    sharedQueueDeleteUris = sharedQueueDeleteUris.drop(1)
                                                }
                                            }
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            snackbarHostState.showSnackbar(context.getString(R.string.read_media_failed))
                                        } finally {
                                            openingSharedTool = false
                                        }
                                    }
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

enum class SharedMediaKind { VIDEO, AUDIO, IMAGE }

data class StagedSharedItem(
    val uriString: String,
    val kind: SharedMediaKind,
    val sourceMediaStoreDeleteUri: String? = null,
)

internal fun classifySharedItemKind(
    mimeType: String?,
    displayName: String?,
    uriString: String,
    intentMimeType: String? = null,
): SharedMediaKind {
    fun kindFromMime(rawMime: String?): SharedMediaKind? {
        val mime = rawMime?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        return when {
            mime.startsWith("video/") -> SharedMediaKind.VIDEO
            mime.startsWith("audio/") -> SharedMediaKind.AUDIO
            mime.startsWith("image/") -> SharedMediaKind.IMAGE
            else -> null
        }
    }
    kindFromMime(mimeType)?.let { return it }
    for (name in listOfNotNull(displayName, Uri.decode(uriString))) {
        when (name.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)) {
            "mp4", "mov", "mkv", "webm", "m4v", "avi", "3gp", "mpeg", "mpg" -> return SharedMediaKind.VIDEO
            "mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr", "aiff" -> return SharedMediaKind.AUDIO
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "avif" -> return SharedMediaKind.IMAGE
        }
    }
    return kindFromMime(intentMimeType) ?: SharedMediaKind.VIDEO
}

internal fun isAllAudioSharedBatch(items: List<StagedSharedItem>): Boolean =
    items.size >= 2 && items.all { it.kind == SharedMediaKind.AUDIO }

@Suppress("UNUSED_PARAMETER")
internal fun canOpenSharedToolRoute(hasActiveJob: Boolean, currentRouteIsSameTool: Boolean): Boolean = !hasActiveJob

internal enum class ShareStageFailure { INSUFFICIENT_STORAGE, READ_FAILED }
internal data class ShareStageResult(val item: StagedSharedItem? = null, val failure: ShareStageFailure? = null)
internal data class SharedIntakeBatch(val id: String, val items: List<StagedSharedItem>, val failures: List<ShareStageFailure>)

private fun shareIntakeId(intent: Intent?): String? = intent?.let {
    it.getStringExtra("reelkit_share_id") ?: it.toUri(Intent.URI_INTENT_SCHEME)
}

internal class ShareIntakeViewModel(context: android.content.Context) : androidx.lifecycle.ViewModel() {
    private val context = context.applicationContext
    private val submitted = mutableSetOf<String>()
    var completedBatches by mutableStateOf(emptyList<SharedIntakeBatch>())
        private set

    fun submit(intent: Intent) {
        val id = shareIntakeId(intent) ?: return
        if (!submitted.add(id)) return
        viewModelScope.launch {
            val uris = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            } else {
                listOfNotNull((if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)) ?: intent.data)
            }
            val intentMime = intent.type
            val results = uris.mapIndexed { index, uri -> stageSharedItem(context, uri, index, intentMime) }
            completedBatches = completedBatches + SharedIntakeBatch(id, results.mapNotNull { it.item },
                if (uris.isEmpty()) listOf(ShareStageFailure.READ_FAILED) else results.mapNotNull { it.failure })
        }
    }

    fun acknowledge(batch: SharedIntakeBatch) { completedBatches = completedBatches - batch }
}

// Retain the String-returning wrapper for callers that only need the staged URI.
internal suspend fun stageSharedUri(context: android.content.Context, intent: Intent, uri: Uri, index: Int): String? =
    stageSharedItem(context, uri, index, intent.type).item?.uriString

internal suspend fun stageSharedItem(
    context: android.content.Context,
    uri: Uri,
    index: Int,
    intentMimeType: String? = null,
): ShareStageResult = withContext(Dispatchers.IO) {
    var dest: File? = null
    try {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val displayName = if (uri.scheme.equals("content", true)) runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() else null
        val kind = classifySharedItemKind(mime, displayName, uri.toString(), intentMimeType)
        // Resolve while the original provider URI is available, before copying to shared_intake.
        val sourceMediaStoreDeleteUri = MediaStoreSaver.resolveMediaStoreDeleteUri(context, uri)?.toString()
        if (uri.scheme.equals("file", true)) {
            return@withContext if (uri.path?.let(::File)?.let { it.isFile && it.canRead() && it.length() > 0 } == true)
                ShareStageResult(StagedSharedItem(uri.toString(), kind, sourceMediaStoreDeleteUri)) else ShareStageResult(failure = ShareStageFailure.READ_FAILED)
        }
        if (!uri.scheme.equals("content", true)) return@withContext ShareStageResult(failure = ShareStageFailure.READ_FAILED)
        val ext = (displayName ?: uri.lastPathSegment.orEmpty()).substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
            .takeIf { it.matches(Regex("[a-z0-9]{2,5}")) }
            ?: when (kind) { SharedMediaKind.AUDIO -> "m4a"; SharedMediaKind.IMAGE -> "jpg"; SharedMediaKind.VIDEO -> "mp4" }
        val dir = File(context.cacheDir, "shared_intake").apply { mkdirs() }
        val target = File(dir, "shared_${System.currentTimeMillis()}_${index}_${java.util.UUID.randomUUID()}.$ext")
        dest = target
        val size = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        val reserve = 16L * 1024 * 1024
        val available = dir.usableSpace - reserve
        if (available < 0 || size > available) return@withContext ShareStageResult(failure = ShareStageFailure.INSUFFICIENT_STORAGE)
        context.contentResolver.openInputStream(uri)?.use { src ->
            target.outputStream().use { dst ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var copied = 0L
                while (true) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val count = src.read(buffer)
                    if (count < 0) break
                    if (count.toLong() > available - copied || dir.usableSpace < count + reserve) throw SharedIntakeStorageException()
                    dst.write(buffer, 0, count)
                    copied += count
                }
            }
        } ?: throw java.io.IOException("Unreadable shared media")
        if (target.length() == 0L) throw java.io.IOException("Empty shared media")
        ShareStageResult(StagedSharedItem(Uri.fromFile(target).toString(), kind, sourceMediaStoreDeleteUri))
    } catch (e: kotlinx.coroutines.CancellationException) {
        dest?.delete()
        throw e
    } catch (e: Exception) {
        dest?.delete()
        val storageFull = e is SharedIntakeStorageException || generateSequence<Throwable>(e) { it.cause }.any {
            (it is android.system.ErrnoException && it.errno == android.system.OsConstants.ENOSPC) || it.message?.contains("ENOSPC", true) == true
        }
        ShareStageResult(failure = if (storageFull) ShareStageFailure.INSUFFICIENT_STORAGE else ShareStageFailure.READ_FAILED)
    }
}

private class SharedIntakeStorageException : java.io.IOException("Insufficient shared intake space")

internal fun stagedCachePathsForDeletion(cacheDir: File, uri: Uri): List<String> {
    if (!uri.scheme.equals("file", ignoreCase = true)) return emptyList()
    val path = uri.path ?: return emptyList()
    val stagedRoot = runCatching { File(cacheDir, "shared_intake").canonicalPath }.getOrNull() ?: return emptyList()
    val candidate = runCatching { File(path).canonicalPath }.getOrNull() ?: return emptyList()
    return if (candidate.startsWith(stagedRoot + File.separator)) listOf(path) else emptyList()
}

private fun uriArgs() = listOf(navArgument("initialUri") { type = NavType.StringType; nullable = true; defaultValue = null })
private fun argUri(entry: NavBackStackEntry): Uri? = entry.arguments?.getString("initialUri")?.let(Uri::parse)
