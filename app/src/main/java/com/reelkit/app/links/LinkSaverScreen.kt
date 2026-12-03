package com.reelkit.app.links

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.R
import com.reelkit.app.data.db.CollectionEntity
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.vault.VaultCrypto
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun LinkSaverScreen(container: AppContainer, initialUrl: String? = null, onBack: () -> Unit = {}, onOpenTool: (String, Uri) -> Unit = { _, _ -> }) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val clipboard = LocalClipboardManager.current
    var url by remember { mutableStateOf(initialUrl.orEmpty()) }; var accepted by remember { mutableStateOf<Boolean?>(null) }; var output by remember { mutableStateOf<File?>(null) }; var progress by remember { mutableStateOf<DownloadProgress?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var blocked by remember { mutableStateOf(false) }; var fallbackUrl by remember { mutableStateOf<String?>(null) }; var busy by remember { mutableStateOf(false) }; var collectionDialog by remember { mutableStateOf(false) }; var job by remember { mutableStateOf<Job?>(null) }
    val prefs by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = com.reelkit.app.data.prefs.UserPreferences())
    val collections by container.database.collectionDao().observeAll().collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(initialUrl) { initialUrl?.let { job?.cancel(); url = it; output = null; error = null; blocked = false; if (PlatformPolicyGuard.check(it) == LinkCheckResult.BlockedYouTube) { blocked = true; error = context.getString(R.string.youtube_policy_message) } } }
    LaunchedEffect(prefs.disclaimerAccepted) { accepted = prefs.disclaimerAccepted }
    fun checkAndFetch(candidate: String) {
        val check = PlatformPolicyGuard.check(candidate)
        when (check) {
            LinkCheckResult.BlockedYouTube -> { blocked = true; error = context.getString(R.string.youtube_policy_message); output = null }
            LinkCheckResult.Invalid -> { error = context.getString(R.string.invalid_link); output = null }
            is LinkCheckResult.Allowed -> {
                blocked = false; error = null; output = null; busy = true
                job?.cancel()
                job = scope.launch {
                    try {
                        val extracted = PublicLinkExtractor.extract(check.url, check.platform).getOrThrow()
                        if (extracted.fallbackRequired) { fallbackUrl = check.url; error = context.getString(R.string.webview_fallback_message); return@launch }
                        val mediaUrl = extracted.mediaUrl.ifBlank { error(context.getString(R.string.media_not_found)) }
                        val ext = mediaUrl.substringBefore('?').substringAfterLast('.', "mp4").lowercase().let { if (it in setOf("mp4", "webm", "m4a", "mov")) it else "mp4" }
                        val file = File(context.cacheDir, "downloads/reelkit_${System.currentTimeMillis()}.$ext")
                        StreamingDownloader().download(mediaUrl, file).collect { progress = it }
                        output = file; progress = null
                    } catch (t: Throwable) { if (t !is kotlinx.coroutines.CancellationException) error = t.message ?: context.getString(R.string.download_failed) }
                    finally { busy = false }
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ReelKitTopBar(stringResource(R.string.link_saver), onBack)
        Text(stringResource(R.string.link_saver_sub), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.paste_link_hint)) }, minLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clipboard.getText()?.text?.let { text -> url = PlatformPolicyGuard.extractFirstUrl(text) ?: text } }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.paste)) }
            OutlinedButton(onClick = { url = ""; error = null; blocked = false }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.clear)) }
        }
        Button(onClick = { checkAndFetch(url) }, enabled = url.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.check_fetch)) }
        if (busy) { Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(stringResource(R.string.downloading)); LinearProgressIndicator(progress = { (progress?.percent ?: 0) / 100f }, modifier = Modifier.fillMaxWidth()); Text(if ((progress?.totalBytes ?: 0) > 0) "${progress!!.bytesRead / 1024} / ${progress!!.totalBytes / 1024} KB" else "${progress?.bytesRead ?: 0} B"); TextButton(onClick = { job?.cancel(); busy = false }) { Text(stringResource(R.string.cancel)) } } } }
        error?.let { Text(it, color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant); if (!blocked && !busy && url.isNotBlank()) TextButton(onClick = { checkAndFetch(url) }) { Text(stringResource(R.string.retry)) } }
        output?.let { file ->
            VideoPlayerCard(Uri.fromFile(file))
            Button(onClick = { scope.launch { runCatching { withContext(Dispatchers.IO) { MediaStoreSaver.save(context, file, if (file.extension == "m4a") SavedMediaKind.AUDIO else SavedMediaKind.VIDEO, "public_link") } }.onFailure { error = it.message } } }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.save_to_gallery)) }
            OutlinedButton(onClick = { collectionDialog = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.save_to_collection)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { runCatching { MediaStoreSaver.shareFile(context, MediaStoreSaver.shareUriForFile(context, file), if (file.extension == "m4a") "audio/*" else "video/*") }.onFailure { error = it.message } }, Modifier.weight(1f)) { Text(stringResource(R.string.share)) }
                OutlinedButton(onClick = { scope.launch { runCatching { val encrypted = withContext(Dispatchers.IO) { File(context.filesDir, "vault/download_${System.currentTimeMillis()}.rkv").also { it.parentFile?.mkdirs(); VaultCrypto.encrypt(file, it); File(it.parentFile, ".nomedia").createNewFile() } }; container.database.mediaDao().upsert(MediaItemEntity(title = file.nameWithoutExtension, uriString = Uri.fromFile(encrypted).toString(), filePath = encrypted.absolutePath, mediaType = if (file.extension == "m4a") MediaType.AUDIO else MediaType.VIDEO, sourceTool = "public_link", sizeBytes = file.length(), isInVault = true)); error = context.getString(R.string.saved_to_vault) }.onFailure { error = it.message } } }, Modifier.weight(1f)) { Text(stringResource(R.string.lock_in_vault)) }
            }
            Text(stringResource(R.string.quick_handoff), style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("tool/status-splitter" to R.string.status_splitter, "tool/video-compressor" to R.string.video_compressor, "tool/audio-extractor" to R.string.audio_extractor, "tool/vertical-blur" to R.string.vertical_blur, "tool/quick-edit" to R.string.quick_edit, "tool/frame-grabber" to R.string.frame_grabber, "tool/sticker-maker" to R.string.sticker_maker, "tool/voice-tools" to R.string.voice_tools, "vault" to R.string.vault).forEach { (route, label) -> item { AssistChip(onClick = { onOpenTool(route, MediaStoreSaver.shareUriForFile(context, file)) }, label = { Text(stringResource(label)) }) } } }
        }
        Spacer(Modifier.height(8.dp)); com.reelkit.app.ads.AdBannerSlot()
    }
    if (accepted == true && initialUrl != null && !busy && output == null && error == null) LaunchedEffect(initialUrl) { checkAndFetch(initialUrl) }
    if (accepted == false) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.ownership)) }, text = { Text(stringResource(R.string.ownership_detail)) }, confirmButton = { TextButton(onClick = { scope.launch { container.preferences.setDisclaimerAccepted(true); accepted = true } }) { Text(stringResource(R.string.disclaimer_accept)) } })
    if (collectionDialog && output != null) AlertDialog(onDismissRequest = { collectionDialog = false }, title = { Text(stringResource(R.string.save_to_collection)) }, text = { Column { collections.forEach { collection -> TextButton(onClick = { scope.launch { val f = output!!; val saved = persistForLibrary(context, f); container.database.mediaDao().upsert(MediaItemEntity(title = saved.nameWithoutExtension, uriString = Uri.fromFile(saved).toString(), filePath = saved.absolutePath, mediaType = if (saved.extension == "m4a") MediaType.AUDIO else MediaType.VIDEO, sourceTool = "public_link", sizeBytes = saved.length(), collectionId = collection.id)); collectionDialog = false } }) { Text(collection.name) } } } }, confirmButton = { TextButton(onClick = { scope.launch { val f = output!!; val saved = persistForLibrary(context, f); container.database.mediaDao().upsert(MediaItemEntity(title = saved.nameWithoutExtension, uriString = Uri.fromFile(saved).toString(), filePath = saved.absolutePath, mediaType = if (saved.extension == "m4a") MediaType.AUDIO else MediaType.VIDEO, sourceTool = "public_link", sizeBytes = saved.length())); collectionDialog = false } }) { Text(stringResource(R.string.save)) } })
    fallbackUrl?.let { target -> WebViewSnifferDialog(target, onCaptured = { mediaUrl -> fallbackUrl = null; checkAndFetch(mediaUrl) }, onDismiss = { fallbackUrl = null }) }
}

private suspend fun persistForLibrary(context: android.content.Context, source: File): File = withContext(Dispatchers.IO) {
    val directory = File(context.filesDir, "library").apply { mkdirs() }; val target = File(directory, source.name); source.copyTo(target, overwrite = true); target
}
