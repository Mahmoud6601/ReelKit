package com.reelkit.app.whatsapp.voice

import com.reelkit.app.ads.findActivity
import android.app.Activity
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.reelkit.app.R
import com.reelkit.app.ads.AdManager
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.MediaValidationResult
import com.reelkit.app.media.MediaValidator
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.media.rememberMediaSavePermissionGate
import com.reelkit.app.ui.components.FixedHeightAdBannerSlot
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.StudioChoiceChip
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.ToolEmptyHeroCard
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.theme.ReelKitPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun VoiceToolsScreen(initialUri: Uri? = null, preferences: UserPreferencesRepository, initialMergeUris: List<Uri> = emptyList(), onConsumeMergeUris: () -> Unit = {}, onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }
    var tab by remember { mutableIntStateOf(0) }
    var input by remember { mutableStateOf(initialUri) }
    var selectedAudio by remember { mutableStateOf(listOf<Uri>()) }
    var result by remember { mutableStateOf<File?>(null) }
    var isVideo by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var theme by remember { mutableIntStateOf(0) }
    var square by remember { mutableStateOf(false) }
    var audiogramTitle by remember { mutableStateOf("") }
    var mp3 by remember { mutableStateOf(false) }
    val unlocked by preferences.preferences.collectAsState(initial = null)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) { input = it; result = null; message = null } }
    LaunchedEffect(initialMergeUris) {
        if (initialMergeUris.size >= 2) {
            tab = 1
            selectedAudio = initialMergeUris
            onConsumeMergeUris()
        }
    }
    val multi = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) { selectedAudio = it; result = null; message = null } }
    val audioMimeTypes = remember { arrayOf("audio/*", "audio/ogg", "audio/opus", "application/ogg") }

    var previewPlaying by remember(input) { mutableStateOf(false) }
    val previewPlayer = remember(input) {
        input?.let {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(it))
                prepare()
            }
        }
    }
    DisposableEffect(previewPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                previewPlaying = isPlaying
            }
        }
        previewPlayer?.addListener(listener)
        onDispose {
            previewPlayer?.removeListener(listener)
            previewPlayer?.release()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ReelKitTopBar(stringResource(R.string.voice_tools), onBack)
            TabRow(
                selectedTabIndex = tab,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                listOf(R.string.convert, R.string.merge, R.string.audiogram_tab).forEachIndexed { index, label ->
                    Tab(
                        selected = tab == index,
                        onClick = { tab = index; result = null; message = null },
                        text = {
                            Text(
                                text = stringResource(label),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    0 -> {
                        if (input == null) {
                            ToolEmptyHeroCard(
                                icon = Icons.Rounded.MusicNote,
                                accent = ReelKitPalette.cyan,
                                headline = stringResource(R.string.tool_hero_choose_audio),
                                subtitle = stringResource(R.string.voice_tools_sub),
                                primaryLabel = stringResource(R.string.choose_audio),
                                onPrimaryClick = { picker.launch(audioMimeTypes) },
                            )
                        } else {
                            StudioCard {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedButton(
                                        onClick = { previewPlayer?.let { p -> if (p.isPlaying) p.pause() else p.play() } },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (previewPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(6.dp))
                                        Text(stringResource(if (previewPlaying) R.string.pause else R.string.play))
                                    }
                                    OutlinedButton(
                                        onClick = { picker.launch(audioMimeTypes) },
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.choose_audio), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.mp3), Modifier.weight(1f))
                                    Switch(checked = mp3, onCheckedChange = { mp3 = it })
                                }
                            }
                            StudioPrimaryButton(
                                text = stringResource(if (mp3) R.string.convert_mp3 else R.string.convert_m4a),
                                enabled = !busy,
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        message = null
                                        runCatching {
                                            val ext = if (mp3) "mp3" else "m4a"
                                            VoiceToolsEngine.convert(context, input!!, File(File(context.cacheDir, "voice_tmp").apply { mkdirs() }, "voice_${System.currentTimeMillis()}.$ext"), mp3)
                                        }.onSuccess { result = it; isVideo = false }
                                            .onFailure { message = it.message }
                                        busy = false
                                    }
                                },
                            )
                        }
                    }
                    1 -> {
                        if (selectedAudio.isEmpty()) {
                            ToolEmptyHeroCard(
                                icon = Icons.Rounded.GraphicEq,
                                accent = ReelKitPalette.violet,
                                headline = stringResource(R.string.tool_hero_choose_multiple_audio),
                                subtitle = stringResource(R.string.voice_tools_sub),
                                primaryLabel = stringResource(R.string.choose_multiple_audio),
                                onPrimaryClick = { multi.launch(audioMimeTypes) },
                            )
                        } else {
                            OutlinedButton(
                                onClick = { multi.launch(audioMimeTypes) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.choose_multiple_audio))
                            }
                            StudioCard {
                                selectedAudio.forEachIndexed { index, uri ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            uri.lastPathSegment.orEmpty(),
                                            Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        IconButton(
                                            enabled = index > 0,
                                            onClick = {
                                                selectedAudio = selectedAudio.toMutableList().also { val v = it.removeAt(index); it.add(index - 1, v) }
                                            },
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(Icons.Rounded.ArrowUpward, contentDescription = stringResource(R.string.move_up))
                                        }
                                        IconButton(
                                            enabled = index < selectedAudio.lastIndex,
                                            onClick = {
                                                selectedAudio = selectedAudio.toMutableList().also { val v = it.removeAt(index); it.add(index + 1, v) }
                                            },
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(Icons.Rounded.ArrowDownward, contentDescription = stringResource(R.string.move_down))
                                        }
                                    }
                                }
                            }
                            StudioPrimaryButton(
                                text = stringResource(R.string.merge_voice_notes),
                                enabled = !busy && selectedAudio.size >= 2,
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        message = null
                                        runCatching {
                                            VoiceToolsEngine.merge(context, selectedAudio, File(File(context.cacheDir, "voice_tmp").apply { mkdirs() }, "merged_${System.currentTimeMillis()}.m4a"))
                                        }.onSuccess { result = it; isVideo = false }
                                            .onFailure { message = it.message }
                                        busy = false
                                    }
                                },
                            )
                        }
                    }
                    else -> {
                        if (input == null) {
                            ToolEmptyHeroCard(
                                icon = Icons.Rounded.GraphicEq,
                                accent = ReelKitPalette.coral,
                                headline = stringResource(R.string.tool_hero_choose_audio),
                                subtitle = stringResource(R.string.voice_tools_sub),
                                primaryLabel = stringResource(R.string.choose_audio),
                                onPrimaryClick = { picker.launch(audioMimeTypes) },
                            )
                        } else {
                            OutlinedButton(
                                onClick = { picker.launch(audioMimeTypes) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.choose_audio))
                            }
                            StudioCard {
                                OutlinedTextField(
                                    value = audiogramTitle,
                                    onValueChange = { audiogramTitle = it },
                                    label = { Text(stringResource(R.string.audiogram_title_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(stringResource(R.string.audiogram_format), style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    StudioChoiceChip(!square, { square = false }, stringResource(R.string.format_vertical_9_16))
                                    StudioChoiceChip(square, { square = true }, stringResource(R.string.format_square_1_1))
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(stringResource(R.string.audiogram_theme), style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(6.dp))
                                AudiogramRenderer.themes.forEachIndexed { index, name ->
                                    val isUnlocked = index < 3 || name in (unlocked?.unlockedAudiogramThemes ?: emptySet())
                                    OutlinedButton(
                                        onClick = {
                                            if (isUnlocked) {
                                                theme = index
                                            } else {
                                                val activity = context.findActivity()
                                                if (activity != null) {
                                                    AdManager.showRewardedAd(
                                                        activity = activity,
                                                        onReward = {
                                                            scope.launch { preferences.unlockAudiogramTheme(name) }
                                                            theme = index
                                                        },
                                                        onDismissedWithoutReward = {
                                                            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.reward_watch_full)) }
                                                        },
                                                        onUnavailable = {
                                                            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.reward_unavailable)) }
                                                        },
                                                    )
                                                } else {
                                                    scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.reward_unavailable)) }
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (theme == index) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = stringResource(R.string.selected_theme),
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            } else if (!isUnlocked) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Lock,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            Text(
                                                if (isUnlocked) name
                                                else "$name · ${context.getString(R.string.unlock_theme)}",
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(6.dp))
                                }
                            }
                            StudioPrimaryButton(
                                text = stringResource(R.string.create_audiogram),
                                enabled = !busy,
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        message = null
                                        runCatching {
                                            AudiogramRenderer.render(
                                                context,
                                                input!!,
                                                File(File(context.cacheDir, "voice_tmp").apply { mkdirs() }, "audiogram_${System.currentTimeMillis()}.mp4"),
                                                square = square,
                                                theme = theme,
                                                title = audiogramTitle.ifBlank { "ReelKit" },
                                            )
                                        }.onSuccess { result = it; isVideo = true }
                                            .onFailure { message = it.message }
                                        busy = false
                                    }
                                },
                            )
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                result?.let { file ->
                    if (file.isFile) {
                        VideoPlayerCard(Uri.fromFile(file))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                runWithStorageSavePermission {
                                    scope.launch {
                                        runCatching {
                                            withContext(Dispatchers.IO) {
                                                val meta = MediaValidator.inspect(context, Uri.fromFile(file)) as? MediaValidationResult.Valid
                                                MediaStoreSaver.save(
                                                    context,
                                                    file,
                                                    if (isVideo) SavedMediaKind.VIDEO else SavedMediaKind.AUDIO,
                                                    "voice_tools",
                                                    durationMs = meta?.info?.durationMs,
                                                    width = meta?.info?.width,
                                                    height = meta?.info?.height,
                                                )
                                            }
                                            AdManager.maybeShowInterstitial(context)
                                            snackbarHostState.showSnackbar(context.getString(R.string.saved_to_gallery))
                                        }.onFailure { message = it.message }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.save)) }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val shareUri = MediaStoreSaver.prepareShareUri(context, file)
                                    AdManager.showInterstitialBeforeAction(context) {
                                        MediaStoreSaver.shareFile(
                                            context,
                                            shareUri,
                                            if (isVideo) "video/mp4" else "audio/*",
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.share)) }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(8.dp))
            }
            FixedHeightAdBannerSlot()
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp))
    }
}
