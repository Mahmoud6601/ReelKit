package com.reelkit.app.ui.screens

import com.reelkit.app.vault.VaultIntakeItem
import com.reelkit.app.vault.VaultIntakeManifest
import com.reelkit.app.vault.writeVaultIntakeManifest
import android.app.Activity
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.reelkit.app.R
import com.reelkit.app.data.db.CollectionEntity
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaTagCrossRef
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.data.db.TagEntity
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.FixedHeightAdBannerSlot
import com.reelkit.app.ui.components.StudioChoiceChip
import com.reelkit.app.ui.components.MediaThumbnail
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.components.localizedCollectionName
import com.reelkit.app.ui.components.localizedMediaType
import com.reelkit.app.ui.components.localizedSourceTool
import com.reelkit.app.ui.components.rememberVideoImageLoader
import com.reelkit.app.ui.components.shareMimeForType
import com.reelkit.app.ui.theme.ReelKitPalette
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.VaultThumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LibraryUiState(
    val isLoading: Boolean = true,
    val items: List<MediaItemEntity> = emptyList(),
)

private data class LibraryFilters(
    val query: String,
    val collection: Long?,
    val type: MediaType?,
    val tag: String?,
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryViewModel(private val container: AppContainer) : ViewModel() {
    private val queryFlow = MutableStateFlow("")
    private val collectionFlow = MutableStateFlow<Long?>(null)
    private val typeFlow = MutableStateFlow<MediaType?>(null)
    private val tagFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<LibraryUiState> = combine(
        queryFlow.debounce(300L),
        collectionFlow,
        typeFlow,
        tagFlow,
    ) { q, c, t, tg ->
        LibraryFilters(com.reelkit.app.data.db.escapeLikeQuery(q), c, t, tg)
    }.flatMapLatest { f ->
        container.database.mediaDao().filtered(f.query, f.collection, f.type, f.tag)
            .map { LibraryUiState(isLoading = false, items = it) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), LibraryUiState(isLoading = true))

    fun setFilters(query: String, collection: Long?, type: MediaType?, tag: String?) {
        queryFlow.value = query
        collectionFlow.value = collection
        typeFlow.value = type
        tagFlow.value = tag
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LibraryViewModel(container) as T
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(container: AppContainer, onOpenTool: (String, Uri) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: LibraryViewModel = viewModel(factory = LibraryViewModel.Factory(container))
    val imageLoader = rememberVideoImageLoader()
    val snackbarHostState = remember { SnackbarHostState() }
    var query by rememberSaveable { mutableStateOf("") }
    var collection by rememberSaveable { mutableStateOf<Long?>(null) }
    var typeName by rememberSaveable { mutableStateOf<String?>(null) }
    val type = typeName?.let { runCatching { MediaType.valueOf(it) }.getOrNull() }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteOriginal by remember { mutableStateOf<Uri?>(null) }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { deleteOriginal = null }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var collectionDialog by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<CollectionEntity?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query, collection, type, tag) {
        vm.setFilters(query, collection, type, tag)
    }

    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val items = uiState.items
    val selected = items.firstOrNull { it.id == selectedId }
    val collections by container.database.collectionDao().observeAll().collectAsStateWithLifecycle(emptyList())
    val tags by container.database.tagDao().observeAll().collectAsStateWithLifecycle(emptyList())

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ReelKitTopBar(stringResource(R.string.library))
            Column(
                Modifier.weight(1f).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.search_library)) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                )
                FadedFilterRow {
                    item { StudioChoiceChip(type == null, { typeName = null }, stringResource(R.string.filter_all)) }
                    MediaType.entries.forEach { t ->
                        item {
                            StudioChoiceChip(type == t, { typeName = t.name }, localizedMediaType(t))
                        }
                    }
                }
                FadedFilterRow {
                    item { StudioChoiceChip(collection == null, { collection = null }, stringResource(R.string.all_media)) }
                    items(collections, key = { it.id }) { c ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StudioChoiceChip(
                                collection == c.id,
                                { collection = c.id },
                                localizedCollectionName(c),
                            )
                            if (!c.isSystem) {
                                IconButton(
                                    onClick = { editTarget = c; collectionDialog = true },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.collection_options))
                                }
                            }
                        }
                    }
                    item {
                        AssistChip(
                            onClick = { editTarget = null; collectionDialog = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                            label = { Text(stringResource(R.string.new_collection)) },
                            leadingIcon = { Icon(Icons.Rounded.Add, null) },
                        )
                    }
                }
                if (tags.isNotEmpty()) {
                    FadedFilterRow {
                        item { StudioChoiceChip(tag == null, { tag = null }, stringResource(R.string.filter_tags)) }
                        items(tags) { t -> StudioChoiceChip(tag == t.name, { tag = t.name }, "#${t.name}") }
                    }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (uiState.isLoading) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (items.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        EmptyStateCard(
                            title = stringResource(R.string.empty_library),
                            detail = stringResource(R.string.empty_library_hint),
                            icon = Icons.Rounded.VideoLibrary,
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(items, key = { it.id }) { item ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { selectedId = item.id },
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
                                elevation = CardDefaults.cardElevation(defaultElevation = ReelKitPalette.cardElevation),
                            ) {
                                Row(
                                    Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    MediaThumbnail(item, imageLoader)
                                    Column(Modifier.weight(1f)) {
                                        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${localizedMediaType(item.mediaType)} · ${localizedSourceTool(item.sourceTool)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            FixedHeightAdBannerSlot()
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp))
    }

    deleteOriginal?.let { uri ->
        AlertDialog(
            onDismissRequest = { deleteOriginal = null },
            title = { Text(stringResource(R.string.move_to_vault)) },
            text = { Text(stringResource(R.string.remove_original_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= 30 && uri.authority == MediaStore.AUTHORITY) {
                        runCatching {
                            val safeUri = MediaStoreSaver.resolveMediaStoreDeleteUri(context, uri) ?: error(context.getString(R.string.error_generic))
                            val request = MediaStore.createDeleteRequest(context.contentResolver, listOf(safeUri))
                            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
                        }.onFailure {
                            deleteOriginal = null
                            scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.error_generic)) }
                        }
                    } else {
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                if (uri.scheme == "file") uri.path?.let(::File)?.delete()
                                else context.contentResolver.delete(uri, null, null)
                            }
                        }
                        deleteOriginal = null
                    }
                }) { Text(stringResource(R.string.remove_original)) }
            },
            dismissButton = { TextButton(onClick = { deleteOriginal = null }) { Text(stringResource(R.string.keep_original)) } },
        )
    }

    var deleteCollectionTarget by remember { mutableStateOf<CollectionEntity?>(null) }
    if (collectionDialog) {
        CollectionEditorDialog(
            editTarget,
            onDismiss = { collectionDialog = false },
            onDelete = { existing ->
                deleteCollectionTarget = existing
                collectionDialog = false
            },
        ) { name, icon, color ->
            scope.launch {
                if (editTarget == null) container.database.collectionDao().insert(CollectionEntity(name = name, iconName = icon, colorHex = color))
                else editTarget?.let { container.database.collectionDao().update(it.id, name, icon, color) }
            }
            collectionDialog = false
        }
    }

    deleteCollectionTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCollectionTarget = null },
            title = { Text(stringResource(R.string.delete_collection)) },
            text = { Text(stringResource(R.string.delete_collection_confirm, target.name)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        container.database.mediaDao().clearCollection(target.id)
                        container.database.collectionDao().delete(target.id)
                    }
                    deleteCollectionTarget = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCollectionTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    selected?.let { item ->
        val itemTags by container.database.mediaDao().tagsFor(item.id).collectAsStateWithLifecycle(emptyList())
        var rename by remember(item.id) { mutableStateOf(item.title) }
        var tagText by remember(item.id) { mutableStateOf("") }
        var confirmDelete by remember(item.id) { mutableStateOf(false) }
        var sheetError by remember(item.id) { mutableStateOf<String?>(null) }
        ModalBottomSheet(onDismissRequest = { selectedId = null }) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (item.mediaType == MediaType.VIDEO || item.mediaType == MediaType.AUDIO) {
                    VideoPlayerCard(item.uriString.toUri())
                } else {
                    AsyncImage(model = item.uriString, imageLoader = imageLoader, contentDescription = item.title, modifier = Modifier.fillMaxWidth().height(220.dp))
                }
                sheetError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(rename, { rename = it }, label = { Text(stringResource(R.string.rename)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Button(
                    enabled = rename.isNotBlank(),
                    onClick = {
                        val trimmed = rename.trim()
                        scope.launch {
                            container.database.mediaDao().upsert(item.copy(title = trimmed))
                            snackbarHostState.showSnackbar(context.getString(R.string.renamed_ok))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.rename)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(tagText, { tagText = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.add_tag)) }, singleLine = true)
                    TextButton(onClick = {
                        scope.launch {
                            val n = tagText.trim()
                            if (n.isNotEmpty()) {
                                container.database.tagDao().insert(TagEntity(name = n))
                                container.database.tagDao().idFor(n)?.let { container.database.tagDao().link(MediaTagCrossRef(item.id, it)) }
                                tagText = ""
                            }
                        }
                    }) { Text(stringResource(R.string.add)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemTags.forEach { t ->
                        InputChip(
                            selected = true,
                            onClick = { scope.launch { container.database.tagDao().idFor(t.name)?.let { container.database.tagDao().unlink(item.id, it) } } },
                            label = { Text("#${t.name}") },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.remove_tag),
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                        )
                    }
                }
                Text(stringResource(R.string.move_to_collection))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(collections.size) { i ->
                        val c = collections[i]
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    container.database.mediaDao().moveToCollection(item.id, c.id)
                                    com.reelkit.app.ads.AdManager.maybeShowInterstitial(context)
                                    snackbarHostState.showSnackbar(context.getString(R.string.saved_to_collection))
                                }
                            },
                            label = { Text(localizedCollectionName(c)) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            sheetError = null
                            runCatching {
                                val shareUri = item.filePath?.let(::File)?.takeIf { it.isFile }?.let {
                                    MediaStoreSaver.prepareShareUri(context, it)
                                } ?: item.uriString.toUri()
                                com.reelkit.app.ads.AdManager.showInterstitialBeforeAction(context) {
                                    MediaStoreSaver.shareFile(context, shareUri, shareMimeForType(item.mediaType))
                                }
                            }.onFailure {
                                sheetError = it.message
                                message = it.message
                            }
                        }
                    }) { Text(stringResource(R.string.share)) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            sheetError = null
                            runCatching {
                                if (container.preferences.preferences.first().vaultPinHash == null) {
                                    val entry = VaultIntakeItem(
                                        sourceUriOrPath = item.filePath?.let { Uri.fromFile(File(it)).toString() } ?: item.uriString,
                                        deleteFilePathsAfterImport = listOfNotNull(item.filePath),
                                        sourceLibraryMediaId = item.id,
                                        mediaStoreDeleteUri = if (item.filePath == null) MediaStoreSaver.resolveMediaStoreDeleteUri(context, item.uriString.toUri())?.toString() else null,
                                    )
                                    val manifest = withContext(Dispatchers.IO) { writeVaultIntakeManifest(context, listOf(entry)) }
                                    selectedId = null
                                    onOpenTool("vault", Uri.fromFile(manifest))
                                    return@launch
                                }
                                val (existingFile, sourceUri, output) = withContext(Dispatchers.IO) {
                                    val existingFile = item.filePath?.let(::File)?.takeIf { it.isFile }
                                    val sourceUri = item.uriString.toUri()
                                    val expectedBytes = existingFile?.length()
                                        ?: runCatching {
                                            context.contentResolver.query(sourceUri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                                                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                                                if (cursor.moveToFirst() && sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                                                    cursor.getLong(sizeIndex).takeIf { it >= 0L }
                                                } else null
                                            }
                                        }.getOrNull()
                                        ?: runCatching {
                                            context.contentResolver.openAssetFileDescriptor(sourceUri, "r")?.use { it.length.takeIf { size -> size >= 0L } }
                                        }.getOrNull()
                                        ?: item.sizeBytes.coerceAtLeast(0L)
                                    val spaceReserve = 8L * 1024 * 1024
                                    val ext = when (item.mediaType) {
                                        MediaType.IMAGE -> "jpg"
                                        MediaType.STICKER -> "webp"
                                        MediaType.AUDIO -> "m4a"
                                        MediaType.VIDEO -> "mp4"
                                    }
                                    val availableBytes = StatFs(context.filesDir.absolutePath).availableBytes
                                    if (availableBytes < spaceReserve || expectedBytes > availableBytes - spaceReserve) {
                                        throw IllegalStateException(context.getString(R.string.media_no_space))
                                    }
                                    val stem = (existingFile?.nameWithoutExtension ?: item.title)
                                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                        .trim('_')
                                        .take(80)
                                        .ifBlank { "media" }
                                    val resolvedExt = existingFile?.extension
                                        ?.replace(Regex("[^A-Za-z0-9]"), "")
                                        ?.take(5)
                                        ?.ifBlank { null }
                                        ?: ext
                                    val safeBaseName = "$stem.$resolvedExt"
                                    val encryptedTarget = File(context.filesDir, "vault/${System.currentTimeMillis()}_${item.id}_$safeBaseName.rkv").also {
                                        it.parentFile?.mkdirs()
                                        File(it.parentFile, ".nomedia").createNewFile()
                                    }
                                    Triple(existingFile, sourceUri, encryptedTarget)
                                }
                                try {
                                    com.reelkit.app.vault.runWithVaultAuth(context) {
                                        withContext(Dispatchers.IO) {
                                            (existingFile?.inputStream() ?: context.contentResolver.openInputStream(sourceUri)
                                                ?: error(context.getString(R.string.read_media_failed))).use { src ->
                                                VaultCrypto.encrypt(src, output, context = context)
                                            }
                                            if (item.mediaType != MediaType.AUDIO) {
                                                if (existingFile != null) {
                                                    VaultThumbnails.generateThumbnail(context, existingFile, output, item.mediaType == MediaType.VIDEO)
                                                } else {
                                                    VaultThumbnails.generateThumbnail(context, sourceUri, output, item.mediaType == MediaType.VIDEO)
                                                }
                                            }
                                        }
                                    }
                                } catch (t: Throwable) {
                                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                                        output.delete()
                                        VaultThumbnails.thumbFileFor(context.filesDir, output).delete()
                                    }
                                    throw t
                                }
                                try {
                                    container.database.mediaDao().upsert(
                                        item.copy(filePath = output.absolutePath, uriString = Uri.fromFile(output).toString(), isInVault = true),
                                    )
                                } catch (t: Throwable) {
                                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                                        output.delete()
                                        VaultThumbnails.thumbFileFor(context.filesDir, output).delete()
                                    }
                                    throw t
                                }
                                withContext(Dispatchers.IO) { item.filePath?.let(::File)?.takeIf { it.isFile }?.delete() }
                                val origUri = item.uriString.toUri()
                                val deletableMediaUri = MediaStoreSaver.resolveMediaStoreDeleteUri(context, origUri)
                                if (deletableMediaUri != null) {
                                    deleteOriginal = deletableMediaUri
                                }
                                selectedId = null
                                com.reelkit.app.ads.AdManager.maybeShowInterstitial(context)
                                snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
                            }.onFailure {
                                sheetError = it.message
                                message = it.message
                            }
                        }
                    }) { Text(stringResource(R.string.move_to_vault)) }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    toolsForLibraryMediaType(item.mediaType).forEach { (route, label) ->
                        item {
                            AssistChip(
                                onClick = {
                                    scope.launch {
                                        val openUri = item.filePath?.let(::File)?.takeIf { it.isFile }?.let {
                                            MediaStoreSaver.prepareShareUri(context, it)
                                        } ?: item.uriString.toUri()
                                        com.reelkit.app.ads.AdManager.showInterstitialBeforeAction(context) { onOpenTool(route, openUri) }
                                        selectedId = null
                                    }
                                },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                }
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.delete)) }
            }
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text(stringResource(R.string.delete)) },
                text = { Text(stringResource(R.string.delete_media_confirm)) },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { item.filePath?.let(::File)?.delete() }
                            container.database.mediaDao().delete(item.id)
                            val mediaUri = item.uriString.toUri()
                            if (mediaUri.authority == MediaStore.AUTHORITY) {
                                runCatching { context.contentResolver.delete(mediaUri, null, null) }
                            }
                        }
                        confirmDelete = false
                        selectedId = null
                    }) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

@Composable
private fun CollectionEditorDialog(
    existing: CollectionEntity?,
    onDismiss: () -> Unit,
    onDelete: (CollectionEntity) -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    val colors = listOf("#FF6F61", "#7B61FF", "#22D3EE", "#10B981", "#F59E0B")
    val icons = listOf("folder", "favorite", "movie", "music", "star")
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var accent by remember(existing?.id) { mutableIntStateOf(colors.indexOf(existing?.colorHex).coerceAtLeast(0)) }
    var iconIndex by remember(existing?.id) { mutableIntStateOf(icons.indexOf(existing?.iconName).coerceAtLeast(0)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) stringResource(R.string.new_collection) else stringResource(R.string.edit_collection)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.collection_name)) })
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(colors.size) { index ->
                        StudioChoiceChip(
                            accent == index,
                            { accent = index },
                            stringResource(listOf(R.string.color_coral, R.string.color_violet, R.string.color_cyan, R.string.color_emerald, R.string.color_amber)[index]),
                        )
                    }
                }
                val iconVectors = listOf(
                    Icons.Rounded.Folder,
                    Icons.Rounded.Favorite,
                    Icons.Rounded.Movie,
                    Icons.Rounded.MusicNote,
                    Icons.Rounded.Star,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(iconVectors.size) { index ->
                        FilterChip(
                            selected = iconIndex == index,
                            onClick = { iconIndex = index },
                            label = { Icon(iconVectors[index], contentDescription = icons[index]) },
                        )
                    }
                }
                if (existing != null) TextButton(onClick = { onDelete(existing) }) { Text(stringResource(R.string.delete_collection)) }
            }
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim(), icons[iconIndex], colors[accent]) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FadedFilterRow(content: LazyListScope.() -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val fadeColors = if (isRtl) listOf(bg, Color.Transparent) else listOf(Color.Transparent, bg)
    Box(Modifier.fillMaxWidth()) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 28.dp),
            content = content,
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(28.dp)
                .height(48.dp)
                .background(Brush.horizontalGradient(fadeColors)),
        )
    }
}

internal fun toolsForLibraryMediaType(type: MediaType): List<Pair<String, Int>> = when (type) {
    MediaType.VIDEO -> listOf(
        "tool/status-splitter" to R.string.status_splitter,
        "tool/video-compressor" to R.string.video_compressor,
        "tool/audio-extractor" to R.string.audio_extractor,
        "tool/vertical-blur" to R.string.vertical_blur,
        "tool/quick-edit" to R.string.quick_edit,
        "tool/sticker-maker" to R.string.sticker_maker,
    )
    MediaType.AUDIO -> listOf(
        "tool/voice-tools" to R.string.voice_tools,
        "tool/audio-extractor" to R.string.audio_extractor,
    )
    MediaType.IMAGE, MediaType.STICKER -> listOf(
        "tool/sticker-maker" to R.string.sticker_maker,
    )
}
