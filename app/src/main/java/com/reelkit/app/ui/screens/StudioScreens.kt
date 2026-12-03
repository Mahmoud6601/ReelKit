package com.reelkit.app.ui.screens

import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.BuildConfig
import com.reelkit.app.R
import com.reelkit.app.data.db.CollectionEntity
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.prefs.AppLanguage
import com.reelkit.app.data.prefs.ThemeMode
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.di.AppContainer
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.SectionHeader
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.ToolHeroCard
import com.reelkit.app.ui.components.VideoThumbnailPlaceholder
import com.reelkit.app.ui.navigation.ReelKitRoute
import com.reelkit.app.ui.theme.ReelKitPalette
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(container: AppContainer, navigate: (ReelKitRoute) -> Unit) {
    val recent by container.database.mediaDao().observeRecent().collectAsStateWithLifecycle(emptyList())
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.welcome_back), style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.studio_subtitle), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(onClick = { navigate(ReelKitRoute.Settings) }) { Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings)) }
            }
        }
        item {
            ElevatedCard(onClick = { navigate(ReelKitRoute.LinkSaver) }, shape = RoundedCornerShape(24.dp), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.quick_paste), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.paste), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        item { SectionHeader(stringResource(R.string.quick_actions), trailing = { TextButtonLabel(stringResource(R.string.see_all)) { navigate(ReelKitRoute.Tools) } }) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickAction(R.string.split_status, Icons.Rounded.ContentCut, ReelKitPalette.coral, Modifier.weight(1f)) { navigate(ReelKitRoute.StatusSplitter) }
                    QuickAction(R.string.compress_video, Icons.Rounded.Compress, ReelKitPalette.violet, Modifier.weight(1f)) { navigate(ReelKitRoute.VideoCompressor) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickAction(R.string.save_link, Icons.Rounded.Link, ReelKitPalette.cyan, Modifier.weight(1f)) { navigate(ReelKitRoute.LinkSaver) }
                    QuickAction(R.string.make_sticker, Icons.Rounded.AutoAwesome, ReelKitPalette.coral, Modifier.weight(1f)) { navigate(ReelKitRoute.StickerMaker) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickAction(R.string.status_saver, Icons.Rounded.SaveAlt, ReelKitPalette.success, Modifier.weight(1f)) { navigate(ReelKitRoute.StatusSaver) }
                    QuickAction(R.string.vault, Icons.Rounded.Shield, ReelKitPalette.violet, Modifier.weight(1f)) { navigate(ReelKitRoute.Vault) }
                }
            }
        }
        item { SectionHeader(stringResource(R.string.recent_outputs), trailing = { TextButtonLabel(stringResource(R.string.open_library)) { navigate(ReelKitRoute.Library) } }) }
        if (recent.isEmpty()) item { EmptyStateCard(stringResource(R.string.empty_outputs)) }
        else items(recent.take(4), key = { it.id }) { MediaRow(it) }
        item {
            StudioCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(stringResource(R.string.storage_cache), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.storage_available), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButtonLabel(stringResource(R.string.open_library)) { navigate(ReelKitRoute.Library) }
                }
            }
        }
        item { Spacer(Modifier.height(4.dp)) }
    }
}

@Composable
private fun QuickAction(label: Int, icon: ImageVector, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(20.dp), colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().height(96.dp).padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Icon(icon, contentDescription = null, tint = accent)
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ToolsScreen(onTool: (ReelKitRoute) -> Unit) {
    val categories = listOf(
        R.string.video_reels to listOf(ToolSpec(R.string.video_compressor, R.string.compressor_sub, Icons.Rounded.Compress, ReelKitRoute.VideoCompressor), ToolSpec(R.string.audio_extractor, R.string.audio_extractor_sub, Icons.Rounded.MusicNote, ReelKitRoute.AudioExtractor), ToolSpec(R.string.vertical_blur, R.string.vertical_blur_sub, Icons.Rounded.BlurOn, ReelKitRoute.VerticalBlur), ToolSpec(R.string.quick_edit, R.string.quick_edit_sub, Icons.Rounded.Edit, ReelKitRoute.QuickEdit), ToolSpec(R.string.frame_grabber, R.string.frame_grabber_sub, Icons.Rounded.PhotoCamera, ReelKitRoute.FrameGrabber)),
        R.string.whatsapp_tools to listOf(ToolSpec(R.string.status_splitter, R.string.status_splitter_sub, Icons.Rounded.ContentCut, ReelKitRoute.StatusSplitter), ToolSpec(R.string.status_saver, R.string.status_saver_sub, Icons.Rounded.SaveAlt, ReelKitRoute.StatusSaver), ToolSpec(R.string.sticker_maker, R.string.sticker_maker_sub, Icons.Rounded.AutoAwesome, ReelKitRoute.StickerMaker)),
        R.string.link_audio to listOf(ToolSpec(R.string.link_saver, R.string.link_saver_sub, Icons.Rounded.Link, ReelKitRoute.LinkSaver), ToolSpec(R.string.voice_tools, R.string.voice_tools_sub, Icons.Rounded.GraphicEq, ReelKitRoute.VoiceTools)),
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Text(stringResource(R.string.tools), style = MaterialTheme.typography.headlineMedium) }
        categories.forEach { (heading, tools) ->
            item { Text(stringResource(heading), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
            items(tools) { tool ->
                ToolHeroCard(stringResource(tool.title), stringResource(tool.subtitle), tool.accent, { Icon(tool.icon, contentDescription = null, tint = tool.accent) }, Modifier.clickable { onTool(tool.route) })
            }
        }
    }
}

private data class ToolSpec(val title: Int, val subtitle: Int, val icon: ImageVector, val route: ReelKitRoute, val accent: Color = ReelKitPalette.coral)

@Composable
fun LibraryScreen(container: AppContainer) {
    var query by remember { mutableStateOf("") }
    var selectedCollectionId by remember { mutableStateOf<Long?>(null) }
    val mediaItems by remember(query, selectedCollectionId) {
        when {
            query.isNotBlank() -> container.database.mediaDao().search(query)
            selectedCollectionId != null -> container.database.mediaDao().byCollection(selectedCollectionId!!)
            else -> container.database.mediaDao().observeRecent()
        }
    }.collectAsStateWithLifecycle(emptyList())
    val collections by container.database.collectionDao().observeAll().collectAsStateWithLifecycle(emptyList())
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ReelKitTopBar(stringResource(R.string.library))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.search_library)) }, leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.search)) }, singleLine = true, shape = RoundedCornerShape(18.dp))
        Text(stringResource(R.string.collections), style = MaterialTheme.typography.titleLarge)
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            item { CollectionChip(stringResource(R.string.all_media), selectedCollectionId == null) { selectedCollectionId = null } }
            items(collections, key = { it.id }) { collection -> CollectionChip(collection, selectedCollectionId == collection.id) { selectedCollectionId = collection.id } }
        }
        SectionHeader(stringResource(R.string.all_media))
        if (mediaItems.isEmpty()) EmptyStateCard(if (query.isBlank()) stringResource(R.string.empty_library) else stringResource(R.string.empty_collection), Modifier.weight(1f))
        else LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) { items(mediaItems, key = { it.id }) { MediaRow(it) } }
    }
}

@Composable
private fun CollectionChip(collection: CollectionEntity, selected: Boolean, onClick: () -> Unit) {
    val localized = when (collection.name) {
        "Favorites" -> R.string.favorites
        "Recipes" -> R.string.recipes
        "Workouts" -> R.string.workouts
        "Work" -> R.string.work
        "Memes" -> R.string.memes
        else -> null
    }
    CollectionChip(localized?.let { stringResource(it) } ?: collection.name, selected, onClick)
}

@Composable
private fun CollectionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(50), color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .16f) else MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(17.dp), tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary)
            Text(label, style = MaterialTheme.typography.labelLarge, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun MediaRow(item: MediaItemEntity) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            VideoThumbnailPlaceholder()
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.sourceTool, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun VaultScreen(container: AppContainer) {
    val media by container.database.mediaDao().observeVault().collectAsStateWithLifecycle(emptyList())
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        ReelKitTopBar(stringResource(R.string.vault))
        ToolHeroCard(stringResource(R.string.empty_vault), stringResource(R.string.vault_desc), ReelKitPalette.violet, { Icon(Icons.Rounded.Shield, contentDescription = null, tint = ReelKitPalette.violet) })
        if (media.isEmpty()) EmptyStateCard(stringResource(R.string.empty_vault), Modifier.fillMaxWidth())
        else media.forEach { MediaRow(it) }
    }
}

@Composable
fun ToolScreen(route: ReelKitRoute, sharedIntent: Intent?, onBack: () -> Unit) {
    val spec = when (route) {
        ReelKitRoute.LinkSaver -> ToolSpec(R.string.link_saver, R.string.link_saver_sub, Icons.Rounded.Link, route, ReelKitPalette.cyan)
        ReelKitRoute.StatusSplitter -> ToolSpec(R.string.status_splitter, R.string.status_splitter_sub, Icons.Rounded.ContentCut, route)
        ReelKitRoute.VideoCompressor -> ToolSpec(R.string.video_compressor, R.string.compressor_sub, Icons.Rounded.Compress, route, ReelKitPalette.violet)
        ReelKitRoute.AudioExtractor -> ToolSpec(R.string.audio_extractor, R.string.audio_extractor_sub, Icons.Rounded.MusicNote, route, ReelKitPalette.cyan)
        ReelKitRoute.VerticalBlur -> ToolSpec(R.string.vertical_blur, R.string.vertical_blur_sub, Icons.Rounded.BlurOn, route, ReelKitPalette.violet)
        ReelKitRoute.QuickEdit -> ToolSpec(R.string.quick_edit, R.string.quick_edit_sub, Icons.Rounded.Edit, route)
        ReelKitRoute.FrameGrabber -> ToolSpec(R.string.frame_grabber, R.string.frame_grabber_sub, Icons.Rounded.PhotoCamera, route, ReelKitPalette.cyan)
        ReelKitRoute.StatusSaver -> ToolSpec(R.string.status_saver, R.string.status_saver_sub, Icons.Rounded.SaveAlt, route, ReelKitPalette.success)
        ReelKitRoute.StickerMaker -> ToolSpec(R.string.sticker_maker, R.string.sticker_maker_sub, Icons.Rounded.AutoAwesome, route, ReelKitPalette.violet)
        else -> ToolSpec(R.string.voice_tools, R.string.voice_tools_sub, Icons.Rounded.GraphicEq, route, ReelKitPalette.cyan)
    }
    var link by remember { mutableStateOf(sharedIntent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()) }
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        ReelKitTopBar(stringResource(spec.title), onBack)
        ToolHeroCard(stringResource(spec.title), stringResource(spec.subtitle), spec.accent, { Icon(spec.icon, contentDescription = null, tint = spec.accent) })
        if (route == ReelKitRoute.LinkSaver) {
            OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.quick_paste)) }, placeholder = { Text(stringResource(R.string.paste_link_hint)) }, minLines = 2)
            Button(onClick = {}, modifier = Modifier.fillMaxWidth(), enabled = link.isNotBlank()) { Icon(Icons.Rounded.PlayArrow, contentDescription = null); Text(stringResource(R.string.coming_soon), Modifier.padding(start = 8.dp)) }
        } else {
            EmptyStateCard(stringResource(R.string.tool_placeholder_title), detail = stringResource(R.string.tool_placeholder_body))
            OutlinedButton(onClick = {}, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Rounded.VideoLibrary, contentDescription = null); Text(stringResource(R.string.browse), Modifier.padding(start = 8.dp)) }
            Text(stringResource(R.string.disclaimer_title), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val preferences by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showPrivacy by remember { mutableStateOf(false) }
    var showOwnership by remember { mutableStateOf(false) }
    var cacheCleared by remember { mutableStateOf(false) }
    val cacheBytes = remember(cacheCleared, context) { context.cacheDir.walkTopDown().sumOf { it.length() } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { ReelKitTopBar(stringResource(R.string.settings), onBack) }
        item {
            StudioCard {
                Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary); Text(stringResource(R.string.language), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleLarge) }
                SettingChoice(stringResource(R.string.system), preferences.appLanguage == AppLanguage.SYSTEM) { scope.launch { container.preferences.setLanguage(AppLanguage.SYSTEM); AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) } }
                SettingChoice(stringResource(R.string.arabic), preferences.appLanguage == AppLanguage.AR) { scope.launch { container.preferences.setLanguage(AppLanguage.AR); AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar")) } }
                SettingChoice(stringResource(R.string.english), preferences.appLanguage == AppLanguage.EN) { scope.launch { container.preferences.setLanguage(AppLanguage.EN); AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en")) } }
            }
        }
        item {
            StudioCard {
                Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.secondary); Text(stringResource(R.string.appearance), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleLarge) }
                SettingChoice(stringResource(R.string.dark), preferences.themeMode == ThemeMode.DARK) { scope.launch { container.preferences.setTheme(ThemeMode.DARK) } }
                SettingChoice(stringResource(R.string.light), preferences.themeMode == ThemeMode.LIGHT) { scope.launch { container.preferences.setTheme(ThemeMode.LIGHT) } }
                SettingChoice(stringResource(R.string.system), preferences.themeMode == ThemeMode.SYSTEM) { scope.launch { container.preferences.setTheme(ThemeMode.SYSTEM) } }
            }
        }
        item {
            StudioCard {
                Text(stringResource(R.string.storage_cache), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.cache_size_display, formatBytes(cacheBytes)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }; cacheCleared = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(if (cacheCleared) R.string.cache_cleared else R.string.clear_cache)) }
            }
        }
        item {
            StudioCard {
                Text(stringResource(R.string.about), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { showOwnership = true }) { Icon(Icons.Rounded.Info, contentDescription = null); Text(stringResource(R.string.ownership), Modifier.padding(start = 8.dp)) }
                TextButton(onClick = { showPrivacy = true }) { Icon(Icons.Rounded.Shield, contentDescription = null); Text(stringResource(R.string.privacy), Modifier.padding(start = 8.dp)) }
            }
        }
    }
    if (showOwnership) InformationDialog(stringResource(R.string.ownership), stringResource(R.string.ownership_detail), stringResource(R.string.disclaimer_accept)) {
        showOwnership = false
        scope.launch { container.preferences.setDisclaimerAccepted(true) }
    }
    if (showPrivacy) InformationDialog(stringResource(R.string.privacy), stringResource(R.string.privacy_detail), stringResource(R.string.close)) { showPrivacy = false }
}

@Composable
private fun SettingChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = onClick)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun InformationDialog(title: String, detail: String, confirmLabel: String, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(detail) }, confirmButton = { TextButton(onClick = onDismiss) { Text(confirmLabel) } })
}

@Composable
private fun TextButtonLabel(label: String, onClick: () -> Unit) { Text(label, Modifier.clickable(onClick = onClick).padding(8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge) }

@Composable
private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> stringResource(R.string.bytes_count, bytes)
    bytes < 1024 * 1024 -> stringResource(R.string.kilobytes_count, bytes / 1024f)
    else -> stringResource(R.string.megabytes_count, bytes / (1024f * 1024f))
}
