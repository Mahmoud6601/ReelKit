package com.reelkit.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.app.PendingIntent
import android.content.IntentSender
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.reelkit.app.R
import com.reelkit.app.data.db.*
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.vault.VaultCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LibraryViewModel(private val container: AppContainer) {
    fun media(query: String, collection: Long?, type: MediaType?, tag: String?) = container.database.mediaDao().filtered(query, collection, type, tag)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(container: AppContainer, onOpenTool: (String, Uri) -> Unit = { _, _ -> }) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val vm = remember(container) { LibraryViewModel(container) }
    var query by remember { mutableStateOf("") }; var collection by remember { mutableStateOf<Long?>(null) }; var type by remember { mutableStateOf<MediaType?>(null) }; var tag by remember { mutableStateOf<String?>(null) }
    var deleteOriginal by remember { mutableStateOf<Uri?>(null) }; val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { deleteOriginal = null }
    var selected by remember { mutableStateOf<MediaItemEntity?>(null) }; var collectionDialog by remember { mutableStateOf(false) }; var editTarget by remember { mutableStateOf<CollectionEntity?>(null) }; var message by remember { mutableStateOf<String?>(null) }
    val items by remember(query, collection, type, tag) { vm.media(query, collection, type, tag) }.collectAsStateWithLifecycle(emptyList())
    val collections by container.database.collectionDao().observeAll().collectAsStateWithLifecycle(emptyList())
    val tags by container.database.tagDao().observeAll().collectAsStateWithLifecycle(emptyList())
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReelKitTopBar(stringResource(R.string.library))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search_library)) }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true, shape = RoundedCornerShape(18.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(type == null, { type = null }, label = { Text(stringResource(R.string.filter_all)) }) }
            MediaType.entries.forEach { t -> item { FilterChip(type == t, { type = t }, label = { Text(stringResource(when (t) { MediaType.VIDEO -> R.string.type_video; MediaType.AUDIO -> R.string.type_audio; MediaType.IMAGE -> R.string.type_image; MediaType.STICKER -> R.string.type_sticker })) }) } }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(collection == null, { collection = null }, label = { Text(stringResource(R.string.all_media)) }) }
            items(collections, key = { it.id }) { c -> FilterChip(collection == c.id, { collection = c.id }, label = { Text(collectionName(c)) }, trailingIcon = if (!c.isSystem) ({ androidx.compose.material3.IconButton(onClick = { editTarget = c; collectionDialog = true }) { Text("⋮") } }) else null) }
            item { AssistChip(onClick = { editTarget = null; collectionDialog = true }, label = { Text(stringResource(R.string.new_collection)) }, leadingIcon = { Icon(Icons.Rounded.Add, null) }) }
        }
        if (tags.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { item { FilterChip(tag == null, { tag = null }, label = { Text(stringResource(R.string.filter_tags)) }) }; items(tags) { t -> FilterChip(tag == t.name, { tag = t.name }, label = { Text("#${t.name}") }) } }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (items.isEmpty()) Text(stringResource(R.string.empty_library), modifier = Modifier.weight(1f).wrapContentSize()) else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.id }) { item -> Card(Modifier.fillMaxWidth().clickable { selected = item }) { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(Icons.Rounded.VideoLibrary, null, tint = MaterialTheme.colorScheme.primary); Column(Modifier.weight(1f)) { Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${item.mediaType} · ${item.sourceTool}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Text("›") } } }
        }
        com.reelkit.app.ads.AdBannerSlot()
    }
    deleteOriginal?.let { uri -> AlertDialog(onDismissRequest = { deleteOriginal = null }, title = { Text(stringResource(R.string.move_to_vault)) }, text = { Text(stringResource(R.string.remove_original_confirm)) }, confirmButton = { TextButton(onClick = { if (Build.VERSION.SDK_INT >= 30) { val request = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)); deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build()) } else deleteOriginal = null }) { Text(stringResource(R.string.remove_original)) } }, dismissButton = { TextButton(onClick = { deleteOriginal = null }) { Text(stringResource(R.string.keep_original)) } }) }
    if (collectionDialog) CollectionEditorDialog(editTarget, onDismiss = { collectionDialog = false }, onDelete = { existing -> scope.launch { container.database.mediaDao().clearCollection(existing.id); container.database.collectionDao().delete(existing.id) }; collectionDialog = false }) { name, icon, color -> scope.launch { if (editTarget == null) container.database.collectionDao().insert(CollectionEntity(name = name, iconName = icon, colorHex = color)) else container.database.collectionDao().update(editTarget!!.id, name, icon, color) }; collectionDialog = false }
    selected?.let { item ->
        val itemTags by container.database.mediaDao().tagsFor(item.id).collectAsStateWithLifecycle(emptyList()); var rename by remember(item.id) { mutableStateOf(item.title) }; var tagText by remember(item.id) { mutableStateOf("") }; var confirmDelete by remember(item.id) { mutableStateOf(false) }
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (item.mediaType == MediaType.VIDEO || item.mediaType == MediaType.AUDIO) VideoPlayerCard(Uri.parse(item.uriString)) else AsyncImage(model = item.uriString, contentDescription = item.title, modifier = Modifier.fillMaxWidth().height(220.dp))
                OutlinedTextField(rename, { rename = it }, label = { Text(stringResource(R.string.rename)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Button(onClick = { scope.launch { container.database.mediaDao().upsert(item.copy(title = rename)) } }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.rename)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { OutlinedTextField(tagText, { tagText = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.add_tag)) }, singleLine = true); TextButton(onClick = { scope.launch { val n = tagText.trim(); if (n.isNotEmpty()) { container.database.tagDao().insert(TagEntity(name = n)); container.database.tagDao().idFor(n)?.let { container.database.tagDao().link(MediaTagCrossRef(item.id, it)) }; tagText = "" } } }) { Text(stringResource(R.string.add)) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { itemTags.forEach { t -> InputChip(true, onClick = { scope.launch { container.database.tagDao().idFor(t.name)?.let { container.database.tagDao().unlink(item.id, it) } } }, label = { Text("#${t.name} ×") }) } }
                Text(stringResource(R.string.move_to_collection))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(collections.size) { i -> val c = collections[i]; AssistChip(onClick = { scope.launch { container.database.mediaDao().moveToCollection(item.id, c.id) } }, label = { Text(collectionName(c)) }) } }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { runCatching { MediaStoreSaver.shareFile(context, item.filePath?.let(::File)?.takeIf { it.exists() }?.let { MediaStoreSaver.shareUriForFile(context, it) } ?: Uri.parse(item.uriString), if (item.mediaType == MediaType.AUDIO) "audio/*" else "video/*") }.onFailure { message = it.message } }) { Text(stringResource(R.string.share)) }
                    OutlinedButton(onClick = { scope.launch { runCatching { val target = withContext(Dispatchers.IO) { val source = item.filePath?.let(::File) ?: File(context.cacheDir, "library_${item.id}").also { out -> context.contentResolver.openInputStream(Uri.parse(item.uriString))!!.use { src -> out.outputStream().use(src::copyTo) } }; val output = File(context.filesDir, "vault/${item.id}_${source.name}.rkv"); output.parentFile?.mkdirs(); VaultCrypto.encrypt(source, output); source.delete(); output }; container.database.mediaDao().upsert(item.copy(filePath = target.absolutePath, uriString = Uri.fromFile(target).toString(), isInVault = true)); if (Build.VERSION.SDK_INT >= 30 && Uri.parse(item.uriString).authority == MediaStore.AUTHORITY) deleteOriginal = Uri.parse(item.uriString); selected = null }.onFailure { message = it.message } } }) { Text(stringResource(R.string.move_to_vault)) }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("tool/status-splitter" to R.string.status_splitter, "tool/video-compressor" to R.string.video_compressor, "tool/audio-extractor" to R.string.audio_extractor, "tool/vertical-blur" to R.string.vertical_blur, "tool/quick-edit" to R.string.quick_edit, "tool/frame-grabber" to R.string.frame_grabber, "tool/sticker-maker" to R.string.sticker_maker).forEach { (route, label) -> item { AssistChip(onClick = { onOpenTool(route, item.filePath?.let(::File)?.takeIf { it.exists() }?.let { MediaStoreSaver.shareUriForFile(context, it) } ?: Uri.parse(item.uriString)); selected = null }, label = { Text(stringResource(label)) }) } } }
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.delete)) }
            }
        }
        if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text(stringResource(R.string.delete)) }, text = { Text(stringResource(R.string.delete_media_confirm)) }, confirmButton = { TextButton(onClick = { scope.launch { container.database.mediaDao().delete(item.id); item.filePath?.let(::File)?.delete() }; confirmDelete = false; selected = null }) { Text(stringResource(R.string.delete)) } }, dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable
private fun collectionName(collection: CollectionEntity): String = when (collection.name) { "Favorites" -> stringResource(R.string.favorites); "Recipes" -> stringResource(R.string.recipes); "Workouts" -> stringResource(R.string.workouts); "Work" -> stringResource(R.string.work); "Memes" -> stringResource(R.string.memes); else -> collection.name }

@Composable
private fun CollectionEditorDialog(existing: CollectionEntity?, onDismiss: () -> Unit, onDelete: (CollectionEntity) -> Unit, onSave: (String, String, String) -> Unit) {
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }; var accent by remember(existing?.id) { mutableIntStateOf(0) }
    val colors = listOf("#FF6F61", "#7B61FF", "#22D3EE", "#10B981", "#F59E0B"); val icons = listOf("folder", "favorite", "movie", "music", "star"); var iconIndex by remember(existing?.id) { mutableIntStateOf(icons.indexOf(existing?.iconName).coerceAtLeast(0)) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) stringResource(R.string.new_collection) else stringResource(R.string.edit_collection)) }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.collection_name)) }); LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(colors.size) { index -> FilterChip(accent == index, { accent = index }, label = { Text(stringResource(listOf(R.string.color_coral, R.string.color_violet, R.string.color_cyan, R.string.color_emerald, R.string.color_amber)[index])) }) } }; val iconGlyphs = listOf("▣", "♥", "▶", "♫", "★"); LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(iconGlyphs.size) { index -> FilterChip(iconIndex == index, { iconIndex = index }, label = { Text(iconGlyphs[index]) }) } }; if (existing != null) TextButton(onClick = { onDelete(existing) }) { Text(stringResource(R.string.delete_collection)) } } }, confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim(), icons[iconIndex], colors[accent]) }) { Text(stringResource(R.string.save)) } }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } })
}
