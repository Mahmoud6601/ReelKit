package com.reelkit.app.whatsapp.stickers

import android.app.Activity
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.reelkit.app.R
import com.reelkit.app.ads.AdBannerSlot
import com.reelkit.app.data.db.ReelKitDatabase
import com.reelkit.app.data.db.StickerPackEntity
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.ui.components.ReelKitTopBar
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
    val repository = remember { StickerPackRepository(context, db) }
    val packs by repository.packs.collectAsState(initial = emptyList())
    var pack by remember { mutableStateOf<StickerPackEntity?>(null) }
    var video by remember { mutableStateOf(initialUri) }
    var caption by remember { mutableStateOf("") }
    var fit by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AnimatedWebPEncoder.Result?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var durationMs by remember { mutableLongStateOf(5_000L) }
    var startMs by remember { mutableLongStateOf(0L) }
    var endMs by remember { mutableLongStateOf(3_000L) }
    val itemsFlow = remember(pack?.identifier) { pack?.let { repository.items(it.identifier) } ?: flowOf(emptyList()) }
    val items by itemsFlow.collectAsState(initial = emptyList())
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { video = it; result = null }
    LaunchedEffect(video) {
        video?.let { uri ->
            durationMs = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try { retriever.setDataSource(context, uri); (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 5_000L).coerceAtLeast(1_000L) }
                finally { retriever.release() }
            }
            startMs = 0L
            endMs = minOf(3_000L, durationMs)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReelKitTopBar(stringResource(R.string.sticker_maker), onBack)
        OutlinedButton(onClick = { picker.launch("video/*") }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (video == null) R.string.choose_video else R.string.choose_another_video))
        }
        video?.let { com.reelkit.app.ui.components.VideoPlayerCard(it) }
        Text(stringResource(R.string.sticker_trim, startMs / 1000, endMs / 1000))
        Slider(value = startMs.toFloat(), onValueChange = { startMs = it.toLong().coerceAtMost((durationMs - 1_000L).coerceAtLeast(0)); if (endMs - startMs < 1_000L) endMs = startMs + 1_000L }, valueRange = 0f..(durationMs - 1_000L).coerceAtLeast(0L).toFloat())
        Slider(value = endMs.toFloat(), onValueChange = { endMs = it.toLong().coerceIn(startMs + 1_000L, minOf(durationMs, startMs + 5_000L)) }, valueRange = (startMs + 1_000L).toFloat()..minOf(durationMs, startMs + 5_000L).coerceAtLeast(startMs + 1_000L).toFloat())
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.crop_fit), modifier = Modifier.weight(1f))
            Switch(checked = fit, onCheckedChange = { fit = it })
        }
        OutlinedTextField(value = caption, onValueChange = { caption = it }, label = { Text(stringResource(R.string.sticker_caption)) }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.pack_name)) }, modifier = Modifier.weight(1f))
            Button(onClick = { scope.launch { runCatching { repository.create(name.ifBlank { "ReelKit Stickers" }, "ReelKit") }.onSuccess { pack = it; name = "" }.onFailure { message = it.message } } }) { Text(stringResource(R.string.create_pack)) }
        }
        if (packs.isNotEmpty()) {
            var expanded by remember { mutableStateOf(false) }
            LaunchedEffect(packs, pack) { if (pack == null) pack = packs.firstOrNull() }
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                OutlinedTextField(value = pack?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.sticker_pack)) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    packs.forEach { candidate -> DropdownMenuItem(text = { Text(candidate.name) }, onClick = { pack = candidate; expanded = false }) }
                }
            }
        }
        pack?.let { selected ->
            Text(stringResource(R.string.sticker_pack_progress, items.size, 3))
            if (items.size < 3) OutlinedButton(onClick = { scope.launch { runCatching { repository.padToThree(selected.identifier) }.onFailure { message = it.message } } }) { Text(stringResource(R.string.add_starter_stickers)) }
            Button(enabled = video != null && items.size < 30, onClick = {
                scope.launch {
                    runCatching {
                        val output = File(context.cacheDir, "sticker_${System.currentTimeMillis()}.webp")
                        val tray = File(context.cacheDir, "tray_${System.currentTimeMillis()}.png")
                        val made = withContext(Dispatchers.IO) {
                            val validation = MediaValidator.inspect(context, video!!)
                            require(validation is MediaValidationResult.Valid && validation.info.hasVideo) { context.getString(R.string.media_unreadable) }
                            AnimatedWebPEncoder.encode(context, video!!, output, tray, startMs, endMs, fit, caption)
                        }
                        repository.add(selected.identifier, made.sticker, trayImage = made.tray)
                        result = made
                    }.onFailure { message = it.message }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.generate_sticker)) }
            Button(onClick = { message = repository.addToWhatsApp(context as Activity, selected) ?: context.getString(R.string.pack_added) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_pack_whatsapp)) }
        }
        result?.let { made ->
            Text("512 x 512 - ${made.sticker.length() / 1024} KB - ${made.fps} FPS")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { com.reelkit.app.media.MediaStoreSaver.shareFile(context, com.reelkit.app.media.MediaStoreSaver.shareUriForFile(context, made.sticker), "image/webp") }) { Text(stringResource(R.string.share)) }
                TextButton(onClick = { scope.launch { runCatching { com.reelkit.app.media.MediaStoreSaver.save(context, made.sticker, com.reelkit.app.media.SavedMediaKind.IMAGE, "sticker_maker") }.onFailure { message = it.message } } }) { Text(stringResource(R.string.save)) }
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(24.dp))
        AdBannerSlot()
    }
}
