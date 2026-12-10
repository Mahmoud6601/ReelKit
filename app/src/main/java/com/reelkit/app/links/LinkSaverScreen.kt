package com.reelkit.app.links

import com.reelkit.app.vault.VaultIntakeItem
import com.reelkit.app.vault.VaultIntakeManifest
import com.reelkit.app.vault.writeVaultIntakeManifest
import android.app.Activity
import android.content.ClipboardManager
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.ui.components.rememberVideoImageLoader
import coil.compose.AsyncImage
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
import com.reelkit.app.ui.components.formatUserFacingError
import com.reelkit.app.ui.components.StudioChoiceChip
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.components.localizedCollectionName
import com.reelkit.app.ui.theme.ReelKitPalette
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.VaultThumbnails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal suspend fun <T> stagePostSlides(items: List<T>, download: suspend (T) -> File): List<File> {
    val postSlides = mutableListOf<File>()
    try {
        items.forEach { slide -> postSlides.add(download(slide)) }
    } catch (t: Throwable) {
        postSlides.forEach { it.delete() }
        throw t
    }
    return postSlides
}

internal fun readRawDurationMs(normalizedFile: File): Long {
    val retrieved = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(normalizedFile.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } finally { retriever.release() }
    }.getOrNull()?.takeIf { it > 0L }
    if (retrieved != null) return retrieved
    return runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(normalizedFile.absolutePath)
            (0 until extractor.trackCount).mapNotNull { index ->
                runCatching {
                    val format = extractor.getTrackFormat(index)
                    if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000L else null
                }.getOrNull()
            }.maxOrNull()
        } finally { extractor.release() }
    }.getOrNull()?.takeIf { it > 0L } ?: 600_000L
}

internal class InitialUrlConsumer {
    private val handled = mutableSetOf<String>()

    fun consumeInitialUrlIfNeeded(initialUrl: String?, consume: (String) -> Unit): Boolean {
        if (initialUrl.isNullOrBlank() || !handled.add(initialUrl)) return false
        consume(initialUrl)
        return true
    }
}

class LinkSaverViewModel(context: android.content.Context) : androidx.lifecycle.ViewModel() {
    private val context = context.applicationContext
    internal val initialUrlConsumer = InitialUrlConsumer()
    var url by mutableStateOf("")
    var output by mutableStateOf<File?>(null)
    var outputQualityLabel by mutableStateOf<String?>(null)
    var progress by mutableStateOf<DownloadProgress?>(null)
    var batchProgress by mutableStateOf<Pair<Int, Int>?>(null)
    var batchOutputs by mutableStateOf<List<File>>(emptyList())
    var batchSavedToLibrary by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var blocked by mutableStateOf(false)
    var fallbackUrl by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var collectionDialog by mutableStateOf(false)
    var job by mutableStateOf<Job?>(null)

    var profileTarget by mutableStateOf<ProfileLinkTarget?>(null)
    var profileBundle by mutableStateOf<ProfileBundle?>(null)
    var selectedSection by mutableStateOf(ProfileSection.AVATAR)
    var selectedHighlight by mutableStateOf<HighlightTrayItem?>(null)
    var activeHighlightItems by mutableStateOf<List<SelectableMediaItem>>(emptyList())
    var highlightLoading by mutableStateOf(false)
    var multiItems by mutableStateOf<List<SelectableMediaItem>>(emptyList())
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
    var showInstagramLogin by mutableStateOf(false)

    suspend fun downloadSingleToFile(
        mediaUrl: String,
        audioUrl: String?,
        referer: String?,
        cookies: String?,
        userAgent: String?,
        mediaKind: ExtractedMediaKind,
        progressiveFallbackUrl: String? = null,
    ): File {
        val allowedExts = setOf("mp4", "webm", "m4a", "mov", "jpg", "jpeg", "png", "webp", "gif")
        val defaultExt = when (mediaKind) {
            ExtractedMediaKind.IMAGE -> "jpg"
            ExtractedMediaKind.AUDIO -> "m4a"
            ExtractedMediaKind.VIDEO -> "mp4"
        }
        val ext = mediaUrl.substringBefore('?').substringAfterLast('.', defaultExt).lowercase()
            .let { if (it in allowedExts) it else defaultExt }
        val downloadDir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val rawFile = File(downloadDir, "reelkit_${System.currentTimeMillis()}_${mediaUrl.hashCode().toUInt()}.$ext")
        var stagedFile = rawFile
        try {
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

            stagedFile = normalizedFile
            if (audioUrl != null && mediaKind == ExtractedMediaKind.VIDEO && !FastMp4Muxer.hasAudioTrack(normalizedFile)) {
                val tempAudio = File(downloadDir, "reelkit_audio_${System.currentTimeMillis()}.mp4")
                val muxed = File(downloadDir, "reelkit_muxed_${System.currentTimeMillis()}.mp4")
                return try {
                    downloader.download(audioUrl, tempAudio, referer = referer, cookies = cookies, userAgent = userAgent).collect { }
                    runCatching {
                        withContext(Dispatchers.IO) { FastMp4Muxer.muxVideoAndAudio(normalizedFile, tempAudio, muxed) }
                    }.recoverCatching {
                        if (it is CancellationException) throw it
                        val durMs = withContext(Dispatchers.IO) { readRawDurationMs(normalizedFile) }
                        Media3Export.replaceAudio(context, Uri.fromFile(normalizedFile), Uri.fromFile(tempAudio), durMs, muxed)
                        muxed
                    }.getOrThrow().also {
                        normalizedFile.delete()
                    }
                } catch (t: Throwable) {
                    muxed.delete()
                    normalizedFile.delete()
                    if (t is CancellationException) throw t
                    if (!progressiveFallbackUrl.isNullOrBlank()) {
                        downloadSingleToFile(progressiveFallbackUrl, null, referer, cookies, userAgent, mediaKind)
                    } else throw IllegalStateException(context.getString(R.string.download_failed), t)
                } finally {
                    tempAudio.delete()
                }
            }
            return normalizedFile
        } catch (failure: Throwable) {
            rawFile.delete()
            stagedFile.delete()
            throw failure
        }
    }

    fun launchWithDownloadErrorHandling(clearPicker: Boolean = false, block: suspend () -> Unit) {
        blocked = false
        error = null
        output = null
        outputQualityLabel = null
        batchOutputs = emptyList()
        batchSavedToLibrary = false
        batchProgress = null
        progress = null
        if (clearPicker) {
            profileBundle = null
            multiItems = emptyList()
            selectedIds = emptySet()
            selectedHighlight = null
            activeHighlightItems = emptyList()
        }
        busy = true
        job?.cancel()
        job = viewModelScope.launch {
            try {
                block()
            } catch (t: SecurityException) {
                blocked = t.message?.contains("YouTube", ignoreCase = true) == true
                val rawMessage = if (blocked) context.getString(R.string.youtube_policy_message) else t.message
                error = formatUserFacingError(context, rawMessage, t, R.string.download_failed)
            } catch (t: Throwable) {
                if (t !is CancellationException) {
                    error = if (t is ProfileNotFoundException) context.getString(R.string.profile_not_found)
                    else formatUserFacingError(context, t.message, t, R.string.download_failed)
                }
            } finally {
                busy = false
                batchProgress = null
            }
        }
    }

    fun downloadDirectMedia(captured: CapturedMedia) {
        if (PlatformPolicyGuard.isBlockedUrl(captured.url)) {
            blocked = true
            error = context.getString(R.string.youtube_policy_message)
            return
        }
        launchWithDownloadErrorHandling(clearPicker = false) {
            output = downloadSingleToFile(
                mediaUrl = captured.url,
                audioUrl = null,
                referer = captured.referer,
                cookies = captured.cookies,
                userAgent = captured.userAgent,
                mediaKind = captured.mediaKind,
            )
            progress = null
        }
    }

    fun loadProfile(target: ProfileLinkTarget) {
        profileTarget = target
        launchWithDownloadErrorHandling(clearPicker = true) {
            val cookies = if (target.platform == LinkPlatform.INSTAGRAM) ProfileMediaExtractor.readLocalInstagramCookies() else null
            val bundle = ProfileMediaExtractor.extractProfile(target, cookies).getOrThrow()
            profileBundle = bundle
            selectedSection = bundle.initialSection
            if (bundle.directHighlightId != null && bundle.highlights.isNotEmpty()) {
                selectedHighlight = bundle.highlights.first()
                activeHighlightItems = bundle.stories
            }
        }
    }

    fun downloadSelectedItems(itemsToFetch: List<SelectableMediaItem>) {
        if (itemsToFetch.isEmpty()) return
        launchWithDownloadErrorHandling(clearPicker = false) {
            val downloaded = mutableListOf<File>()
            var lastQuality: String? = null
            var succeededPosts = 0
            var failedPosts = 0
            try {
                itemsToFetch.forEachIndexed { idx, item ->
                    batchProgress = (idx + 1) to itemsToFetch.size
                    runCatching {
                        var mUrl = item.mediaUrl
                        var aUrl: String? = null
                        var progressive: String? = null
                        var ref = item.referer
                        var ck = item.cookies
                        var ua = item.userAgent
                        var kind = item.mediaKind
                        var qLabel = item.qualityLabel

                        if (item.needsPostExtraction && !item.postUrl.isNullOrBlank()) {
                            val check = PlatformPolicyGuard.check(item.postUrl)
                            if (check is LinkCheckResult.Allowed) {
                                val ext = PublicLinkExtractor.extract(check.url, check.platform).getOrNull()
                                if (ext == null || ext.fallbackRequired || ext.mediaUrl.isBlank() || (item.mediaKind == ExtractedMediaKind.VIDEO && ext.mediaKind != ExtractedMediaKind.VIDEO)) {
                                    if (itemsToFetch.size == 1) { fallbackUrl = item.postUrl; return@launchWithDownloadErrorHandling }
                                    error(context.getString(R.string.download_failed))
                                }
                                if (ext.items.size > 1) {
                                    val postSlides = stagePostSlides(ext.items) { slide ->
                                        downloadSingleToFile(slide.mediaUrl, null, slide.referer, slide.cookies, slide.userAgent, slide.mediaKind)
                                    }
                                    downloaded.addAll(postSlides)
                                    succeededPosts++
                                    return@forEachIndexed
                                }
                                if (!ext.fallbackRequired && ext.mediaUrl.isNotBlank()) {
                                    mUrl = ext.mediaUrl
                                    aUrl = ext.audioUrl
                                    progressive = ext.progressiveFallbackUrl
                                    ref = ext.referer ?: ref
                                    ck = ext.cookies ?: ck
                                    ua = ext.userAgent ?: ua
                                    kind = ext.mediaKind
                                    qLabel = ext.qualityLabel ?: qLabel
                                }
                            }
                        }
                        val savedFile = downloadSingleToFile(mUrl, aUrl, ref, ck, ua, kind, progressive)
                        downloaded.add(savedFile)
                        lastQuality = qLabel
                        succeededPosts++
                    }.onFailure {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        if (itemsToFetch.size == 1) throw it
                        failedPosts++
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                downloaded.forEach { it.delete() }
                throw cancelled
            }
            if (failedPosts > 0) {
                error = if (downloaded.isNotEmpty()) context.getString(R.string.saved_partial_error, succeededPosts, itemsToFetch.size)
                else context.getString(R.string.download_failed)
            }
            if (downloaded.size == 1) {
                output = downloaded.first()
                outputQualityLabel = lastQuality
            } else {
                batchOutputs = downloaded
                output = downloaded.firstOrNull()
                outputQualityLabel = lastQuality
            }
            progress = null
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
                profileTarget = null
                launchWithDownloadErrorHandling(clearPicker = true) {
                    val facebookPostShare = check.platform == LinkPlatform.FACEBOOK && Regex("""^/share/[rvp](?:/|$)""", RegexOption.IGNORE_CASE).containsMatchIn(Uri.parse(check.url).path.orEmpty())
                    val resolved = if (!facebookPostShare && Regex("""(vt\.tiktok\.com|vm\.tiktok\.com|tiktok\.com/t/|pin\.it/|redd\.it/|t\.co/|bit\.ly/|tinyurl\.com/|fb\.watch/|l\.facebook\.com/|/share/|/s/)""", RegexOption.IGNORE_CASE).containsMatchIn(check.url)) PublicLinkExtractor.resolveRedirectUrl(check.url) else check.url
                    val finalCheck = PlatformPolicyGuard.check(resolved)
                    when (finalCheck) {
                        LinkCheckResult.BlockedYouTube -> { blocked = true; error = context.getString(R.string.youtube_policy_message); return@launchWithDownloadErrorHandling }
                        LinkCheckResult.Invalid -> { error = context.getString(R.string.invalid_link); return@launchWithDownloadErrorHandling }
                        is LinkCheckResult.Allowed -> Unit
                    }
                    val profTarget = ProfileMediaExtractor.detectProfileTarget(finalCheck.url, finalCheck.platform)
                    if (profTarget != null) {
                        profileTarget = profTarget
                        profileBundle = ProfileMediaExtractor.extractProfile(profTarget, if (finalCheck.platform == LinkPlatform.INSTAGRAM) ProfileMediaExtractor.readLocalInstagramCookies() else null).getOrThrow()
                        selectedSection = profileBundle!!.initialSection
                        if (profileBundle!!.directHighlightId != null && profileBundle!!.highlights.isNotEmpty()) { selectedHighlight = profileBundle!!.highlights.first(); activeHighlightItems = profileBundle!!.stories }
                        return@launchWithDownloadErrorHandling
                    }
                    val extracted = PublicLinkExtractor.extract(finalCheck.url, finalCheck.platform).getOrThrow()
                    if (extracted.fallbackRequired) {
                        error = context.getString(R.string.webview_fallback_message)
                        fallbackUrl = resolved
                        return@launchWithDownloadErrorHandling
                    }
                    if (extracted.items.size > 1) {
                        multiItems = extracted.items
                        selectedIds = extracted.items.map { it.id }.toSet()
                        return@launchWithDownloadErrorHandling
                    }
                    val mediaUrl = extracted.mediaUrl.ifBlank { error(context.getString(R.string.media_not_found)) }
                    output = downloadSingleToFile(
                        mediaUrl = mediaUrl,
                        audioUrl = extracted.audioUrl,
                        referer = extracted.referer ?: referer ?: check.url,
                        cookies = extracted.cookies ?: cookies,
                        userAgent = extracted.userAgent,
                        mediaKind = extracted.mediaKind,
                        progressiveFallbackUrl = extracted.progressiveFallbackUrl,
                    )
                    outputQualityLabel = extracted.qualityLabel
                    progress = null
                }
            }
        }
    }

    fun openInitialUrl(value: String) {
        url = value
        checkAndFetch(value)
    }

    fun loadHighlight(tray: HighlightTrayItem, cookies: String) {
        selectedHighlight = tray
        selectedIds = emptySet()
        highlightLoading = true
        viewModelScope.launch {
            try {
                activeHighlightItems = ProfileMediaExtractor.fetchInstagramHighlightItems(tray.id, cookies).getOrDefault(emptyList())
            } finally {
                highlightLoading = false
            }
        }
    }
}

@Composable
fun LinkSaverScreen(
    container: AppContainer,
    initialUrl: String? = null,
    onBack: () -> Unit = {},
    onOpenTool: (String, Uri) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val model: LinkSaverViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
        factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return LinkSaverViewModel(context.applicationContext) as T
            }
        },
    )
    with(model) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var hasIgSession by remember { mutableStateOf(ProfileMediaExtractor.hasInstagramSession()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                output = output?.takeIf { it.isFile }
                batchOutputs = batchOutputs.filter { it.isFile }
                hasIgSession = ProfileMediaExtractor.hasInstagramSession()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(profileBundle?.isLoggedIn) {
        hasIgSession = ProfileMediaExtractor.hasInstagramSession()
    }
    fun onInstagramSessionEstablished() {
        showInstagramLogin = false
        hasIgSession = ProfileMediaExtractor.hasInstagramSession()
        error = null
        when {
            profileTarget != null -> loadProfile(profileTarget!!)
            url.isNotBlank() -> checkAndFetch(url)
        }
    }
    val prefs by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = null as UserPreferences?)
    val accepted = prefs?.disclaimerAccepted
    val collections by container.database.collectionDao().observeAll().collectAsStateWithLifecycle(emptyList())
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }

    fun persistBatch(inVault: Boolean) {
        scope.launch {
            runCatching {
                if (inVault && container.preferences.preferences.first().vaultPinHash == null) {
                    val manifest = withContext(Dispatchers.IO) { writeVaultIntakeManifest(context, batchOutputs.map { VaultIntakeItem(Uri.fromFile(it).toString(), listOf(it.absolutePath)) }) }
                    onOpenTool("vault", Uri.fromFile(manifest))
                    return@launch
                }
                batchOutputs.forEach { file ->
                    val type = when (file.extension.lowercase()) {
                        "jpg", "jpeg", "png", "webp", "gif" -> MediaType.IMAGE
                        "m4a", "mp3", "ogg", "wav" -> MediaType.AUDIO
                        else -> MediaType.VIDEO
                    }
                    val target = if (inVault) com.reelkit.app.vault.runWithVaultAuth(context) {
                        withContext(Dispatchers.IO) {
                            File(context.filesDir, "vault/${System.nanoTime()}_${file.name}.rkv").also { encrypted ->
                                encrypted.parentFile?.mkdirs()
                                File(encrypted.parentFile, ".nomedia").createNewFile()
                                VaultCrypto.encrypt(file, encrypted, context)
                                if (type != MediaType.AUDIO) VaultThumbnails.generateThumbnail(context, file, encrypted, isVideo = type == MediaType.VIDEO)
                            }
                        }
                    } else persistForLibrary(context, file)
                    try {
                        container.database.mediaDao().upsert(MediaItemEntity(title = file.nameWithoutExtension, uriString = Uri.fromFile(target).toString(), filePath = target.absolutePath, mediaType = type, sourceTool = "public_link", sizeBytes = file.length(), isInVault = inVault))
                    } catch (t: Throwable) {
                        target.delete()
                        if (inVault) VaultThumbnails.thumbFileFor(context.filesDir, target).delete()
                        throw t
                    }
                }
                if (!inVault) batchSavedToLibrary = true
                if (inVault) {
                    batchOutputs.forEach { it.delete() }
                    batchOutputs = emptyList()
                    output = null
                }
                AdManager.maybeShowInterstitial(context)
                snackbarHostState.showSnackbar(context.getString(if (inVault) R.string.saved_to_vault else R.string.saved_to_collection))
            }.onFailure { error = formatUserFacingError(context, it.message, it, R.string.download_failed) }
        }
    }

    LaunchedEffect(initialUrl) {
        initialUrlConsumer.consumeInitialUrlIfNeeded(initialUrl, ::openInitialUrl)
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
                    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.paste_link_hint)) }, minLines = 2)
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
                            onClick = {
                                url = ""
                                error = null
                                blocked = false
                                profileBundle = null
                                profileTarget = null
                                multiItems = emptyList()
                                selectedIds = emptySet()
                                batchOutputs = emptyList()
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.clear))
                        }
                    }
                    StudioPrimaryButton(
                        text = stringResource(R.string.check_fetch),
                        onClick = { checkAndFetch(url) },
                        enabled = url.isNotBlank() && !busy,
                    )
                    val isIgUrl = (PlatformPolicyGuard.check(url) as? LinkCheckResult.Allowed)?.platform == LinkPlatform.INSTAGRAM
                    if (hasIgSession || isIgUrl) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(if (hasIgSession) R.string.instagram_session_active else R.string.instagram_sign_in),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hasIgSession) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton(
                                onClick = {
                                    if (hasIgSession) {
                                        ProfileMediaExtractor.clearLocalInstagramCookies()
                                        hasIgSession = false
                                        when {
                                            profileTarget != null -> loadProfile(profileTarget!!)
                                            url.isNotBlank() -> checkAndFetch(url)
                                        }
                                    } else {
                                        showInstagramLogin = true
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(if (hasIgSession) R.string.instagram_sign_out else R.string.instagram_sign_in))
                            }
                        }
                    }
                }

                if (busy) {
                    StudioCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val batch = batchProgress
                            Text(
                                if (batch != null) stringResource(R.string.downloading_batch_progress, batch.first, batch.second)
                                else stringResource(R.string.downloading),
                            )
                            LinearProgressIndicator(progress = { (progress?.percent ?: 0) / 100f }, modifier = Modifier.fillMaxWidth())
                            Text(if ((progress?.totalBytes ?: 0) > 0) "${progress!!.bytesRead / 1024} / ${progress!!.totalBytes / 1024} KB" else "${progress?.bytesRead ?: 0} B")
                            TextButton(
                                onClick = { job?.cancel(); busy = false; batchProgress = null },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.cancel)) }
                        }
                    }
                }

                error?.let {
                    StudioCard {
                        if ((PlatformPolicyGuard.check(url) as? LinkCheckResult.Allowed)?.platform == LinkPlatform.INSTAGRAM && !ProfileMediaExtractor.hasInstagramSession()) {
                            TextButton(onClick = { showInstagramLogin = true }) { Text(stringResource(R.string.instagram_sign_in)) }
                        }
                        Text(it, color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!blocked && !busy && url.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = { checkAndFetch(url) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.retry)) }
                                val checked = PlatformPolicyGuard.check(url)
                                if (checked is LinkCheckResult.Allowed && ProfileMediaExtractor.detectProfileTarget(checked.url, checked.platform) == null) {
                                    TextButton(
                                        onClick = { fallbackUrl = checked.url },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(stringResource(R.string.webview_open_page)) }
                                }
                            }
                        }
                    }
                }

                // Multi-item Carousel / Slideshow picker when a single link yields multiple items
                if (profileBundle == null && multiItems.isNotEmpty()) {
                    MultiSelectMediaSection(
                        items = multiItems,
                        selectedIds = selectedIds,
                        busy = busy,
                        onToggle = { id ->
                            selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                        },
                        onSelectAll = { selectedIds = multiItems.map { it.id }.toSet() },
                        onClearSelection = { selectedIds = emptySet() },
                        onDownloadSelected = {
                            downloadSelectedItems(multiItems.filter { it.id in selectedIds })
                        },
                    )
                }

                // Profile Picker: Profile Photo, Stories, Highlights, and Posts
                profileBundle?.let { bundle ->
                    StudioCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (!bundle.avatarUrl.isNullOrBlank()) {
                                AsyncImage(imageLoader = rememberVideoImageLoader(),
                                    model = bundle.avatarUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(CircleShape)
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Person, contentDescription = null)
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(bundle.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("@${bundle.username}", modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (bundle.isPrivate) {
                                        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                                            Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Text(stringResource(R.string.private_account_badge), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (bundle.platform == LinkPlatform.INSTAGRAM) {
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = {
                                    if (bundle.isLoggedIn) {
                                        ProfileMediaExtractor.clearLocalInstagramCookies()
                                        hasIgSession = false
                                        when {
                                            profileTarget != null -> loadProfile(profileTarget!!)
                                            url.isNotBlank() -> checkAndFetch(url)
                                        }
                                    } else {
                                        showInstagramLogin = true
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(if (bundle.isLoggedIn) R.string.instagram_sign_out else R.string.instagram_sign_in))
                            }
                        }
                    }

                    val sections = buildList {
                        add(ProfileSection.AVATAR to stringResource(R.string.profile_avatar_tab))
                        if (bundle.platform == LinkPlatform.INSTAGRAM) {
                            val stLabel = stringResource(R.string.profile_stories_tab) + if (bundle.stories.isNotEmpty()) " (${bundle.stories.size})" else ""
                            val hlLabel = stringResource(R.string.profile_highlights_tab) + if (bundle.highlights.isNotEmpty()) " (${bundle.highlights.size})" else ""
                            add(ProfileSection.STORIES to stLabel)
                            add(ProfileSection.HIGHLIGHTS to hlLabel)
                        }
                        if (bundle.posts.isNotEmpty() || bundle.platform in setOf(LinkPlatform.INSTAGRAM, LinkPlatform.TIKTOK, LinkPlatform.REDDIT)) {
                            val pLabel = stringResource(R.string.profile_posts_tab) + if (bundle.posts.isNotEmpty()) " (${bundle.posts.size})" else ""
                            add(ProfileSection.POSTS to pLabel)
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(sections) { (sec, label) ->
                            StudioChoiceChip(
                                label = label,
                                selected = selectedSection == sec,
                                onClick = {
                                    selectedSection = sec
                                    selectedIds = emptySet()
                                },
                            )
                        }
                    }

                    when (selectedSection) {
                        ProfileSection.AVATAR -> {
                            val avatar = bundle.avatarUrl
                            if (avatar.isNullOrBlank()) {
                                EmptyStateCard(
                                    title = stringResource(R.string.media_not_found),
                                    detail = bundle.username,
                                    icon = Icons.Rounded.Person,
                                )
                            } else {
                                StudioCard {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        AsyncImage(imageLoader = rememberVideoImageLoader(),
                                            model = avatar,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.sizeIn(maxWidth = 280.dp, maxHeight = 280.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)),
                                        )
                                    }
                                    if (bundle.platform == LinkPlatform.INSTAGRAM && !bundle.isLoggedIn && ProfileMediaExtractor.avatarResolutionRank(avatar) < 640) {
                                        Text(stringResource(R.string.instagram_hd_avatar_login_hint), style = MaterialTheme.typography.bodySmall)
                                        OutlinedButton(onClick = { showInstagramLogin = true }) { Text(stringResource(R.string.instagram_sign_in)) }
                                    }
                                    StudioPrimaryButton(
                                        text = stringResource(R.string.download_avatar),
                                        enabled = !busy,
                                        onClick = {
                                            downloadSelectedItems(
                                                listOf(
                                                    SelectableMediaItem(
                                                        id = "avatar_${bundle.username}",
                                                        mediaUrl = avatar,
                                                        thumbnailUrl = avatar,
                                                        mediaKind = ExtractedMediaKind.IMAGE,
                                                        qualityLabel = bundle.avatarQualityLabel ?: context.getString(R.string.quality_original),
                                                        referer = when (bundle.platform) {
                                                            LinkPlatform.TIKTOK -> "https://www.tiktok.com/"
                                                            LinkPlatform.FACEBOOK -> "https://www.facebook.com/"
                                                            LinkPlatform.X_TWITTER -> "https://x.com/"
                                                            LinkPlatform.REDDIT -> "https://www.reddit.com/"
                                                            LinkPlatform.PINTEREST -> "https://www.pinterest.com/"
                                                            else -> "https://www.instagram.com/"
                                                        },
                                                        cookies = bundle.sessionCookies,
                                                        userAgent = PublicLinkExtractor.DESKTOP_UA,
                                                    ),
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        ProfileSection.STORIES -> {
                            when {
                                bundle.storiesRequireLogin -> {
                                    InstagramSignInPromptCard(onSignInClick = { showInstagramLogin = true })
                                }
                                bundle.stories.isEmpty() -> {
                                    EmptyStateCard(
                                        title = stringResource(R.string.profile_stories_tab),
                                        detail = stringResource(R.string.no_stories_available),
                                        icon = Icons.Rounded.AutoAwesomeMotion,
                                    )
                                }
                                else -> {
                                    MultiSelectMediaSection(
                                        items = bundle.stories,
                                        selectedIds = selectedIds,
                                        busy = busy,
                                        onToggle = { id -> selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id },
                                        onSelectAll = { selectedIds = bundle.stories.map { it.id }.toSet() },
                                        onClearSelection = { selectedIds = emptySet() },
                                        onDownloadSelected = { downloadSelectedItems(bundle.stories.filter { it.id in selectedIds }) },
                                    )
                                }
                            }
                        }

                        ProfileSection.HIGHLIGHTS -> {
                            when {
                                bundle.highlightsRequireLogin -> {
                                    InstagramSignInPromptCard(onSignInClick = { showInstagramLogin = true })
                                }
                                bundle.highlights.isEmpty() -> {
                                    EmptyStateCard(
                                        title = stringResource(R.string.profile_highlights_tab),
                                        detail = stringResource(R.string.no_highlights_available),
                                        icon = Icons.Rounded.PhotoLibrary,
                                    )
                                }
                                else -> {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        items(bundle.highlights, key = { it.id }) { tray ->
                                            val isSelected = selectedHighlight?.id == tray.id
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                modifier = Modifier
                                                    .width(84.dp)
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .clickable {
                                                        selectedHighlight = tray
                                                        selectedIds = emptySet()
                                                        val ck = bundle.sessionCookies ?: ProfileMediaExtractor.readLocalInstagramCookies()
                                                        if (!ck.isNullOrBlank()) {
                                                            loadHighlight(tray, ck)
                                                        }
                                                    }
                                                    .padding(6.dp),
                                            ) {
                                                AsyncImage(imageLoader = rememberVideoImageLoader(),
                                                    model = tray.coverUrl,
                                                    contentDescription = tray.title,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .size(62.dp)
                                                        .clip(CircleShape)
                                                        .border(
                                                            width = if (isSelected) 2.5.dp else 1.dp,
                                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                                            shape = CircleShape,
                                                        ),
                                                )
                                                Spacer(Modifier.height(4.dp))
                                                Text(
                                                    text = tray.title,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                    if (highlightLoading) {
                                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                            CircularProgressIndicator()
                                        }
                                    } else if (activeHighlightItems.isNotEmpty()) {
                                        MultiSelectMediaSection(
                                            items = activeHighlightItems,
                                            selectedIds = selectedIds,
                                            busy = busy,
                                            onToggle = { id -> selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id },
                                            onSelectAll = { selectedIds = activeHighlightItems.map { it.id }.toSet() },
                                            onClearSelection = { selectedIds = emptySet() },
                                            onDownloadSelected = { downloadSelectedItems(activeHighlightItems.filter { it.id in selectedIds }) },
                                        )
                                    }
                                }
                            }
                        }

                        ProfileSection.POSTS -> {
                            if (bundle.posts.isEmpty()) {
                                EmptyStateCard(
                                    title = stringResource(R.string.profile_posts_tab),
                                    detail = stringResource(if (bundle.isPrivate) R.string.private_profile_posts_unavailable else R.string.no_posts_available),
                                    icon = Icons.Rounded.PhotoLibrary,
                                )
                            } else {
                                MultiSelectMediaSection(
                                    items = bundle.posts,
                                    selectedIds = selectedIds,
                                    busy = busy,
                                    onToggle = { id -> selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id },
                                    onSelectAll = { selectedIds = bundle.posts.map { it.id }.toSet() },
                                    onClearSelection = { selectedIds = emptySet() },
                                    onDownloadSelected = { downloadSelectedItems(bundle.posts.filter { it.id in selectedIds }) },
                                )
                            }
                        }
                    }
                }

                // Batch outputs card when more than 1 file was downloaded
                if (batchOutputs.size > 1) {
                    OutlinedButton(onClick = { persistBatch(false) }, enabled = !busy && !batchSavedToLibrary, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.save_all_to_library)) }
                    OutlinedButton(onClick = { persistBatch(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.lock_all_in_vault)) }
                    StudioCard {
                        Text(
                            text = stringResource(R.string.save_all_to_gallery, batchOutputs.size),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(8.dp))
                        StudioPrimaryButton(
                            text = stringResource(R.string.save_all_to_gallery, batchOutputs.size),
                            onClick = {
                                runWithStorageSavePermission {
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                batchOutputs.forEach { file ->
                                                    val ext = file.extension.lowercase()
                                                    val isImg = ext in setOf("jpg", "jpeg", "png", "webp", "gif")
                                                    val kind = when {
                                                        isImg -> SavedMediaKind.IMAGE
                                                        ext in setOf("m4a", "mp3", "ogg", "wav", "aac", "opus") -> SavedMediaKind.AUDIO
                                                        else -> SavedMediaKind.VIDEO
                                                    }
                                                    val meta = if (!isImg) {
                                                        MediaValidator.inspect(context, Uri.fromFile(file)) as? MediaValidationResult.Valid
                                                    } else null
                                                    MediaStoreSaver.save(
                                                        context, file, kind, "public_link",
                                                        durationMs = meta?.info?.durationMs,
                                                        width = meta?.info?.width,
                                                        height = meta?.info?.height,
                                                    )
                                                }
                                            }
                                            AdManager.maybeShowInterstitial(context)
                                            val allAudio = batchOutputs.all { it.extension.lowercase() in setOf("m4a", "mp3", "ogg", "wav", "aac", "opus") }
                                            snackbarHostState.showSnackbar(context.getString(if (allAudio) R.string.saved_all_to_music else R.string.saved_all_to_gallery, batchOutputs.size))
                                        }.onFailure { error = formatUserFacingError(context, it.message, it, R.string.download_failed) }
                                    }
                                }
                            },
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val files = batchOutputs.toList()
                                        val shareUris = withContext(Dispatchers.IO) { files.map { MediaStoreSaver.prepareShareUri(context, it) } }
                                        val batchMime = when {
                                            files.all { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif") } -> "image/*"
                                            files.all { it.extension.lowercase() in setOf("mp4", "webm", "mkv", "mov", "m4v", "3gp") } -> "video/*"
                                            files.all { it.extension.lowercase() in setOf("m4a", "mp3", "ogg", "wav", "aac", "opus", "flac") } -> "audio/*"
                                            else -> "*/*"
                                        }
                                        AdManager.showInterstitialBeforeAction(context) { MediaStoreSaver.shareFiles(context, shareUris, batchMime) }
                                    }.onFailure { error = formatUserFacingError(context, it.message, it, R.string.download_failed) }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.share_all, batchOutputs.size)) }
                        Spacer(Modifier.height(8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(batchOutputs) { f ->
                                AssistChip(
                                    onClick = { output = f },
                                    label = { Text(f.nameWithoutExtension.takeLast(10)) },
                                )
                            }
                        }
                    }
                }

                if (output == null && !busy && error == null && profileBundle == null && multiItems.isEmpty()) {
                    EmptyStateCard(
                        title = stringResource(R.string.link_saver_empty_title),
                        detail = stringResource(R.string.link_saver_empty_hint),
                        icon = Icons.Rounded.Download,
                    )
                }

                output?.let { file ->
                    val extLower = file.extension.lowercase()
                    val isImage = extLower in setOf("jpg", "jpeg", "png", "webp", "gif")
                    val isAudio = extLower in setOf("m4a", "mp3", "ogg", "wav", "aac", "opus")
                    outputQualityLabel?.let { qLabel ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.HighQuality, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Text(qLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (isImage) {
                        StudioCard {
                            AsyncImage(imageLoader = rememberVideoImageLoader(),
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
                                        AdManager.maybeShowInterstitial(context)
                                        snackbarHostState.showSnackbar(context.getString(if (isAudio) R.string.saved_to_music else R.string.saved_to_gallery))
                                    }.onFailure { error = formatUserFacingError(context, it.message, it, R.string.download_failed) }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(if (isAudio) R.string.save_to_music else R.string.save_to_gallery)) }
                    OutlinedButton(onClick = { collectionDialog = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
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
                                }.onFailure { error = formatUserFacingError(context, it.message, it, R.string.download_failed) }
                            }
                        }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.share)) }
                        OutlinedButton(onClick = {
                            scope.launch {
                                runCatching {
                                    if (container.preferences.preferences.first().vaultPinHash == null) {
                                        val manifest = withContext(Dispatchers.IO) { writeVaultIntakeManifest(context, listOf(VaultIntakeItem(Uri.fromFile(file).toString(), listOf(file.absolutePath)))) }
                                        onOpenTool("vault", Uri.fromFile(manifest))
                                        return@launch
                                    }
                                    val ext = file.extension.ifBlank { if (isImage) "jpg" else "mp4" }
                                    val encrypted = com.reelkit.app.vault.runWithVaultAuth(context) {
                                        withContext(Dispatchers.IO) {
                                            File(context.filesDir, "vault/download_${System.currentTimeMillis()}.$ext.rkv").also {
                                                it.parentFile?.mkdirs()
                                                File(it.parentFile, ".nomedia").createNewFile()
                                                VaultCrypto.encrypt(file, it, context)
                                                if (!isAudio) VaultThumbnails.generateThumbnail(context, file, it, isVideo = !isImage)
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
                                        withContext(Dispatchers.IO) {
                                            encrypted.delete()
                                            VaultThumbnails.thumbFileFor(context.filesDir, encrypted).delete()
                                        }
                                        throw t
                                    }
                                    withContext(Dispatchers.IO) { file.delete() }
                                    output = null
                                    AdManager.maybeShowInterstitial(context)
                                    snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
                                }.onFailure { error = formatUserFacingError(context, it.message, it, R.string.download_failed) }
                            }
                        }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.lock_in_vault)) }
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
                            "tool/sticker-maker" to R.string.sticker_maker,
                            "tool/voice-tools" to R.string.voice_tools,
                            "vault" to R.string.vault,
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        handoffRoutes.forEach { (route, label) ->
                            item {
                                AssistChip(
                                    onClick = { scope.launch { val uri = MediaStoreSaver.prepareShareUri(context, file); AdManager.showInterstitialBeforeAction(context) { onOpenTool(route, uri) } } },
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
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {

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
                        AdManager.maybeShowInterstitial(context)
                        snackbarHostState.showSnackbar(context.getString(R.string.saved_to_collection))
                    }
                }) { Text(stringResource(R.string.save_to_library_no_collection)) }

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
                                AdManager.maybeShowInterstitial(context)
                                snackbarHostState.showSnackbar(context.getString(R.string.saved_to_collection))
                            }
                        }) { Text(localizedCollectionName(collection)) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { collectionDialog = false }) { Text(stringResource(R.string.cancel)) } },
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
    if (showInstagramLogin) {
        InstagramLoginDialog(
            onLoggedIn = { onInstagramSessionEstablished() },
            onDismiss = {
                runCatching { android.webkit.CookieManager.getInstance().flush() }
                if (InstagramSessionStore.read() != null) {
                    onInstagramSessionEstablished()
                } else {
                    showInstagramLogin = false
                    val raw = ProfileMediaExtractor.readRawWebViewInstagramCookies()
                    if (!raw.isNullOrBlank()) {
                        scope.launch {
                            if (ProfileMediaExtractor.verifyInstagramSessionCookies(raw)) {
                                if (!InstagramSessionStore.save(raw)) {
                                    runCatching { android.util.Log.w("LinkSaverScreen", "Failed to persist Instagram session on dismiss") }
                                }
                                onInstagramSessionEstablished()
                            }
                        }
                    }
                }
            },
        )
    }
}
    }

@Composable
private fun InstagramSignInPromptCard(onSignInClick: () -> Unit) {
    StudioCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.LockOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.instagram_login_required_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.instagram_login_required_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        StudioPrimaryButton(
            text = stringResource(R.string.instagram_sign_in),
            onClick = onSignInClick,
        )
    }
}

@Composable
private fun MultiSelectMediaSection(
    items: List<SelectableMediaItem>,
    selectedIds: Set<String>,
    busy: Boolean,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onDownloadSelected: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onSelectAll, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.select_all))
        }
        TextButton(onClick = onClearSelection, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.clear_selection))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowItems.forEach { item ->
                    val selected = item.id in selectedIds
                    Card(
                        onClick = { onToggle(item.id) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(
                            width = if (selected) 2.dp else ReelKitPalette.cardBorder,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.85f),
                        ) {
                            AsyncImage(imageLoader = rememberVideoImageLoader(),
                                model = item.thumbnailUrl.ifBlank { item.mediaUrl },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Surface(
                                color = ReelKitPalette.playerScrim,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = if (item.mediaKind == ExtractedMediaKind.VIDEO) Icons.Rounded.PlayCircle else Icons.Rounded.Image,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    item.qualityLabel?.let { q ->
                                        Text(
                                            text = q,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                            Icon(
                                imageVector = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp),
                            )
                        }
                    }
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    StudioPrimaryButton(
        text = stringResource(R.string.download_selected_count, selectedIds.size),
        enabled = selectedIds.isNotEmpty() && !busy,
        onClick = onDownloadSelected,
    )
}

private suspend fun persistForLibrary(context: android.content.Context, source: File): File = withContext(Dispatchers.IO) {
    val directory = File(context.filesDir, "library").apply { mkdirs() }
    val target = File(directory, "${System.nanoTime()}_${source.name}")
    source.copyTo(target, overwrite = true)
    target
}
