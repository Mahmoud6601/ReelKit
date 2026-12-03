package com.reelkit.app.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import com.reelkit.app.R

@Composable
fun VideoPlayerCard(uri: Uri, modifier: Modifier = Modifier, seekToMs: Long? = null, endAtMs: Long? = null, onPosition: ((Long) -> Unit)? = null) {
    val context = LocalContext.current
    val player = remember(uri) { ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(uri)); prepare() } }
    var playing by remember(uri) { mutableStateOf(false) }
    var position by remember(uri) { mutableLongStateOf(0L) }
    var duration by remember(uri) { mutableLongStateOf(0L) }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(player, seekToMs) { if (seekToMs != null && kotlin.math.abs(player.currentPosition - seekToMs) > 120L) player.seekTo(seekToMs.coerceAtLeast(0L)) }
    LaunchedEffect(player, endAtMs) { while (true) { position = player.currentPosition.coerceAtLeast(0L); duration = player.duration.takeIf { it > 0 } ?: 0L; onPosition?.invoke(position); playing = player.isPlaying
        if (endAtMs != null && position >= endAtMs && player.isPlaying) { player.pause(); seekToMs?.let { player.seekTo(it) } }
        delay(250)
    } }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            AndroidView(factory = { viewContext -> PlayerView(viewContext).apply { this.player = player; useController = false } }, modifier = Modifier.fillMaxWidth().height(220.dp), update = { view -> view.player = player })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) { Text(stringResource(if (playing) R.string.pause else R.string.play)) }
                Text("${clock(position)} / ${clock(duration)}", modifier = Modifier.padding(top = 12.dp))
            }
            Slider(value = if (duration > 0) position.toFloat().coerceIn(0f, duration.toFloat()) else 0f, onValueChange = { player.seekTo(it.toLong()) }, valueRange = 0f..(duration.coerceAtLeast(1)).toFloat())
        }
    }
}
private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
