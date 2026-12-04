package com.reelkit.app.tools

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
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
import com.reelkit.app.ads.AdBannerSlot
import com.reelkit.app.ads.AdManager
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaMetadataInfo
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.MediaValidationError
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.service.ProcessingJobState
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.StudioChoiceChip
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.navigation.ReelKitRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun StudioToolScreen(route: ReelKitRoute, container: AppContainer, initialUri: Uri?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
    var activeJobId by remember(route) { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val globalState by container.processingJobs.state.collectAsStateWithLifecycle()
    val state = when (val current = globalState) {
        is ProcessingJobState.Running -> if (current.jobId == activeJobId) current else ProcessingJobState.Idle
        is ProcessingJobState.Completed -> if (current.jobId == activeJobId) current else ProcessingJobState.Idle
        is ProcessingJobState.Failed -> if (current.jobId == activeJobId) current else ProcessingJobState.Idle
        else -> current
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) uri = it }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) replacementAudio = it }
    var pendingRun by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingRun?.invoke()
        pendingRun = null
    }
    val titleId = when (route) {
        ReelKitRoute.StatusSplitter -> R.string.status_splitter
        ReelKitRoute.VideoCompressor -> R.string.video_compressor
        ReelKitRoute.AudioExtractor -> R.string.audio_extractor
        ReelKitRoute.VerticalBlur -> R.string.vertical_blur
        ReelKitRoute.QuickEdit -> R.string.quick_edit
        else -> R.string.frame_grabber
    }

    LaunchedEffect(uri) {
        info = null; validationError = null; output = null; outputs = emptyList()
        waveform = FloatArray(0); ringtoneMessage = null; framePosition = 0L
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
            ReelKitTopBar(stringResource(titleId), onBack)
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    stringResource(
                        when (route) {
                            ReelKitRoute.StatusSplitter -> R.string.status_splitter_sub
                            ReelKitRoute.VideoCompressor -> R.string.compressor_sub
                            ReelKitRoute.AudioExtractor -> R.string.audio_extractor_sub
                            ReelKitRoute.VerticalBlur -> R.string.vertical_blur_sub
                            ReelKitRoute.QuickEdit -> R.string.quick_edit_sub
                            else -> R.string.frame_grabber_sub
                        },
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uri == null) {
                    Button(
                        onClick = { picker.launch("video/*") },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    ) { Text(stringResource(R.string.choose_video)) }
                    if (route == ReelKitRoute.AudioExtractor) {
                        OutlinedButton(
                            onClick = { picker.launch("audio/*") },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.pick_audio_or_video)) }
                    }
                }
                validationError?.let { err -> StudioCard { Text(err, color = MaterialTheme.colorScheme.error) } }
                val currentUri = uri
                val currentInfo = info
                if (currentUri != null && currentInfo != null) {
                    VideoPlayerCard(
                        uri = currentUri,
                        seekToMs = when (route) {
                            ReelKitRoute.AudioExtractor -> trimStart
                            ReelKitRoute.FrameGrabber -> framePosition
                            else -> null
                        },
                        seekTrigger = seekTrigger,
                        endAtMs = if (route == ReelKitRoute.AudioExtractor) trimEnd else null,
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
                                }
                                when (quickMode) {
                                    0 -> Text(stringResource(R.string.mute_note))
                                    1 -> OutlinedButton(onClick = { audioPicker.launch("audio/*") }) {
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
                    val running = state is ProcessingJobState.Running
                    StudioPrimaryButton(
                        text = stringResource(if (running) R.string.processing else R.string.create_output),
                        onClick = {
                            val launchTool: () -> Unit = {
                                val source = currentUri
                                val metadata = currentInfo
                                val extension = when (route) {
                                    ReelKitRoute.FrameGrabber -> if (png) ".png" else ".jpg"
                                    ReelKitRoute.AudioExtractor -> if (audioOnly) ".mp3" else ".m4a"
                                    else -> ".mp4"
                                }
                                val out = File(context.cacheDir, "reelkit_${System.currentTimeMillis()}$extension")
                                outputs = emptyList()
                                chosenKind = when (route) {
                                    ReelKitRoute.FrameGrabber -> SavedMediaKind.IMAGE
                                    ReelKitRoute.AudioExtractor -> SavedMediaKind.AUDIO
                                    else -> SavedMediaKind.VIDEO
                                }
                                val jobTitle = context.getString(titleId)
                                showOriginal = false
                                val newJobId = container.processingJobs.start(jobTitle, { out.delete(); outputs.forEach { it.delete() } }) { update ->
                                    update(.05f, context.getString(R.string.processing))
                                    val progressCallback: (Float) -> Unit = { p ->
                                        update((0.05f + p * 0.90f).coerceIn(0.05f, 0.95f), context.getString(R.string.processing))
                                    }
                                    if (route == ReelKitRoute.FrameGrabber) {
                                        withContext(Dispatchers.IO) {
                                            FrameGrabberEngine.capture(context, source, framePosition, png, destination = out)
                                        }
                                    } else if (route == ReelKitRoute.AudioExtractor && !metadata.hasAudio) {
                                        error(context.getString(R.string.silent_video))
                                    } else when (route) {
                                        ReelKitRoute.AudioExtractor -> AudioExtractorEngine.extract(context, source, out, trimStart, trimEnd, preferMp3 = audioOnly).also { output = it }
                                        ReelKitRoute.QuickEdit -> when (quickMode) {
                                            0 -> Media3Export.export(context, source, out, removeAudio = true, onProgress = progressCallback)
                                            1 -> Media3Export.replaceAudio(context, source, replacementAudio ?: error(context.getString(R.string.choose_audio)), metadata.durationMs, out, onProgress = progressCallback)
                                            else -> Media3Export.export(context, source, out, effects = QuickEditEngine.speedEffect(speed), audioProcessors = QuickEditEngine.speedAudioProcessor(speed), onProgress = progressCallback)
                                        }
                                        ReelKitRoute.StatusSplitter -> {
                                            val segments = StatusSplitPlanner.planSegments(metadata.durationMs, chunkMs)
                                            if (segments.isEmpty()) error(context.getString(R.string.media_empty))
                                            if (!MediaValidator.hasEnoughSpaceForOutput(metadata.availableBytes, metadata.sizeBytes, metadata.sizeBytes)) {
                                                error(context.getString(R.string.media_no_space))
                                            }
                                            val partFiles = segments.mapIndexed { index, _ -> File(context.cacheDir, "${out.nameWithoutExtension}_part${index + 1}.mp4") }
                                            outputs = partFiles
                                            segmentRanges = segments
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
                                                    Media3Export.export(
                                                        context,
                                                        source,
                                                        partFiles[index],
                                                        startMs = segment.startMs,
                                                        endMs = segment.endMs,
                                                        onProgress = { p -> update((base + p / segments.size).coerceIn(0f, 0.99f), stepLabel) },
                                                    )
                                                }
                                            }
                                            output = partFiles.first()
                                            partFiles.first()
                                        }
                                        ReelKitRoute.VideoCompressor -> {
                                            val plan = CompressionCalculator.calculate(metadata.durationMs, metadata.sizeBytes, metadata.width, metadata.height, preset, customMb)
                                            if (!MediaValidator.hasEnoughSpaceForOutput(metadata.availableBytes, metadata.sizeBytes, plan.targetBytes)) {
                                                error(context.getString(R.string.media_no_space))
                                            }
                                            VideoCompressorEngine.compress(context, source, out, plan, metadata.width, metadata.height, metadata.sizeBytes, onProgress = progressCallback)
                                        }
                                        ReelKitRoute.VerticalBlur -> Media3Export.export(context, source, out, effects = VerticalBlurEngine.verticalEffect(verticalWidth, verticalStyle), onProgress = progressCallback)
                                        else -> Media3Export.export(context, source, out, onProgress = progressCallback)
                                    }
                                    update(1f, context.getString(R.string.processing_done))
                                    context.getString(R.string.output_ready)
                                }
                                if (newJobId == null) {
                                    out.delete()
                                    scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.job_already_running)) }
                                } else {
                                    output = out
                                    activeJobId = newJobId
                                }
                            }
                            if (Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                pendingRun = launchTool
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                launchTool()
                            }
                        },
                        enabled = !running &&
                            (route != ReelKitRoute.AudioExtractor || (currentInfo.hasAudio && trimEnd > trimStart)) &&
                            (route != ReelKitRoute.QuickEdit || quickMode != 1 || replacementAudio != null),
                    )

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
                    if (state is ProcessingJobState.Failed) Text(state.errorMessage, color = MaterialTheme.colorScheme.error)

                    val completedOutput = output
                    if (state is ProcessingJobState.Completed && outputs.isNotEmpty() && route == ReelKitRoute.StatusSplitter) {
                        val existingParts = outputs.filter { it.isFile }
                        if (existingParts.isNotEmpty()) {
                            val activeIndex = selectedPartIndex.coerceIn(0, existingParts.lastIndex)
                            val activePart = existingParts[activeIndex]
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                existingParts.forEachIndexed { idx, _ ->
                                    StudioChoiceChip(selected = activeIndex == idx, onClick = { selectedPartIndex = idx }, label = stringResource(R.string.part_chip, idx + 1))
                                }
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
                                VideoPlayerCard(Uri.fromFile(activePart))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { scope.launch { saveAndConfirm(context, listOf(activePart), SavedMediaKind.VIDEO, route.path, snackbarHostState) } }, modifier = Modifier.weight(1f)) {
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
                                OutlinedButton(onClick = { scope.launch { saveAndConfirm(context, existingParts, SavedMediaKind.VIDEO, route.path, snackbarHostState) } }, modifier = Modifier.weight(1f)) {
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
                    } else if (state is ProcessingJobState.Completed && completedOutput?.exists() == true) {
                        if (route == ReelKitRoute.VideoCompressor) {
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
                            VideoPlayerCard(if (route == ReelKitRoute.VideoCompressor && showOriginal) currentUri else Uri.fromFile(completedOutput))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = { scope.launch { saveAndConfirm(context, listOf(completedOutput), chosenKind, route.path, snackbarHostState) } }, modifier = Modifier.weight(1f)) {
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
                                    scope.launch {
                                        ringtoneMessage = context.getString(
                                            when (RingtoneHelper.saveAndSet(context, completedOutput)) {
                                                RingtoneResult.SET -> R.string.ringtone_set
                                                RingtoneResult.PERMISSION_REQUIRED -> R.string.ringtone_permission
                                                RingtoneResult.OEM_REJECTED -> R.string.ringtone_oem_rejected
                                            },
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.set_ringtone)) }
                            ringtoneMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                    OutlinedButton(onClick = { picker.launch("video/*") }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.choose_another_video))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            AdBannerSlot()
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
        (context as? Activity)?.let { AdManager.maybeShowInterstitial(it) }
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
