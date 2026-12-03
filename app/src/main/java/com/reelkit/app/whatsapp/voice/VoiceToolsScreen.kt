package com.reelkit.app.whatsapp.voice

import android.app.Activity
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
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.reelkit.app.R
import com.reelkit.app.ads.AdBannerSlot
import com.reelkit.app.ads.AdManager
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.ui.components.ReelKitTopBar
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun VoiceToolsScreen(initialUri: Uri? = null, preferences: UserPreferencesRepository, onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var input by remember { mutableStateOf(initialUri) }
    var selectedAudio by remember { mutableStateOf(listOf<Uri>()) }
    var result by remember { mutableStateOf<File?>(null) }
    var isVideo by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var theme by remember { mutableIntStateOf(0) }
    var mp3 by remember { mutableStateOf(false) }
    val unlocked by preferences.preferences.collectAsState(initial = null)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { input = it; result = null }
    val multi = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { selectedAudio = it; result = null }
    val previewPlayer = remember(input) { input?.let { ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(it)); prepare() } } }
    DisposableEffect(previewPlayer) { onDispose { previewPlayer?.release() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ReelKitTopBar(stringResource(R.string.voice_tools), onBack)
        TabRow(selectedTabIndex = tab) {
            listOf(R.string.convert, R.string.merge, R.string.audiogram_video).forEachIndexed { index, label ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(label)) })
            }
        }
        when (tab) {
            0 -> {
                OutlinedButton(onClick = { picker.launch("audio/*") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.choose_audio)) }
                input?.let { TextButton(onClick = { previewPlayer?.let { player -> if(player.isPlaying) player.pause() else player.play() } }) { Text(stringResource(if(previewPlayer?.isPlaying == true) R.string.pause else R.string.play)) } }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text(stringResource(R.string.mp3), Modifier.weight(1f)); Switch(checked = mp3, onCheckedChange = { mp3 = it }) }
                Button(enabled = input != null, onClick = { scope.launch { runCatching { val ext = if (mp3) "mp3" else "m4a"; VoiceToolsEngine.convert(context, input!!, File(context.cacheDir, "voice_${System.currentTimeMillis()}.$ext"), mp3) }.onSuccess { result = it; isVideo = false }.onFailure { message = it.message } } }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (mp3) R.string.convert_mp3 else R.string.convert_m4a)) }
            }
            1 -> {
                OutlinedButton(onClick = { multi.launch("audio/*") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.choose_multiple_audio)) }
                selectedAudio.forEachIndexed { index, uri ->
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(uri.lastPathSegment.orEmpty(), Modifier.weight(1f), maxLines = 1)
                        TextButton(enabled = index > 0, onClick = { selectedAudio = selectedAudio.toMutableList().also { val v=it.removeAt(index); it.add(index-1,v) } }) { Text("↑") }
                        TextButton(enabled = index < selectedAudio.lastIndex, onClick = { selectedAudio = selectedAudio.toMutableList().also { val v=it.removeAt(index); it.add(index+1,v) } }) { Text("↓") }
                    }
                }
                Button(enabled = selectedAudio.size >= 2, onClick = { scope.launch { runCatching { VoiceToolsEngine.merge(context, selectedAudio, File(context.cacheDir, "merged_${System.currentTimeMillis()}.m4a")) }.onSuccess { result=it; isVideo=false }.onFailure { message=it.message } } }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.merge_voice_notes)) }
            }
            else -> {
                OutlinedButton(onClick = { picker.launch("audio/*") }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.choose_audio)) }
                Text(stringResource(R.string.audiogram_theme))
                AudiogramRenderer.themes.forEachIndexed { index, name ->
                    val isUnlocked = index < 3 || name in (unlocked?.unlockedAudiogramThemes ?: emptySet())
                    OutlinedButton(onClick = {
                        if (isUnlocked) theme = index
                        else (context as? Activity)?.let { activity -> AdManager.showRewardedAd(activity, { scope.launch { preferences.unlockAudiogramTheme(name); theme=index } }, { scope.launch { preferences.unlockAudiogramTheme(name); theme=index } }) } ?: run { scope.launch { preferences.unlockAudiogramTheme(name); theme=index } }
                    }, modifier = Modifier.fillMaxWidth()) { Text((if (theme==index) "✓ " else "") + name + if(isUnlocked) "" else " · "+context.getString(R.string.unlock_theme)) }
                }
                Button(enabled = input != null, onClick = { scope.launch { runCatching { AudiogramRenderer.render(context,input!!,File(context.cacheDir,"audiogram_${System.currentTimeMillis()}.mp4"),theme=theme) }.onSuccess { result=it; isVideo=true }.onFailure { message=it.message } } }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.create_audiogram)) }
            }
        }
        result?.let { file ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { runCatching { MediaStoreSaver.save(context,file,if(isVideo) SavedMediaKind.VIDEO else SavedMediaKind.AUDIO,"voice_tools") }.onFailure { message=it.message } } }) { Text(stringResource(R.string.save)) }
                OutlinedButton(onClick = { MediaStoreSaver.shareFile(context,MediaStoreSaver.shareUriForFile(context,file),if(isVideo) "video/mp4" else "audio/*") }) { Text(stringResource(R.string.share)) }
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(24.dp))
        AdBannerSlot()
    }
}
