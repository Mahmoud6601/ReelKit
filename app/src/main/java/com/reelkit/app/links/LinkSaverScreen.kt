package com.reelkit.app.links

import android.app.Activity
import android.content.ClipboardManager
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.R
import com.reelkit.app.ads.AdManager
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.media.rememberMediaSavePermissionGate
import com.reelkit.app.tools.Media3Export
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.FixedHeightAdBannerSlot
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.components.localizedCollectionName
import com.reelkit.app.vault.VaultCrypto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun LinkSaverScreen(
    container: AppContainer,
    initialUrl: String? = null,
    onBack: () -> Unit = {},
    onOpenTool: (String, Uri) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var url by remember { mutableStateOf(initialUrl.orEmpty()) }
    var output by remember { mutableStateOf<File?>(null) }
    var progress by remember { mutableStateOf<DownloadProgress?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(false) }
    var fallbackUrl by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var collectionDialog by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val prefs by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = null as UserPreferences?)
    val accepted = prefs?.disclaimerAccepted
    val collections by container.database.collectionDao().observeAll().collectAsStateWithLifecycle(emptyList())
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }

    LaunchedEffect(initialUrl) {
        initialUrl?.let {
            job?.cancel()
            url = it
            output = null
            error = null
            blocked = false
            if (PlatformPolicyGuard.check(it) == LinkCheckResult.BlockedYouTube) {
                blocked = true
                error = context.getString(R.string.youtube_policy_message)
            }
        }
    }

    suspend fun streamToFile(
        mediaUrl: String,
        audioUrl: String?,
        referer: String?,
        cookies: String?,
        userAgent: String?,
        mediaKind: ExtractedMediaKind,
    ) {
        val allowedExts = setOf("mp4", "webm", "m4a", "mov", "jpg", "jpeg", "png", "webp", "gif")
        val defaultExt = when (mediaKind) {
            ExtractedMediaKind.IMAGE -> "jpg"
            ExtractedMediaKind.AUDIO -> "m4a"
            ExtractedMediaKind.VIDEO -> "mp4"
        }
        val ext = mediaUrl.substringBefore('?').substringAfterLast('.', defaultExt).lowercase()
            .let { if (it in allowedExts) it else defaultExt }
        val downloadDir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val rawFile = File(downloadDir, "reelkit_${System.currentTimeMillis()}.$ext")
        val downloader = StreamingDownloader()
        downloader.download(mediaUrl, rawFile, referer = referer, cookies = cookies, userAgent = userAgent)
            .collect { progress = it }

        val detectedExt = withContext(Dispatchers.IO) { MediaMagicValidator.detectExtension(rawFile, ext) }
        val normalizedFile = if (detectedExt != ext && detectedExt in allowedExts) {
            File(downloadDir, "${rawFile.nameWithoutExtension}.$detectedExt").let { target ->
                if (rawFile.renameTo(target)) target else rawFile
            }
        } else {
            rawFile
        }

        val finalFile = if (audioUrl != null && mediaKind == ExtractedMediaKind.VIDEO) {
            val tempAudio = File(downloadDir, "reelkit_audio_${System.currentTimeMillis()}.mp4")
            val muxed = File(downloadDir, "reelkit_muxed_${System.currentTimeMillis()}.mp4")
            runCatching {
                downloader.download(audioUrl, tempAudio, referer = referer, cookies = cookies, userAgent = userAgent).collect { }
                val validation = withContext(Dispatchers.IO) { MediaValidator.inspect(context, Uri.fromFile(normalizedFile)) }
                val durMs = (validation as? MediaValidationResult.Valid)?.info?.durationMs ?: 60_000L
                Media3Export.replaceAudio(context, Uri.fromFile(normalizedFile), Uri.fromFile(tempAudio), durMs, muxed)
                normalizedFile.delete()
                muxed
            }.getOrElse {
                muxed.delete()
                normalizedFile
            }.also {
                tempAudio.delete()
            }
        } else {
            normalizedFile
        }
        output = finalFile
        progress = null
    }

    fun launchWithDownloadErrorHandling(block: suspend () -> Unit) {
        blocked = false
        error = null
        output = null
        progress = null
        busy = true
        job?.cancel()
        job = scope.launch {
            try {
                block()
            } catch (_: SecurityException) {
                blocked = true
                error = context.getString(R.string.youtube_policy_message)
            } catch (t: Throwable) {
                if (t !is CancellationException) {
                    error = if (t.message == "Not enough storage space") {
                        context.getString(R.string.not_enough_storage_space)
                    } else {
                        t.message ?: context.getString(R.string.download_failed)
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    fun downloadDirectMedia(captured: CapturedMedia) {
        if (PlatformPolicyGuard.isBlockedUrl(captured.url)) {
            blocked = true
            error = context.getString(R.string.youtube_policy_message)
            return
        }
        launchWithDownloadErrorHandling {
            streamToFile(
                mediaUrl = captured.url,
                audioUrl = null,
                referer = captured.referer,
                cookies = captured.cookies,
                userAgent = captured.userAgent,
                mediaKind = captured.mediaKind,
            )
        }
    }

    fun checkAndFetch(candidate: String, referer: String? = null, cookies: String? = null) {
        when (val check = PlatformPolicyGuard.check(candidate)) {
            LinkCheckResult.BlockedYouTube -> {
                blocked = true
                error = context.getString(R.string.youtube_policy_message)
                output = null
            }
            LinkCheckResult.Invalid -> {
                blocked = false
                error = context.getString(R.string.invalid_link)
                output = null
            }
            is LinkCheckResult.Allowed -> {
                launchWithDownloadErrorHandling {
                    val extracted = PublicLinkExtractor.extract(check.url, check.platform).getOrThrow()
                    if (extracted.fallbackRequired) {
                        fallbackUrl = check.url
                        return@launchWithDownloadErrorHandling
                    }
                    val mediaUrl = extracted.mediaUrl.ifBlank { error(context.getString(R.string.media_not_found)) }
                    streamToFile(
                        mediaUrl = mediaUrl,
                        audioUrl = extracted.audioUrl,
                        referer = extracted.referer ?: referer ?: check.url,
                        cookies = extracted.cookies ?: cookies,
                        userAgent = extracted.userAgent,
                        mediaKind = extracted.mediaKind,
                    )
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ReelKitTopBar(stringResource(R.string.link_saver), onBack)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StudioCard {
                    Text(stringResource(R.string.link_saver_sub), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.paste_link_hint)) }, minLines = 2)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val clip = context.getSystemService(ClipboardManager::class.java)
                                    ?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                clip?.let { text -> url = PlatformPolicyGuard.extractFirstUrl(text) ?: text }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.paste))
                        }
                        OutlinedButton(
                            onClick = { url = ""; error = null; blocked = false },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.clear))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    StudioPrimaryButton(
                        text = stringResource(R.string.check_fetch),
                        onClick = { checkAndFetch(url) },
                        enabled = url.isNotBlank() && !busy,
                    )
                }
                if (busy) {
                    StudioCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.downloading))
                            LinearProgressIndicator(progress = { (progress?.percent ?: 0) / 100f }, modifier = Modifier.fillMaxWidth())
                            Text(if ((progress?.totalBytes ?: 0) > 0) "${progress!!.bytesRead / 1024} / ${progress!!.totalBytes / 1024} KB" else "${progress?.bytesRead ?: 0} B")
                            TextButton(
                                onClick = { job?.cancel(); busy = false },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.cancel)) }
                        }
                    }
                }
                error?.let {
                    StudioCard {
                        Text(it, color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!blocked && !busy && url.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { checkAndFetch(url) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.retry)) }
                                val checked = PlatformPolicyGuard.check(url)
                                if (checked is LinkCheckResult.Allowed) {
                                    TextButton(
                                        onClick = { fallbackUrl = checked.url },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(stringResource(R.string.webview_open_page)) }
                                }
                            }
                        }
                    }
                }
                if (output == null && !busy && error == null) {
                    EmptyStateCard(
                        title = stringResource(R.string.link_saver_empty_title),
                        detail = stringResource(R.string.link_saver_empty_hint),
                        icon = Icons.Rounded.Download,
                    )
                }
                output?.let { file ->
                    val extLower = file.extension.lowercase()
                    val isImage = extLower in setOf("jpg", "jpeg", "png", "webp", "gif")
                    val isAudio = extLower == "m4a"
                    if (isImage) {
                        StudioCard {
                            AsyncImage(
                                model = file,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 200.dp, max = 380.dp)
                                    .clip(RoundedCornerShape(16.dp)),
                            )
                        }
                    } else {
                        VideoPlayerCard(Uri.fromFile(file))
                    }
                    Button(
                        onClick = {
                            runWithStorageSavePermission {
                                scope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            val kind = when {
                                                isImage -> SavedMediaKind.IMAGE
                                                isAudio -> SavedMediaKind.AUDIO
                                                else -> SavedMediaKind.VIDEO
                                            }
                                            val meta = if (!isImage) {
                                                MediaValidator.inspect(context, Uri.fromFile(file)) as? MediaValidationResult.Valid
                                            } else null
                                            MediaStoreSaver.save(
                                                context, file, kind, "public_link",
                                                durationMs = meta?.info?.durationMs,
                                                width = meta?.info?.width,
                                                height = meta?.info?.height,
                                            )
                                        }
                                        (context as? Activity)?.let { AdManager.maybeShowInterstitial(it) }
                                        snackbarHostState.showSnackbar(context.getString(R.string.saved_to_gallery))
                                    }.onFailure { error = it.message }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.save_to_gallery)) }
                    OutlinedButton(onClick = { collectionDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.save_to_collection))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                runCatching {
                                    val shareUri = MediaStoreSaver.prepareShareUri(context, file)
                                    val shareMime = when {
                                        isImage -> "image/*"
                                        isAudio -> "audio/*"
                                        else -> "video/*"
                                    }
                                    AdManager.showInterstitialBeforeAction(context) {
                                        MediaStoreSaver.shareFile(context, shareUri, shareMime)
                                    }
                                }.onFailure { error = it.message }
                            }
                        }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.share)) }
                        OutlinedButton(onClick = {
                            scope.launch {
                                runCatching {
                                    val ext = file.extension.ifBlank { if (isImage) "jpg" else "mp4" }
                                    val encrypted = com.reelkit.app.vault.runWithVaultAuth(context) {
                                        withContext(Dispatchers.IO) {
                                            File(context.filesDir, "vault/download_${System.currentTimeMillis()}.$ext.rkv").also {
                                                it.parentFile?.mkdirs()
                                                File(it.parentFile, ".nomedia").createNewFile()
                                                VaultCrypto.encrypt(file, it, context)
                                            }
                                        }
                                    }
                                    try {
                                        container.database.mediaDao().upsert(
                                            MediaItemEntity(
                                                title = file.nameWithoutExtension,
                                                uriString = Uri.fromFile(encrypted).toString(),
                                                filePath = encrypted.absolutePath,
                                                mediaType = when {
                                                    isImage -> MediaType.IMAGE
                                                    isAudio -> MediaType.AUDIO
                                                    else -> MediaType.VIDEO
                                                },
                                                sourceTool = "public_link",
                                                sizeBytes = file.length(),
                                                isInVault = true,
                                            ),
                                        )
                                    } catch (t: Throwable) {
                                        withContext(Dispatchers.IO) { encrypted.delete() }
                                        throw t
                                    }
                                    withContext(Dispatchers.IO) { file.delete() }
                                    output = null
                                    snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
                                }.onFailure { error = it.message }
                            }
                        }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.lock_in_vault)) }
                    }
                    Text(stringResource(R.string.quick_handoff), style = MaterialTheme.typography.titleMedium)
                    val handoffRoutes = if (isImage) {
                        listOf("vault" to R.string.vault)
                    } else {
                        listOf(
                            "tool/status-splitter" to R.string.status_splitter,
                            "tool/video-compressor" to R.string.video_compressor,
                            "tool/audio-extractor" to R.string.audio_extractor,
                            "tool/vertical-blur" to R.string.vertical_blur,
                            "tool/quick-edit" to R.string.quick_edit,
                            "tool/frame-grabber" to R.string.frame_grabber,
                            "tool/sticker-maker" to R.string.sticker_maker,
                            "tool/voice-tools" to R.string.voice_tools,
                            "vault" to R.string.vault,
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        handoffRoutes.forEach { (route, label) ->
                            item {
                                AssistChip(
                                    onClick = { scope.launch { onOpenTool(route, MediaStoreSaver.prepareShareUri(context, file)) } },
                                    label = { Text(stringResource(label)) },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            FixedHeightAdBannerSlot()
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp))
    }

    if (accepted == false) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.ownership)) },
            text = { Text(stringResource(R.string.ownership_detail)) },
            confirmButton = {
                TextButton(onClick = { scope.launch { container.preferences.setDisclaimerAccepted(true) } }) {
                    Text(stringResource(R.string.disclaimer_accept))
                }
            },
        )
    }
    if (collectionDialog && output != null) {
        AlertDialog(
            onDismissRequest = { collectionDialog = false },
            title = { Text(stringResource(R.string.save_to_collection)) },
            text = {
                Column {
                    collections.forEach { collection ->
                        TextButton(onClick = {
                            scope.launch {
                                val f = output!!
                                val saved = persistForLibrary(context, f)
                                val savedExt = saved.extension.lowercase()
                                val savedType = when {
                                    savedExt in setOf("jpg", "jpeg", "png", "webp", "gif") -> MediaType.IMAGE
                                    savedExt == "m4a" -> MediaType.AUDIO
                                    else -> MediaType.VIDEO
                                }
                                container.database.mediaDao().upsert(
                                    MediaItemEntity(
                                        title = saved.nameWithoutExtension,
                                        uriString = Uri.fromFile(saved).toString(),
                                        filePath = saved.absolutePath,
                                        mediaType = savedType,
                                        sourceTool = "public_link",
                                        sizeBytes = saved.length(),
                                        collectionId = collection.id,
                                    ),
                                )
                                collectionDialog = false
                                snackbarHostState.showSnackbar(context.getString(R.string.saved_to_collection))
                            }
                        }) { Text(localizedCollectionName(collection)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val f = output!!
                        val saved = persistForLibrary(context, f)
                        val savedExt = saved.extension.lowercase()
                        val savedType = when {
                            savedExt in setOf("jpg", "jpeg", "png", "webp", "gif") -> MediaType.IMAGE
                            savedExt == "m4a" -> MediaType.AUDIO
                            else -> MediaType.VIDEO
                        }
                        container.database.mediaDao().upsert(
                            MediaItemEntity(
                                title = saved.nameWithoutExtension,
                                uriString = Uri.fromFile(saved).toString(),
                                filePath = saved.absolutePath,
                                mediaType = savedType,
                                sourceTool = "public_link",
                                sizeBytes = saved.length(),
                            ),
                        )
                        collectionDialog = false
                        snackbarHostState.showSnackbar(context.getString(R.string.saved_to_collection))
                    }
                }) { Text(stringResource(R.string.save)) }
            },
        )
    }
    fallbackUrl?.let { target ->
        WebViewSnifferDialog(
            url = target,
            onCaptured = { captured ->
                fallbackUrl = null
                downloadDirectMedia(captured)
            },
            onBlockedYouTube = {
                fallbackUrl = null
                blocked = true
                error = context.getString(R.string.youtube_policy_message)
            },
            onDismiss = {
                fallbackUrl = null
                if (output == null && !busy && error == null) {
                    error = context.getString(R.string.webview_fallback_message)
                }
            },
        )
    }
}

private suspend fun persistForLibrary(context: android.content.Context, source: File): File = withContext(Dispatchers.IO) {
    val directory = File(context.filesDir, "library").apply { mkdirs() }
    val target = File(directory, source.name)
    source.copyTo(target, overwrite = true)
    target
}
