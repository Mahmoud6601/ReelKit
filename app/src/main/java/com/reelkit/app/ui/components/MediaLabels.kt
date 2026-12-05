package com.reelkit.app.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.ImageLoader
import android.os.Build
import coil.decode.ImageDecoderDecoder
import coil.decode.GifDecoder
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.reelkit.app.R
import com.reelkit.app.data.db.CollectionEntity
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType

@Composable
fun localizedCollectionName(collection: CollectionEntity): String = when (collection.name) {
    "Favorites" -> stringResource(R.string.favorites)
    "Recipes" -> stringResource(R.string.recipes)
    "Workouts" -> stringResource(R.string.workouts)
    "Work" -> stringResource(R.string.work)
    "Memes" -> stringResource(R.string.memes)
    else -> collection.name
}

@Composable
fun localizedMediaType(type: MediaType): String = when (type) {
    MediaType.VIDEO -> stringResource(R.string.type_video)
    MediaType.AUDIO -> stringResource(R.string.type_audio)
    MediaType.IMAGE -> stringResource(R.string.type_image)
    MediaType.STICKER -> stringResource(R.string.type_sticker)
}

@Composable
fun localizedSourceTool(sourceTool: String): String = when (sourceTool) {
    "tool/status-splitter", "status-splitter" -> stringResource(R.string.source_tool_status_splitter)
    "tool/video-compressor", "video-compressor" -> stringResource(R.string.source_tool_compressor)
    "tool/audio-extractor", "audio-extractor" -> stringResource(R.string.source_tool_audio)
    "tool/vertical-blur", "vertical-blur" -> stringResource(R.string.source_tool_vertical)
    "tool/quick-edit", "quick-edit" -> stringResource(R.string.source_tool_quick_edit)
    "tool/frame-grabber", "frame-grabber" -> stringResource(R.string.source_tool_frame)
    "status_saver" -> stringResource(R.string.source_tool_status_saver)
    "sticker_maker" -> stringResource(R.string.source_tool_sticker)
    "voice_tools" -> stringResource(R.string.source_tool_voice)
    "public_link" -> stringResource(R.string.source_tool_link)
    "vault", "vault_restore" -> stringResource(R.string.source_tool_vault)
    else -> sourceTool
}

@Composable
fun rememberVideoImageLoader(): ImageLoader {
    val context = LocalContext.current
    val loader = remember(context) {
        ImageLoader.Builder(context)
            .components {
                add(VideoFrameDecoder.Factory())
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
            }
            .build()
    }
    DisposableEffect(loader) {
        onDispose { loader.shutdown() }
    }
    return loader
}

@Composable
fun MediaThumbnail(item: MediaItemEntity, imageLoader: ImageLoader, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    when (item.mediaType) {
        MediaType.AUDIO -> Icon(Icons.Rounded.Audiotrack, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = modifier.size(48.dp))
        MediaType.IMAGE, MediaType.STICKER, MediaType.VIDEO -> {
            val request = remember(item.uriString, item.mediaType) {
                ImageRequest.Builder(context)
                    .data(item.uriString.toUri())
                    .apply { if (item.mediaType == MediaType.VIDEO) videoFrameMillis(500) }
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = modifier.size(54.dp).clip(RoundedCornerShape(12.dp)),
            )
        }
    }
}

fun shareMimeForType(type: MediaType): String = when (type) {
    MediaType.AUDIO -> "audio/*"
    MediaType.IMAGE, MediaType.STICKER -> "image/*"
    MediaType.VIDEO -> "video/*"
}
