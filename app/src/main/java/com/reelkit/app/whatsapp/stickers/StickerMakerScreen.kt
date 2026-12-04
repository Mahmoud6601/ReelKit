package com.reelkit.app.whatsapp.stickers

import android.app.Activity
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.reelkit.app.R
import com.reelkit.app.ads.AdBannerSlot
import com.reelkit.app.ads.AdManager
import com.reelkit.app.data.db.ReelKitDatabase
import com.reelkit.app.data.db.StickerPackEntity
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.media.rememberMediaSavePermissionGate
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.VideoPlayerCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerMakerScreen(db: ReelKitDatabase, initialUri: Uri? = null, onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }
    val repository = remember { StickerPackRepository(context, db) }
    val packs by repository.packs.collectAsState(initial = emptyList())
    var pack by remember { mutableStateOf<StickerPackEntity?>(null) }
    var video by remember { mutableStateOf(initialUri) }
    var caption by remember { mutableStateOf("") }
    var fit by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AnimatedWebPEncoder.Result?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var durationMs by remember { mutableLongStateOf(5_000L) }
    var startMs by remember { mutableLongStateOf(0L) }
    var endMs by remember { mutableLongStateOf(3_000L) }
    val itemsFlow = remember(pack?.identifier) { pack?.let { repository.items(it.identifier) } ?: flowOf(emptyList()) }
    val items by itemsFlow.collectAsState(initial = emptyList())
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) { video = it; result = null } }
    val whatsappLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { activityResult ->
        val resText = if (activityResult.resultCode == Activity.RESULT_OK) R.string.pack_sent_whatsapp else R.string.pack_cancelled_whatsapp
        scope.launch { snackbarHostState.showSnackbar(context.getString(resText)) }
    }

    LaunchedEffect(video) {
        video?.let { uri ->
            durationMs = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 5_000L).coerceAtLeast(1_000L)
                } finally {
                    retriever.release()
                }
            }
            startMs = 0L
            endMs = minOf(3_000L, durationMs)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReelKitTopBar(stringResource(R.string.sticker_maker), onBack)
                OutlinedButton(onClick = { picker.launch("video/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (video == null) R.string.choose_video else R.string.choose_another_video))
                }
                video?.let { VideoPlayerCard(it) }
                Text(stringResource(R.string.sticker_trim, startMs / 1000, endMs / 1000))
                val safeDuration = durationMs.coerceAtLeast(1_000L)
                val maxStart = (safeDuration - 1_000L).coerceAtLeast(0L)
                val endLower = (startMs + 1_000L).coerceAtMost(safeDuration)
                val endUpper = minOf(safeDuration, startMs + 5_000L).coerceAtLeast(endLower)
                Slider(
                    value = startMs.toFloat().coerceIn(0f, maxStart.toFloat().coerceAtLeast(0f)),
                    enabled = maxStart > 0L,
                    onValueChange = {
                        startMs = it.toLong().coerceIn(0L, maxStart)
                        val newLower = (startMs + 1_000L).coerceAtMost(safeDuration)
                        val newUpper = minOf(safeDuration, startMs + 5_000L).coerceAtLeast(newLower)
                        endMs = endMs.coerceIn(newLower, newUpper)
                    },
                    valueRange = 0f..(if (maxStart > 0L) maxStart.toFloat() else safeDuration.toFloat()),
                )
                Slider(
                    value = endMs.toFloat().coerceIn(endLower.toFloat(), endUpper.toFloat()),
                    enabled = endUpper > endLower,
                    onValueChange = { endMs = it.toLong().coerceIn(endLower, endUpper) },
                    valueRange = if (endUpper > endLower) endLower.toFloat()..endUpper.toFloat() else 0f..safeDuration.toFloat(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.crop_fit), modifier = Modifier.weight(1f))
                    Switch(checked = fit, onCheckedChange = { fit = it })
                }
                OutlinedTextField(value = caption, onValueChange = { caption = it }, label = { Text(stringResource(R.string.sticker_caption)) }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.pack_name)) }, modifier = Modifier.weight(1f))
                    Button(onClick = {
                        scope.launch {
                            runCatching { repository.create(name.ifBlank { "ReelKit Stickers" }, "ReelKit") }
                                .onSuccess { pack = it; name = "" }
                                .onFailure { message = it.message }
                        }
                    }) { Text(stringResource(R.string.create_pack)) }
                }
                if (packs.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    LaunchedEffect(packs, pack) { if (pack == null) pack = packs.firstOrNull() }
                    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                        OutlinedTextField(
                            value = pack?.name.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.sticker_pack)) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
                        )
                        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            packs.forEach { candidate ->
                                DropdownMenuItem(text = { Text(candidate.name) }, onClick = { pack = candidate; expanded = false })
                            }
                        }
                    }
                }
                pack?.let { selected ->
                    Text(stringResource(R.string.sticker_pack_progress, items.size, 3))
                    if (items.size < 3) {
                        Text(stringResource(R.string.sticker_min_three_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    busy = true
                                    runCatching { withContext(Dispatchers.IO) { repository.padToThree(selected.identifier) } }
                                        .onFailure { message = it.message }
                                    busy = false
                                }
                            },
                        ) { Text(stringResource(R.string.add_starter_stickers)) }
                    }
                    Button(
                        enabled = !busy && video != null && items.size < 30,
                        onClick = {
                            val sourceVideo = video ?: return@Button
                            scope.launch {
                                busy = true
                                message = null
                                runCatching {
                                    val output = File(context.cacheDir, "sticker_${System.currentTimeMillis()}.webp")
                                    val tray = File(context.cacheDir, "tray_${System.currentTimeMillis()}.png")
                                    val made = withContext(Dispatchers.IO) {
                                        val validation = MediaValidator.inspect(context, sourceVideo)
                                        require(validation is MediaValidationResult.Valid && validation.info.hasVideo) { context.getString(R.string.media_unreadable) }
                                        AnimatedWebPEncoder.encode(context, sourceVideo, output, tray, startMs, endMs, fit, caption)
                                    }
                                    repository.add(selected.identifier, made.sticker, trayImage = made.tray)
                                    tray.delete()
                                    result = made
                                }.onFailure { message = it.message }
                                busy = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(if (busy) R.string.processing else R.string.generate_sticker)) }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Button(
                        enabled = !busy && items.size >= 3,
                        onClick = {
                            val (waIntent, err) = repository.buildWhatsAppIntent(selected)
                            if (err != null) {
                                message = err
                            } else if (waIntent != null) {
                                runCatching { whatsappLauncher.launch(waIntent) }
                                    .onFailure { message = context.getString(R.string.whatsapp_open_failed) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.add_pack_whatsapp)) }
                }
                result?.let { made ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AsyncImage(model = made.sticker, contentDescription = null, modifier = Modifier.size(84.dp))
                        Column {
                            Text(stringResource(R.string.sticker_result_meta, made.sticker.length() / 1024, made.fps))
                            Text(
                                stringResource(R.string.sticker_spec_ok),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    scope.launch {
                                        val shareUri = MediaStoreSaver.prepareShareUri(context, made.sticker)
                                        AdManager.showInterstitialBeforeAction(context) {
                                            MediaStoreSaver.shareFile(context, shareUri, "image/webp")
                                        }
                                    }
                                }) {
                                    Text(stringResource(R.string.share))
                                }
                                TextButton(onClick = {
                                    runWithStorageSavePermission {
                                        scope.launch {
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    MediaStoreSaver.save(context, made.sticker, SavedMediaKind.IMAGE, "sticker_maker", width = made.width, height = made.height)
                                                }
                                                (context as? Activity)?.let { AdManager.maybeShowInterstitial(it) }
                                                snackbarHostState.showSnackbar(context.getString(R.string.saved_to_gallery))
                                            }.onFailure { message = it.message }
                                        }
                                    }
                                }) { Text(stringResource(R.string.save)) }
                            }
                        }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(8.dp))
            }
            AdBannerSlot()
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp))
    }
}
