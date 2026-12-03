package com.reelkit.app.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.reelkit.app.R
import kotlinx.coroutines.delay

@Composable
fun VideoPlayerCard(
    uri: Uri,
    modifier: Modifier = Modifier,
    seekToMs: Long? = null,
    seekTrigger: Int = 0,
    endAtMs: Long? = null,
    onPosition: ((Long) -> Unit)? = null,
) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
        }
    }
    var playing by remember(uri) { mutableStateOf(false) }
    var position by remember(uri) { mutableLongStateOf(0L) }
    var duration by remember(uri) { mutableLongStateOf(0L) }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    LaunchedEffect(player, seekToMs, seekTrigger) {
        if (seekToMs != null) {
            val target = seekToMs.coerceAtLeast(0L)
            player.seekTo(target)
            position = target
        }
    }

    LaunchedEffect(player, endAtMs) {
        while (true) {
            val currentPos = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.takeIf { it > 0 } ?: 0L
            playing = player.isPlaying
            if (playing) {
                position = currentPos
                onPosition?.invoke(currentPos)
            } else if (seekToMs == null) {
                position = currentPos
            }
            if (endAtMs != null && currentPos >= endAtMs && playing) {
                player.pause()
                seekToMs?.let {
                    player.seekTo(it)
                    position = it
                }
            }
            delay(200)
        }
    }

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            AndroidView(
                factory = { viewContext ->
                    PlayerView(viewContext).apply {
                        this.player = player
                        useController = false
                    }
                },
                modifier = Modifier.fillMaxWidth().height(220.dp),
                update = { view -> view.player = player },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
                    Text(stringResource(if (playing) R.string.pause else R.string.play))
                }
                Text("${clock(position)} / ${clock(duration)}", modifier = Modifier.padding(top = 12.dp))
            }
            Slider(
                value = if (duration > 0) position.toFloat().coerceIn(0f, duration.toFloat()) else 0f,
                onValueChange = {
                    val target = it.toLong()
                    position = target
                    player.seekTo(target)
                    onPosition?.invoke(target)
                },
                valueRange = 0f..(duration.coerceAtLeast(1)).toFloat(),
            )
        }
    }
}

private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
