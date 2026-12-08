package com.reelkit.app.whatsapp.status

import android.Manifest
import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.reelkit.app.R
import com.reelkit.app.ads.AdManager
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.media.hasLegacyReadStoragePermission
import com.reelkit.app.media.rememberMediaSavePermissionGate
import com.reelkit.app.media.requiresLegacyStatusReadPermission
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.FixedHeightAdBannerSlot
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.components.rememberVideoImageLoader
import com.reelkit.app.ui.theme.ReelKitPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun StatusSaverScreen(prefs: UserPreferencesRepository, onOpenTool: (String, Uri) -> Unit, onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }
    var source by remember { mutableStateOf(StatusSource.WHATSAPP) }
    var hasTree by remember(source) { mutableStateOf(false) }
    var legacyReadPromptDenied by remember(source) { mutableStateOf(false) }
    var videoTab by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf<StatusListing>(StatusListing.PermissionRequired) }
    var loading by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Uri?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val repository = remember(context, prefs) { WhatsAppStatusRepository(context, prefs) }
    val videoImageLoader = rememberVideoImageLoader()

    suspend fun reload() {
        loading = true
        listing = withContext(Dispatchers.IO) { repository.list(source) }
        hasTree = withContext(Dispatchers.IO) { repository.hasSavedTree(source) }
        loading = false
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let { uri ->
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { repository.acceptTree(source, uri) } }
                    .onFailure { error = it.message }
                reload()
            }
        }
    }

    val readPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            scope.launch { reload() }
        } else {
            legacyReadPromptDenied = true
            picker.launch(repository.pickerIntent(source))
        }
    }

    LaunchedEffect(source) { reload() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ReelKitTopBar(stringResource(R.string.status_saver), onBack)
            Column(
                Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    StatusSource.entries.forEachIndexed { i, s ->
                        SegmentedButton(
                            selected = s == source,
                            onClick = { source = s },
                            shape = SegmentedButtonDefaults.itemShape(i, StatusSource.entries.size),
                        ) {
                            Text(
                                text = stringResource(
                                    when (s) {
                                        StatusSource.WHATSAPP -> R.string.whatsapp
                                        StatusSource.BUSINESS -> R.string.business_short
                                        StatusSource.CUSTOM -> R.string.custom_short
                                    },
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                val ready = listing as? StatusListing.Ready
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                        SegmentedButton(
                            selected = !videoTab,
                            onClick = { videoTab = false },
                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                        ) {
                            val count = ready?.images?.size
                            Text(
                                text = if (count != null) "${stringResource(R.string.images)} ($count)" else stringResource(R.string.images),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SegmentedButton(
                            selected = videoTab,
                            onClick = { videoTab = true },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                        ) {
                            val count = ready?.videos?.size
                            Text(
                                text = if (count != null) "${stringResource(R.string.videos)} ($count)" else stringResource(R.string.videos),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(
                        onClick = { scope.launch { reload() } },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.refresh)) }
                    if (listing !is StatusListing.PermissionRequired) {
                        TextButton(onClick = { picker.launch(repository.pickerIntent(source)) }) { Text(stringResource(R.string.change_folder)) }
                    }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                when (val data = listing) {
                    StatusListing.PermissionRequired -> Box(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        StudioCard {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(ReelKitPalette.success.copy(alpha = 0.14f))
                                    .border(1.dp, ReelKitPalette.success.copy(alpha = 0.25f), RoundedCornerShape(14.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    tint = ReelKitPalette.success,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(stringResource(R.string.status_permission_title), style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.status_permission_detail),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(16.dp))
                            StudioPrimaryButton(
                                text = stringResource(R.string.grant_folder_access),
                                onClick = {
                                    if (!legacyReadPromptDenied && requiresLegacyStatusReadPermission(
                                            sdkInt = Build.VERSION.SDK_INT,
                                            isCustomSource = source == StatusSource.CUSTOM,
                                            hasSavedTree = hasTree,
                                            hasReadPermission = hasLegacyReadStoragePermission(context),
                                        )
                                    ) {
                                        readPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                                    } else {
                                        picker.launch(repository.pickerIntent(source))
                                    }
                                },
                            )
                        }
                    }
                    StatusListing.Empty -> Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                        EmptyStateCard(stringResource(R.string.status_empty), icon = Icons.Rounded.PhotoLibrary)
                        OutlinedButton(onClick = { picker.launch(repository.pickerIntent(source)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.change_folder_full)) }
                    }
                    is StatusListing.Ready -> {
                        val items = if (videoTab) data.videos else data.images
                        if (items.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                EmptyStateCard(stringResource(R.string.no_items_in_tab), icon = Icons.Rounded.PhotoLibrary)
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(items) { uri ->
                                    Card(
                                        modifier = Modifier.aspectRatio(1f).clickable { selected = uri },
                                        shape = RoundedCornerShape(14.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
                                    ) {
                                        AsyncImage(
                                            model = ImageRequest.Builder(context).data(uri).videoFrameMillis(1000).crossfade(true).build(),
                                            imageLoader = videoImageLoader,
                                            contentDescription = null,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            FixedHeightAdBannerSlot()
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp))
    }

    selected?.let { uri ->
        Dialog(onDismissRequest = { selected = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ReelKitTopBar(stringResource(R.string.status_saver), onBack = { selected = null })
                    if (videoTab) {
                        VideoPlayerCard(uri, Modifier.weight(1f))
                    } else {
                        AsyncImage(model = uri, imageLoader = videoImageLoader, contentDescription = null, modifier = Modifier.weight(1f).fillMaxWidth())
                    }
                    Button(
                        onClick = {
                            runWithStorageSavePermission {
                                scope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            val temp = copyUri(context, uri)
                                            try {
                                                val meta = if (videoTab) MediaValidator.inspect(context, Uri.fromFile(temp)) as? MediaValidationResult.Valid else null
                                                MediaStoreSaver.save(
                                                    context,
                                                    temp,
                                                    if (videoTab) SavedMediaKind.VIDEO else SavedMediaKind.IMAGE,
                                                    "status_saver",
                                                    durationMs = meta?.info?.durationMs,
                                                    width = meta?.info?.width,
                                                    height = meta?.info?.height,
                                                )
                                            } finally {
                                                temp.delete()
                                            }
                                        }
                                        selected = null
                                        AdManager.maybeShowInterstitial(context)
                                        snackbarHostState.showSnackbar(context.getString(R.string.saved_to_gallery))
                                    }.onFailure { error = it.message }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.save_to_gallery)) }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                runCatching {
                                    val file = withContext(Dispatchers.IO) { copyUri(context, uri) }
                                    val shareUri = MediaStoreSaver.prepareShareUri(context, file)
                                    AdManager.showInterstitialBeforeAction(context) {
                                        MediaStoreSaver.shareFile(context, shareUri, if (videoTab) "video/*" else "image/*")
                                    }
                                }.onFailure { error = it.message }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.share)) }
                    Text(stringResource(R.string.open_in_tool), style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val handoffOptions = if (videoTab) {
                            listOf(
                                R.string.split_status to "tool/status-splitter",
                                R.string.compress_video to "tool/video-compressor",
                                R.string.audio_extractor to "tool/audio-extractor",
                                R.string.vertical_blur to "tool/vertical-blur",
                                R.string.quick_edit to "tool/quick-edit",
                                R.string.make_sticker to "tool/sticker-maker",
                                R.string.voice_tools to "tool/voice-tools",
                                R.string.vault to "vault",
                            )
                        } else {
                            listOf(R.string.vault to "vault")
                        }
                        handoffOptions.forEach { (label, route) ->
                            TextButton(onClick = {
                                scope.launch {
                                    // VaultScreen imports this original URI and creates its encrypted thumbnail.
                                    AdManager.showInterstitialBeforeAction(context) { selected = null; onOpenTool(route, uri) }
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

private fun copyUri(context: Context, uri: Uri): File {
    val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (c.moveToFirst() && ix >= 0) c.getString(ix) else null
    } ?: "status_${System.currentTimeMillis()}"
    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dir = File(context.cacheDir, "status_tmp").apply { mkdirs() }
    val file = File(dir, "${System.currentTimeMillis()}_$safe")
    context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use(input::copyTo) }
        ?: error(context.getString(R.string.read_media_failed))
    return file
}
