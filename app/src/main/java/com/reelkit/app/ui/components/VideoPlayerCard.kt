package com.reelkit.app.ui.components

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.reelkit.app.R
import com.reelkit.app.ui.theme.ReelKitPalette
import kotlinx.coroutines.delay
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

/** Releases decoder resources before an exporter needs the same codec channels. */
class PreviewPlayerHandle() {
    internal class Lease(
        private val stop: () -> Unit,
        private val clearVideoSurface: () -> Unit,
        private val release: () -> Unit,
    ) {
        val released = AtomicBoolean(false)
        private var detachView: (() -> Unit)? = null

        fun registerDetachCallback(callback: () -> Unit) {
            if (released.get()) callback() else detachView = callback
        }

        fun releaseNow() {
            if (!released.compareAndSet(false, true)) return
            runCatching(stop)
            runCatching(clearVideoSurface)
            runCatching { detachView?.invoke() }
            detachView = null
            runCatching(release)
        }
    }

    private val leases = mutableSetOf<Lease>()
    internal var releaseEpoch by mutableLongStateOf(0L)
        private set

    internal constructor(stop: () -> Unit, clearVideoSurface: () -> Unit, release: () -> Unit) : this() {
        leases += Lease(stop, clearVideoSurface, release)
    }

    internal fun attach(player: ExoPlayer): Lease {
        return Lease(player::stop, player::clearVideoSurface, player::release).also { leases += it }
    }

    internal fun detach(lease: Lease) {
        lease.releaseNow()
        leases -= lease
    }

    /** Returns only after stop, surface clearing, and release have run on the main thread. */
    fun releaseNow() {
        val action = {
            if (leases.any { !it.released.get() }) {
                leases.forEach { it.releaseNow() }
                releaseEpoch++
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action() else {
            val task = FutureTask<Unit> { action() }
            check(Handler(Looper.getMainLooper()).post(task)) { "Main thread is unavailable" }
            task.get()
        }
    }
}

@Composable
fun VideoPlayerCard(
    uri: Uri,
    modifier: Modifier = Modifier,
    seekToMs: Long? = null,
    seekTrigger: Int = 0,
    endAtMs: Long? = null,
    onPosition: ((Long) -> Unit)? = null,
    active: Boolean = true,
    handle: PreviewPlayerHandle? = null,
) {
    val context = LocalContext.current
    val previewHandle = handle ?: remember { PreviewPlayerHandle() }
    LaunchedEffect(active, previewHandle) {
        if (!active) previewHandle.releaseNow()
    }
    if (!active) {
        Card(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
            Box(
                modifier = Modifier.fillMaxWidth().height(206.dp).background(ReelKitPalette.playerCanvas),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White.copy(alpha = .5f))
            }
        }
        return
    }
    val player = remember(uri, previewHandle, previewHandle.releaseEpoch) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = false
        }
    }
    val playerLease = remember(player) { previewHandle.attach(player) }
    var playing by remember(uri) { mutableStateOf(false) }
    var position by remember(uri) { mutableLongStateOf(0L) }
    var duration by remember(uri) { mutableLongStateOf(0L) }
    var isBuffering by remember(uri) { mutableStateOf(false) }
    var playbackError by remember(uri) { mutableStateOf<String?>(null) }
    var isDragging by remember(uri) { mutableStateOf(false) }
    var dragPosition by remember(uri) { mutableLongStateOf(0L) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    playbackError = null
                    duration = player.duration.coerceAtLeast(0L)
                    if (!isDragging) position = player.currentPosition.coerceAtLeast(0L)
                } else if (playbackState == Player.STATE_ENDED) {
                    playing = false
                    position = duration
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (!isDragging) position = player.currentPosition.coerceAtLeast(0L)
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playing = false
                playbackError = error.localizedMessage ?: context.getString(R.string.player_error)
            }
        }
        player.addListener(listener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && !playerLease.released.get()) player.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            if (!playerLease.released.get()) player.removeListener(listener)
            owner.lifecycle.removeObserver(observer)
            previewHandle.detach(playerLease)
        }
    }

    LaunchedEffect(player, seekToMs, seekTrigger) {
        if (seekToMs != null && !playerLease.released.get()) {
            val target = seekToMs.coerceAtLeast(0L)
            player.seekTo(target)
            position = target
        }
    }

    LaunchedEffect(player, playing, endAtMs) {
        if (!playing) return@LaunchedEffect
        while (playing && !playerLease.released.get()) {
            val currentPos = player.currentPosition.coerceAtLeast(0L)
            val currentDur = player.duration.coerceAtLeast(0L)
            if (currentDur > 0L) duration = currentDur
            if (!isDragging) {
                position = currentPos
                onPosition?.invoke(currentPos)
            }
            if (endAtMs != null && currentPos >= endAtMs) {
                player.pause()
                seekToMs?.let {
                    player.seekTo(it)
                    position = it
                }
                break
            }
            delay(200)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = ReelKitPalette.cardElevation),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(206.dp)
                    .background(ReelKitPalette.playerCanvas),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    factory = { viewContext ->
                        PlayerView(viewContext).apply {
                            this.player = player
                            useController = false
                            playerLease.registerDetachCallback { if (this.player === player) this.player = null }
                        }
                    },
                    update = { view ->
                        playerLease.registerDetachCallback { if (view.player === player) view.player = null }
                        if (playerLease.released.get()) view.player = null
                        else if (view.player !== player) view.player = player
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                if (isBuffering && playbackError == null) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(ReelKitPalette.playerScrim),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp),
                            strokeWidth = 3.dp,
                        )
                    }
                }
                playbackError?.let { err ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ReelKitPalette.playerScrim)
                            .padding(20.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = ReelKitPalette.coralBright,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = err,
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
                        )
                        OutlinedButton(
                            onClick = {
                                playbackError = null
                                player.prepare()
                                player.play()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                        ) {
                            Text(stringResource(R.string.retry), color = Color.White)
                        }
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { if (player.isPlaying) player.pause() else player.play() },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    ) {
                        Icon(
                            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    val shownPosition = if (isDragging) dragPosition else position
                    Slider(
                        value = if (duration > 0) shownPosition.toFloat().coerceIn(0f, duration.toFloat()) else 0f,
                        onValueChange = {
                            isDragging = true
                            dragPosition = it.toLong()
                        },
                        onValueChangeFinished = {
                            val target = dragPosition.coerceIn(0L, duration.coerceAtLeast(0L))
                            position = target
                            player.seekTo(target)
                            onPosition?.invoke(target)
                            isDragging = false
                        },
                        valueRange = 0f..(duration.coerceAtLeast(1)).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "${clock(shownPosition)} / ${clock(duration)}",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
