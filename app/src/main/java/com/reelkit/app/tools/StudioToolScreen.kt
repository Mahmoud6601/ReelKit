package com.reelkit.app.tools

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.StatFs
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.R
import com.reelkit.app.ads.AdManager
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaMetadataInfo
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.MediaValidationError
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.media.rememberMediaSavePermissionGate
import com.reelkit.app.service.JobArtifacts
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.ui.components.FixedHeightAdBannerSlot
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.StudioChoiceChip
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.ToolEmptyHeroCard
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.components.PreviewPlayerHandle
import com.reelkit.app.ui.navigation.ReelKitRoute
import com.reelkit.app.ui.theme.ReelKitPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun requiredWorkingSpaceBytes(route: ReelKitRoute, inputSizeBytes: Long, targetCompressMb: Int = 15): Long = when (route) {
    ReelKitRoute.FrameGrabber -> 16L * 1024 * 1024
    ReelKitRoute.AudioExtractor -> minOf(inputSizeBytes.coerceAtLeast(1L), 32L * 1024 * 1024)
    ReelKitRoute.VideoCompressor -> targetCompressMb.coerceAtLeast(5).toLong() * 1024L * 1024L + 16L * 1024 * 1024
    else -> inputSizeBytes.coerceAtLeast(0L) + 16L * 1024 * 1024
}

/** A null start with no running job means foreground-service startup failed. */
internal fun resolveJobStartNullOutcome(hadActiveJob: Boolean, activeJobIdAfterNull: String?): Boolean =
    hadActiveJob || activeJobIdAfterNull != null

@Composable
fun StudioToolScreen(route: ReelKitRoute, container: AppContainer, initialUri: Uri?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val previewHandle = remember(route) { PreviewPlayerHandle() }
    var previewActive by remember(route) { mutableStateOf(true) }
    var uri by remember(route) { mutableStateOf(initialUri) }
    var info by remember(route) { mutableStateOf<MediaMetadataInfo?>(null) }
    var validationError by remember(route) { mutableStateOf<String?>(null) }
    var output by remember(route) { mutableStateOf<File?>(null) }
    var outputs by remember(route) { mutableStateOf<List<File>>(emptyList()) }
    var selectedPartIndex by remember(route, outputs) { mutableIntStateOf(0) }
    var chosenKind by remember(route) { mutableStateOf(SavedMediaKind.VIDEO) }
    var chunkMs by remember { mutableLongStateOf(30_000L) }
    var preset by remember { mutableStateOf(CompressionPreset.WHATSAPP_OPTIMAL) }
    var customMb by remember { mutableFloatStateOf(15f) }
    var png by remember { mutableStateOf(false) }
    var audioOnly by remember { mutableStateOf(false) }
    var quickMode by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1f) }
    var replacementAudio by remember { mutableStateOf<Uri?>(null) }
    var trimStart by remember(route) { mutableLongStateOf(0L) }
    var trimEnd by remember(route) { mutableLongStateOf(1L) }
    var waveform by remember(route) { mutableStateOf(FloatArray(0)) }
    var ringtoneMessage by remember(route) { mutableStateOf<String?>(null) }
    var fastSplit by remember { mutableStateOf(true) }
    var segmentRanges by remember(route) { mutableStateOf<List<SegmentRange>>(emptyList()) }
    var verticalWidth by remember { mutableIntStateOf(720) }
    var verticalStyle by remember { mutableStateOf(VerticalBackgroundStyle.BLURRED_VIDEO) }
    var showOriginal by remember { mutableStateOf(false) }
    var framePosition by remember(route) { mutableLongStateOf(0L) }
    var seekTrigger by remember(route) { mutableIntStateOf(0) }
    var activeJobId by rememberSaveable(route.path) { mutableStateOf<String?>(null) }
    var toolNotice by remember(route) { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }
    val globalState by container.processingJobs.state.collectAsStateWithLifecycle()
    val state = when (val current = globalState) {
        is ProcessingJobState.Running -> if (current.jobId == activeJobId) current else ProcessingJobState.Idle
        is ProcessingJobState.Completed -> if (current.jobId == activeJobId) current else ProcessingJobState.Idle
        is ProcessingJobState.Failed -> if (current.jobId == activeJobId) current else ProcessingJobState.Idle
        else -> current
    }
    val running = state is ProcessingJobState.Running
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) uri = it }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) replacementAudio = it }
    var pendingRunAfterPermission by rememberSaveable { mutableStateOf(false) }
    val titleId = when (route) {
        ReelKitRoute.StatusSplitter -> R.string.status_splitter
        ReelKitRoute.VideoCompressor -> R.string.video_compressor
        ReelKitRoute.AudioExtractor -> R.string.audio_extractor
        ReelKitRoute.VerticalBlur -> R.string.vertical_blur
        ReelKitRoute.QuickEdit -> R.string.quick_edit
        else -> R.string.frame_grabber
    }

    fun launchTool() {
        val source = uri ?: return
        val metadata = info ?: return
        val hadActiveJob = container.processingJobs.state.value is ProcessingJobState.Running
        if (hadActiveJob) {
            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.job_already_running)) }
            return
        }
        val estimatedTargetMb = if (route == ReelKitRoute.VideoCompressor) {
            val targetBytes = CompressionCalculator.calculate(metadata.durationMs, metadata.sizeBytes, metadata.width, metadata.height, preset, customMb).targetBytes
            ((targetBytes + 1024 * 1024 - 1) / (1024 * 1024)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else 15
        if (StatFs(context.cacheDir.absolutePath).availableBytes < requiredWorkingSpaceBytes(route, metadata.sizeBytes, estimatedTargetMb)) {
            val noSpaceMsg = context.getString(R.string.media_no_space)
            validationError = noSpaceMsg
            scope.launch { snackbarHostState.showSnackbar(noSpaceMsg) }
            return
        }
        val extension = when (route) {
            ReelKitRoute.FrameGrabber -> if (png) ".png" else ".jpg"
            ReelKitRoute.AudioExtractor -> if (audioOnly) ".mp3" else ".m4a"
            else -> ".mp4"
        }
        val workingDirectory = File(context.cacheDir, "studio_tmp").apply { mkdirs() }
        val out = File(workingDirectory, "reelkit_${System.currentTimeMillis()}$extension")
        outputs = emptyList()
        chosenKind = when (route) {
            ReelKitRoute.FrameGrabber -> SavedMediaKind.IMAGE
            ReelKitRoute.AudioExtractor -> SavedMediaKind.AUDIO
            else -> SavedMediaKind.VIDEO
        }
        val jobTitle = context.getString(titleId)
        showOriginal = false
        toolNotice = null
        validationError = null
        container.processingJobs.clearArtifacts(route.path)
        var launchedJobId = ""
        previewActive = false
        previewHandle.releaseNow()
        val newJobId = container.processingJobs.start(
            title = jobTitle,
            cleanupPartial = { out.delete(); outputs.forEach { it.delete() } },
            toolKey = route.path,
            sourceUri = source.toString(),
        ) { update ->
            launchedJobId = container.processingJobs.activeJobIdForTool(route.path) ?: launchedJobId
            update(.05f, context.getString(R.string.processing))
            val progressCallback: (Float) -> Unit = { p ->
                update((0.05f + p * 0.90f).coerceIn(0.05f, 0.95f), context.getString(R.string.processing))
            }
            var completedNotice: String? = null
            var producedFiles: List<File> = listOf(out)
            var producedSegments: List<SegmentRange> = emptyList()
            if (route == ReelKitRoute.FrameGrabber) {
                withContext(Dispatchers.IO) {
                    FrameGrabberEngine.capture(context, source, framePosition, png, destination = out)
                }
                output = out
            } else if (route == ReelKitRoute.AudioExtractor && !metadata.hasAudio) {
                error(context.getString(R.string.silent_video))
            } else when (route) {
                ReelKitRoute.AudioExtractor -> AudioExtractorEngine.extract(context, source, out, trimStart, trimEnd, preferMp3 = audioOnly).also { output = it }
                ReelKitRoute.QuickEdit -> when (quickMode) {
                    0 -> Media3Export.export(context, source, out, removeAudio = true, onProgress = progressCallback).also { output = it }
                    1 -> Media3Export.replaceAudio(context, source, replacementAudio ?: error(context.getString(R.string.choose_audio)), metadata.durationMs, out, onProgress = progressCallback).also { output = it }
                    3 -> Media3Export.export(context, source, out, startMs = trimStart, endMs = trimEnd, onProgress = progressCallback).also { output = it }
                    else -> Media3Export.export(context, source, out, effects = QuickEditEngine.speedEffect(speed), audioProcessors = QuickEditEngine.speedAudioProcessor(speed), onProgress = progressCallback).also { output = it }
                }
                ReelKitRoute.StatusSplitter -> {
                    val segments = StatusSplitPlanner.planSegments(metadata.durationMs, chunkMs)
                    if (segments.isEmpty()) error(context.getString(R.string.media_empty))
                    if (!MediaValidator.hasEnoughSpaceForOutput(metadata.availableBytes, metadata.sizeBytes, metadata.sizeBytes)) {
                        error(context.getString(R.string.media_no_space))
                    }
                    val partFiles = segments.mapIndexed { index, _ -> File(workingDirectory, "${out.nameWithoutExtension}_part${index + 1}.mp4") }
                    outputs = partFiles
                    segmentRanges = segments
                    producedFiles = partFiles
                    producedSegments = segments
                    var usedFallback = false
                    segments.forEachIndexed { index, segment ->
                        val base = index.toFloat() / segments.size
                        val stepLabel = context.getString(R.string.processing_part, index + 1, segments.size)
                        update(base, stepLabel)
                        val copied = if (fastSplit && metadata.hasVideo) {
                            try {
                                withContext(Dispatchers.IO) { StatusSplitterEngine.fastSplit(context, source, segment, partFiles[index]) }
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Exception) {
                                null
                            }
                        } else null
                        if (copied == null) {
                            if (fastSplit && metadata.hasVideo) {
                                usedFallback = true
                            }
                            val activeLabel = if (usedFallback) context.getString(R.string.fast_split_fallback_note) else stepLabel
                            Media3Export.export(
                                context,
                                source,
                                partFiles[index],
                                startMs = segment.startMs,
                                endMs = segment.endMs,
                                onProgress = { p -> update((base + p / segments.size).coerceIn(0f, 0.99f), activeLabel) },
                            )
                        }
                    }
                    if (usedFallback) {
                        completedNotice = context.getString(R.string.fast_split_fallback_note)
                    }
                    output = partFiles.first()
                }
                ReelKitRoute.VideoCompressor -> {
                    if (VideoCompressorEngine.canDirectCopyForWhatsApp(preset, metadata.sizeBytes, metadata.videoMimeType, metadata.audioMimeType)) {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openInputStream(source)?.use { src ->
                                out.outputStream().use { dst -> src.copyTo(dst) }
                            } ?: error(context.getString(R.string.read_media_failed))
                        }
                        output = out
                        completedNotice = context.getString(R.string.whatsapp_copy_kept)
                    } else {
                        val plan = CompressionCalculator.calculate(metadata.durationMs, metadata.sizeBytes, metadata.width, metadata.height, preset, customMb)
                        if (!MediaValidator.hasEnoughSpaceForOutput(metadata.availableBytes, metadata.sizeBytes, plan.targetBytes)) {
                            error(context.getString(R.string.media_no_space))
                        }
                        VideoCompressorEngine.compress(
                            context,
                            source,
                            out,
                            plan,
                            metadata.width,
                            metadata.height,
                            metadata.sizeBytes,
                            sourceFps = metadata.frameRate,
                            onProgress = progressCallback,
                        ).also { output = it }
                    }
                }
                ReelKitRoute.VerticalBlur -> Media3Export.export(context, source, out, effects = VerticalBlurEngine.verticalEffect(verticalWidth, verticalStyle), onProgress = progressCallback).also { output = it }
                else -> Media3Export.export(context, source, out, onProgress = progressCallback).also { output = it }
            }
            toolNotice = completedNotice
            container.processingJobs.saveArtifacts(
                route.path,
                JobArtifacts(
                    jobId = launchedJobId,
                    sourceUri = source.toString(),
                    outputPaths = producedFiles.map(File::getAbsolutePath),
                    kindName = chosenKind.name,
                    segmentRangePairs = producedSegments.map { it.startMs to it.endMs },
                    note = completedNotice,
                ),
            )
            update(1f, context.getString(R.string.processing_done))
            context.getString(R.string.output_ready)
        }
        if (newJobId == null) {
            out.delete()
            previewActive = true
            val activeAfterNull = (container.processingJobs.state.value as? ProcessingJobState.Running)?.jobId
            val messageId = if (resolveJobStartNullOutcome(hadActiveJob, activeAfterNull)) R.string.job_already_running else R.string.error_generic
            scope.launch { snackbarHostState.showSnackbar(context.getString(messageId)) }
        } else {
            launchedJobId = newJobId
            activeJobId = newJobId
            container.processingJobs.getArtifacts(route.path)?.let { existing ->
                if (existing.jobId.isEmpty()) {
                    container.processingJobs.saveArtifacts(route.path, existing.copy(jobId = newJobId))
                }
            }
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (pendingRunAfterPermission) {
            pendingRunAfterPermission = false
            launchTool()
        }
    }

    LaunchedEffect(route) {
        val runningId = container.processingJobs.activeJobIdForTool(route.path)
        if (runningId != null) {
            activeJobId = runningId
            container.processingJobs.activeSourceUriForTool(route.path)?.let { if (uri == null) uri = Uri.parse(it) }
        }
        if (initialUri == null) {
            val saved = container.processingJobs.getArtifacts(route.path)
            val existing = saved?.outputPaths?.map(::File)?.filter { it.isFile }.orEmpty()
            if (saved != null && existing.isNotEmpty()) {
                if (uri == null && saved.sourceUri != null) {
                    uri = Uri.parse(saved.sourceUri)
                }
                chosenKind = runCatching { SavedMediaKind.valueOf(saved.kindName) }.getOrDefault(SavedMediaKind.VIDEO)
                if (route == ReelKitRoute.StatusSplitter) {
                    outputs = existing
                    output = existing.first()
                    segmentRanges = saved.segmentRangePairs.map { SegmentRange(it.first, it.second) }
                } else {
                    output = existing.first()
                }
                toolNotice = saved.note
                activeJobId = saved.jobId
            }
        }
    }

    LaunchedEffect(globalState, route) {
        if (globalState !is ProcessingJobState.Running) previewActive = true
        val saved = container.processingJobs.getArtifacts(route.path)
        if (saved != null && (globalState is ProcessingJobState.Completed || activeJobId == saved.jobId)) {
            val existing = saved.outputPaths.map(::File).filter { it.isFile }
            if (existing.isNotEmpty() && (uri == null || uri.toString() == saved.sourceUri)) {
                output = existing.first()
                outputs = if (route == ReelKitRoute.StatusSplitter) existing else emptyList()
                chosenKind = runCatching { SavedMediaKind.valueOf(saved.kindName) }.getOrDefault(SavedMediaKind.VIDEO)
                segmentRanges = saved.segmentRangePairs.map { SegmentRange(it.first, it.second) }
                toolNotice = saved.note
                if (uri == null) uri = saved.sourceUri?.let(Uri::parse)
                activeJobId = saved.jobId
            }
        }
    }

    LaunchedEffect(uri) {
        val preserved = container.processingJobs.getArtifacts(route.path)
        val isRunningSelection = uri?.toString() == container.processingJobs.activeSourceUriForTool(route.path)
        val isRestoredSelection = preserved != null &&
            uri?.toString() == preserved.sourceUri &&
            (output?.isFile == true || outputs.any { it.isFile })
        if (!isRestoredSelection && !isRunningSelection) {
            if (activeJobId != null && container.processingJobs.activeJobIdForTool(route.path) != null) {
                container.processingJobs.cancel()
            }
            activeJobId = null
            info = null; validationError = null; output = null; outputs = emptyList(); toolNotice = null
            waveform = FloatArray(0); ringtoneMessage = null; framePosition = 0L
        }
        uri?.let { activeUri ->
            when (val result = withContext(Dispatchers.IO) { MediaValidator.inspect(context, activeUri) }) {
                is MediaValidationResult.Valid -> {
                    info = result.info
                    trimStart = 0L
                    trimEnd = result.info.durationMs
                    if (route == ReelKitRoute.AudioExtractor && result.info.hasAudio) {
                        waveform = withContext(Dispatchers.IO) { AudioTranscoder.extractPcmWaveform(context, activeUri) }
                    }
                }
                is MediaValidationResult.Invalid -> validationError = context.getString(
                    when (result.reason) {
                        MediaValidationError.NO_SPACE -> R.string.media_no_space
                        MediaValidationError.NO_MEDIA_TRACK -> R.string.media_no_tracks
                        MediaValidationError.EMPTY -> R.string.media_empty
                        else -> R.string.media_unreadable
                    },
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            val heroIcon = when (route) {
                ReelKitRoute.StatusSplitter -> Icons.Rounded.ContentCut
                ReelKitRoute.VideoCompressor -> Icons.Rounded.Compress
                ReelKitRoute.AudioExtractor -> Icons.Rounded.MusicNote
                ReelKitRoute.VerticalBlur -> Icons.Rounded.BlurOn
                ReelKitRoute.QuickEdit -> Icons.Rounded.Edit
                else -> Icons.Rounded.PhotoCamera
            }
            val heroAccent = when (route) {
                ReelKitRoute.StatusSplitter -> ReelKitPalette.success
                ReelKitRoute.VideoCompressor -> ReelKitPalette.violet
                ReelKitRoute.AudioExtractor -> ReelKitPalette.cyan
                ReelKitRoute.FrameGrabber -> ReelKitPalette.warning
                else -> ReelKitPalette.coral
            }
            val heroSubtitle = stringResource(
                when (route) {
                    ReelKitRoute.StatusSplitter -> R.string.status_splitter_sub
                    ReelKitRoute.VideoCompressor -> R.string.compressor_sub
                    ReelKitRoute.AudioExtractor -> R.string.audio_extractor_sub
                    ReelKitRoute.VerticalBlur -> R.string.vertical_blur_sub
                    ReelKitRoute.QuickEdit -> R.string.quick_edit_sub
                    else -> R.string.frame_grabber_sub
                },
            )
            ReelKitTopBar(stringResource(titleId), onBack)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (uri == null) {
                    ToolEmptyHeroCard(
                        icon = heroIcon,
                        accent = heroAccent,
                        headline = stringResource(
                            if (route == ReelKitRoute.AudioExtractor) R.string.tool_hero_choose_audio_or_video
                            else R.string.tool_hero_choose_media,
                        ),
                        subtitle = heroSubtitle,
                        primaryLabel = stringResource(R.string.choose_video),
                        onPrimaryClick = { picker.launch("video/*") },
                        enabled = !running,
                        secondaryLabel = if (route == ReelKitRoute.AudioExtractor) stringResource(R.string.pick_audio_or_video) else null,
                        onSecondaryClick = if (route == ReelKitRoute.AudioExtractor) { { picker.launch("audio/*") } } else null,
                    )
                } else {
                    Text(
                        heroSubtitle,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                validationError?.let { err -> StudioCard { Text(err, color = MaterialTheme.colorScheme.error) } }
                val currentRunning = state as? ProcessingJobState.Running
                if (currentRunning != null) {
                    StudioCard {
                        LinearProgressIndicator(progress = { currentRunning.progressFloat }, modifier = Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(currentRunning.stepLabel.ifBlank { stringResource(R.string.processing) }, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { scope.launch { container.processingJobs.cancel() } }) { Text(stringResource(R.string.cancel)) }
                        }
                    }
                }
                if (state is ProcessingJobState.Failed) StudioCard { Text(state.errorMessage, color = MaterialTheme.colorScheme.error) }

                val currentUri = uri
                val currentInfo = info
                if (currentUri != null && currentInfo != null) {
                    VideoPlayerCard(
                        uri = currentUri,
                        active = previewActive && !running,
                        handle = previewHandle,
                        seekToMs = when {
                            route == ReelKitRoute.AudioExtractor || (route == ReelKitRoute.QuickEdit && quickMode == 3) -> trimStart
                            route == ReelKitRoute.FrameGrabber -> framePosition
                            else -> null
                        },
                        seekTrigger = seekTrigger,
                        endAtMs = if (route == ReelKitRoute.AudioExtractor || (route == ReelKitRoute.QuickEdit && quickMode == 3)) trimEnd else null,
                        onPosition = { framePosition = it },
                    )
                    Text(stringResource(R.string.media_dimensions, currentInfo.width, currentInfo.height, currentInfo.durationMs / 1000), style = MaterialTheme.typography.bodyMedium)
                    when (route) {
                        ReelKitRoute.StatusSplitter -> {
                            StudioCard {
                                Text(stringResource(R.string.segment_length), style = MaterialTheme.typography.titleMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StudioChoiceChip(fastSplit, { fastSplit = true }, stringResource(R.string.fast_split))
                                    StudioChoiceChip(!fastSplit, { fastSplit = false }, stringResource(R.string.precise_split))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StudioChoiceChip(selected = chunkMs == 30_000L, onClick = { chunkMs = 30_000L }, label = stringResource(R.string.seconds_30))
                                    StudioChoiceChip(selected = chunkMs == 60_000L, onClick = { chunkMs = 60_000L }, label = stringResource(R.string.seconds_60))
                                }
                                Slider(value = chunkMs.toFloat(), onValueChange = { chunkMs = it.toLong() }, valueRange = 5_000f..120_000f)
                                val segmentCount = StatusSplitPlanner.planSegments(currentInfo.durationMs, chunkMs).size
                                Text(pluralStringResource(R.plurals.segment_count, segmentCount, segmentCount))
                            }
                        }
                        ReelKitRoute.VideoCompressor -> {
                            StudioCard {
                                Text(stringResource(R.string.compression_target), style = MaterialTheme.typography.titleMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StudioChoiceChip(preset == CompressionPreset.WHATSAPP_OPTIMAL, { preset = CompressionPreset.WHATSAPP_OPTIMAL }, stringResource(R.string.whatsapp_optimal))
                                    StudioChoiceChip(preset == CompressionPreset.SPACE_SAVER, { preset = CompressionPreset.SPACE_SAVER }, stringResource(R.string.space_saver))
                                }
                                StudioChoiceChip(preset == CompressionPreset.CUSTOM, { preset = CompressionPreset.CUSTOM }, stringResource(R.string.custom_target))
                                if (preset == CompressionPreset.CUSTOM) Slider(value = customMb, onValueChange = { customMb = it }, valueRange = 2f..100f)
                                val plan = CompressionCalculator.calculate(currentInfo.durationMs, currentInfo.sizeBytes, currentInfo.width, currentInfo.height, preset, customMb)
                                Text(stringResource(R.string.compression_plan, plan.targetBytes / (1024f * 1024f), plan.videoBitrate / 1000, plan.targetHeight))
                                if (preset == CompressionPreset.WHATSAPP_OPTIMAL && currentInfo.sizeBytes <= 15L * 1024 * 1024) {
                                    Text(
                                        stringResource(R.string.already_under_whatsapp_limit),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                        }
                        ReelKitRoute.AudioExtractor -> {
                            if (!currentInfo.hasAudio) StudioCard { Text(stringResource(R.string.silent_video), color = MaterialTheme.colorScheme.error) }
                            if (currentInfo.hasAudio) {
                                StudioCard {
                                    Text(stringResource(R.string.trim_audio), style = MaterialTheme.typography.titleMedium)
                                    if (waveform.isNotEmpty()) {
                                        Row(Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                            waveform.forEach { peak -> Box(Modifier.weight(1f).height((6 + peak * 44).dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))) }
                                        }
                                    }
                                    val minGap = minOf(500L, currentInfo.durationMs.coerceAtLeast(1L))
                                    RangeSlider(
                                        value = trimStart.toFloat()..trimEnd.toFloat(),
                                        onValueChange = { range ->
                                            val s = range.start.toLong().coerceIn(0L, (currentInfo.durationMs - minGap).coerceAtLeast(0L))
                                            val e = range.endInclusive.toLong().coerceIn((s + minGap).coerceAtMost(currentInfo.durationMs), currentInfo.durationMs)
                                            trimStart = s
                                            trimEnd = e
                                        },
                                        valueRange = 0f..currentInfo.durationMs.toFloat().coerceAtLeast(1f),
                                    )
                                    Text(stringResource(R.string.trim_range, trimStart / 1000, trimEnd / 1000))
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioChoiceChip(!audioOnly, { audioOnly = false }, stringResource(R.string.m4a_aac))
                                StudioChoiceChip(audioOnly, { audioOnly = true }, stringResource(R.string.mp3))
                            }
                        }
                        ReelKitRoute.QuickEdit -> {
                            StudioCard {
                                Text(stringResource(R.string.edit_mode), style = MaterialTheme.typography.titleMedium)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StudioChoiceChip(quickMode == 0, { quickMode = 0 }, stringResource(R.string.mute_audio))
                                    StudioChoiceChip(quickMode == 1, { quickMode = 1 }, stringResource(R.string.replace_audio))
                                    StudioChoiceChip(quickMode == 2, { quickMode = 2 }, stringResource(R.string.speed_control))
                                    StudioChoiceChip(quickMode == 3, { quickMode = 3 }, stringResource(R.string.trim_video))
                                }
                                when (quickMode) {
                                    3 -> {
                                        val minGap = minOf(500L, currentInfo.durationMs.coerceAtLeast(1L))
                                        RangeSlider(value = trimStart.toFloat()..trimEnd.toFloat(), onValueChange = { range ->
                                            trimStart = range.start.toLong().coerceIn(0L, (currentInfo.durationMs - minGap).coerceAtLeast(0L))
                                            trimEnd = range.endInclusive.toLong().coerceIn((trimStart + minGap).coerceAtMost(currentInfo.durationMs), currentInfo.durationMs)
                                            seekTrigger++
                                        }, valueRange = 0f..currentInfo.durationMs.toFloat().coerceAtLeast(1f))
                                        Text(stringResource(R.string.trim_range, trimStart / 1000, trimEnd / 1000))
                                    }
                                    0 -> Text(stringResource(R.string.mute_note))
                                    1 -> OutlinedButton(onClick = { audioPicker.launch("audio/*") }, enabled = !running) {
                                        Text(stringResource(if (replacementAudio == null) R.string.choose_audio else R.string.audio_selected))
                                    }
                                    else -> {
                                        Text(stringResource(R.string.speed_value, speed))
                                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                                                StudioChoiceChip(speed == rate, { speed = rate }, stringResource(R.string.speed_option, rate))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        ReelKitRoute.VerticalBlur -> StudioCard {
                            Text(stringResource(R.string.vertical_output), style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioChoiceChip(verticalWidth == 720, { verticalWidth = 720 }, stringResource(R.string.hd))
                                StudioChoiceChip(verticalWidth == 1080, { verticalWidth = 1080 }, stringResource(R.string.full_hd))
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioChoiceChip(verticalStyle == VerticalBackgroundStyle.BLURRED_VIDEO, { verticalStyle = VerticalBackgroundStyle.BLURRED_VIDEO }, stringResource(R.string.vertical_style_blurred))
                                StudioChoiceChip(verticalStyle == VerticalBackgroundStyle.DARK_SOLID, { verticalStyle = VerticalBackgroundStyle.DARK_SOLID }, stringResource(R.string.vertical_style_dark))
                                StudioChoiceChip(verticalStyle == VerticalBackgroundStyle.CORAL_VIOLET_GRADIENT, { verticalStyle = VerticalBackgroundStyle.CORAL_VIOLET_GRADIENT }, stringResource(R.string.vertical_style_gradient))
                            }
                        }
                        else -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioChoiceChip(!png, { png = false }, stringResource(R.string.jpg))
                                StudioChoiceChip(png, { png = true }, stringResource(R.string.png))
                            }
                            Slider(value = framePosition.toFloat(), onValueChange = { framePosition = it.toLong(); seekTrigger++ }, valueRange = 0f..currentInfo.durationMs.toFloat().coerceAtLeast(1f))
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(-500L, -100L, -33L, 33L, 100L, 500L).forEach { delta ->
                                    TextButton(onClick = {
                                        framePosition = (framePosition + delta).coerceIn(0, currentInfo.durationMs)
                                        seekTrigger++
                                    }) { Text(stringResource(if (delta > 0) R.string.frame_step_forward else R.string.frame_step_back, kotlin.math.abs(delta))) }
                                }
                            }
                        }
                    }
                    val primaryActionLabel = when {
                        running -> stringResource(R.string.processing)
                        route == ReelKitRoute.VideoCompressor -> {
                            val plan = CompressionCalculator.calculate(currentInfo.durationMs, currentInfo.sizeBytes, currentInfo.width, currentInfo.height, preset, customMb)
                            if (plan.targetBytes < currentInfo.sizeBytes) {
                                "${stringResource(R.string.compress_video)} • ${"%.1f".format(currentInfo.sizeBytes / (1024f * 1024f))} MB → ~${"%.1f".format(plan.targetBytes / (1024f * 1024f))} MB"
                            } else {
                                stringResource(R.string.compress_video)
                            }
                        }
                        route == ReelKitRoute.StatusSplitter -> {
                            val segmentCount = StatusSplitPlanner.planSegments(currentInfo.durationMs, chunkMs).size
                            "${stringResource(R.string.split_status)} • ${pluralStringResource(R.plurals.segment_count, segmentCount, segmentCount)}"
                        }
                        else -> stringResource(R.string.create_output)
                    }
                    StudioPrimaryButton(
                        text = primaryActionLabel,
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                pendingRunAfterPermission = true
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                launchTool()
                            }
                        },
                        enabled = !running &&
                            (route != ReelKitRoute.AudioExtractor || (currentInfo.hasAudio && trimEnd > trimStart)) &&
                            (route != ReelKitRoute.QuickEdit || (quickMode != 1 || replacementAudio != null) && (quickMode != 3 || trimEnd > trimStart)),
                    )

                }
                val completedOutput = output
                if (!running && state !is ProcessingJobState.Failed && outputs.any { it.isFile } && route == ReelKitRoute.StatusSplitter) {
                    val existingParts = outputs.filter { it.isFile }
                    if (existingParts.isNotEmpty()) {
                        val activeIndex = selectedPartIndex.coerceIn(0, existingParts.lastIndex)
                        val activePart = existingParts[activeIndex]
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            existingParts.forEachIndexed { idx, _ ->
                                StudioChoiceChip(selected = activeIndex == idx, onClick = { selectedPartIndex = idx }, label = stringResource(R.string.part_chip, idx + 1))
                            }
                        }
                        toolNotice?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                        StudioCard {
                            Text(
                                stringResource(
                                    R.string.part_label,
                                    activeIndex + 1,
                                    existingParts.size,
                                    segmentRanges.getOrNull(activeIndex)?.durationMs?.div(1000) ?: 0,
                                    (activePart.length() / 1024).coerceAtLeast(0),
                                ),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            VideoPlayerCard(Uri.fromFile(activePart), active = previewActive && !running, handle = previewHandle)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { runWithStorageSavePermission { scope.launch { saveAndConfirm(context, listOf(activePart), SavedMediaKind.VIDEO, route.path, snackbarHostState) } } },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(R.string.save))
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val shareUri = MediaStoreSaver.prepareShareUri(context, activePart)
                                            AdManager.showInterstitialBeforeAction(context) {
                                                MediaStoreSaver.shareFile(context, shareUri, "video/mp4")
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(R.string.share))
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(
                                onClick = { runWithStorageSavePermission { scope.launch { saveAndConfirm(context, existingParts, SavedMediaKind.VIDEO, route.path, snackbarHostState) } } },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.save_all))
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        val shareUris = existingParts.map { MediaStoreSaver.prepareShareUri(context, it) }
                                        AdManager.showInterstitialBeforeAction(context) {
                                            MediaStoreSaver.shareFiles(context, shareUris, "video/mp4")
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.share_all_in_order))
                            }
                        }
                    }
                } else if (!running && state !is ProcessingJobState.Failed && completedOutput?.isFile == true) {
                    toolNotice?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                    }
                    if (route == ReelKitRoute.VideoCompressor && currentInfo != null) {
                        val originalMb = currentInfo.sizeBytes / (1024f * 1024f)
                        val compressedMb = completedOutput.length() / (1024f * 1024f)
                        val savedPercent = if (currentInfo.sizeBytes > 0) (((currentInfo.sizeBytes - completedOutput.length()).coerceAtLeast(0) * 100) / currentInfo.sizeBytes).toInt() else 0
                        StudioCard {
                            Text(stringResource(R.string.before_after, originalMb, compressedMb, savedPercent), style = MaterialTheme.typography.titleMedium)
                            if (completedOutput.length() >= currentInfo.sizeBytes) {
                                Text(
                                    stringResource(R.string.already_compressed_note),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StudioChoiceChip(showOriginal, { showOriginal = true }, stringResource(R.string.original))
                                StudioChoiceChip(!showOriginal, { showOriginal = false }, stringResource(R.string.compressed))
                            }
                        }
                    }
                    if (chosenKind == SavedMediaKind.IMAGE) {
                        val bitmap by produceState<Bitmap?>(initialValue = null, completedOutput) {
                            value = completedOutput.takeIf { it.isFile }?.let { file ->
                                withContext(Dispatchers.IO) {
                                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                                    var sample = 1
                                    while (bounds.outWidth / sample > 1920 || bounds.outHeight / sample > 1920) {
                                        sample *= 2
                                    }
                                    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                                }
                            }
                        }
                        bitmap?.let { bmp ->
                            Image(bmp.asImageBitmap(), contentDescription = stringResource(R.string.captured_frame), modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp))
                        }
                    } else {
                        VideoPlayerCard(if (route == ReelKitRoute.VideoCompressor && showOriginal && currentUri != null) currentUri else Uri.fromFile(completedOutput), active = previewActive && !running, handle = previewHandle)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = { runWithStorageSavePermission { scope.launch { saveAndConfirm(context, listOf(completedOutput), chosenKind, route.path, snackbarHostState) } } },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.save))
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    val shareUri = MediaStoreSaver.prepareShareUri(context, completedOutput)
                                    AdManager.showInterstitialBeforeAction(context) {
                                        MediaStoreSaver.shareFile(
                                            context,
                                            shareUri,
                                            if (chosenKind == SavedMediaKind.IMAGE) {
                                                if (png) "image/png" else "image/jpeg"
                                            } else if (chosenKind == SavedMediaKind.AUDIO) {
                                                if (completedOutput.extension.equals("mp3", true)) "audio/mpeg" else "audio/mp4"
                                            } else "video/mp4",
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.share)) }
                    }
                    if (chosenKind == SavedMediaKind.AUDIO) {
                        Button(
                            onClick = {
                                runWithStorageSavePermission {
                                    scope.launch {
                                        ringtoneMessage = context.getString(
                                            when (RingtoneHelper.saveAndSet(context, completedOutput)) {
                                                RingtoneResult.SET -> { AdManager.maybeShowInterstitial(context); R.string.ringtone_set }
                                                RingtoneResult.PERMISSION_REQUIRED -> R.string.ringtone_permission
                                                RingtoneResult.OEM_REJECTED -> R.string.ringtone_oem_rejected
                                            },
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.set_ringtone)) }
                        ringtoneMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                if (currentUri != null) {
                    OutlinedButton(
                        onClick = { picker.launch("video/*") },
                        enabled = !running,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.choose_another_video))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            FixedHeightAdBannerSlot()
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp),
        )
    }
}

private suspend fun saveAndConfirm(
    context: android.content.Context,
    files: List<File>,
    kind: SavedMediaKind,
    sourceTool: String,
    snackbarHostState: SnackbarHostState,
) {
    if (files.isEmpty()) return
    var savedCount = 0
    try {
        withContext(Dispatchers.IO) {
            files.forEach { file ->
                var durationMs: Long? = null
                var width: Int? = null
                var height: Int? = null
                if (kind == SavedMediaKind.IMAGE) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, opts)
                    if (opts.outWidth > 0 && opts.outHeight > 0) {
                        width = opts.outWidth
                        height = opts.outHeight
                    }
                } else {
                    val inspected = MediaValidator.inspect(context, Uri.fromFile(file)) as? MediaValidationResult.Valid
                    durationMs = inspected?.info?.durationMs
                    width = inspected?.info?.width
                    height = inspected?.info?.height
                }
                MediaStoreSaver.save(context, file, kind, sourceTool, durationMs, width, height)
                savedCount++
            }
        }
        AdManager.maybeShowInterstitial(context)
        snackbarHostState.showSnackbar(context.getString(R.string.saved_to_gallery))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        val message = if (savedCount > 0) {
            context.getString(R.string.saved_partial_error, savedCount, files.size)
        } else {
            context.getString(R.string.error_generic)
        }
        snackbarHostState.showSnackbar(message)
    }
}
