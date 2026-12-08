package com.reelkit.app.ui.screens

import com.reelkit.app.ads.findActivity
import android.app.Activity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import com.reelkit.app.BuildConfig
import com.reelkit.app.R
import com.reelkit.app.ads.ConsentManager
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.prefs.AppLanguage
import com.reelkit.app.data.prefs.ThemeMode
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.di.AppContainer
import com.reelkit.app.links.PlatformPolicyGuard
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.MediaThumbnail
import com.reelkit.app.ui.components.ReelKitBrandTile
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.SectionHeader
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.ToolHeroCard
import com.reelkit.app.ui.components.localizedMediaType
import com.reelkit.app.ui.components.localizedSourceTool
import com.reelkit.app.ui.components.rememberVideoImageLoader
import com.reelkit.app.ui.navigation.ReelKitRoute
import com.reelkit.app.ui.theme.ReelKitPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    container: AppContainer,
    navigate: (ReelKitRoute) -> Unit,
    onOpenLink: (String?) -> Unit = { navigate(ReelKitRoute.LinkSaver) },
) {
    val recent by container.database.mediaDao().observeRecent().collectAsStateWithLifecycle(emptyList())
    val context = LocalContext.current
    val imageLoader = rememberVideoImageLoader()
    val cacheBytes by produceState(initialValue = 0L, context) {
        value = withContext(Dispatchers.IO) { context.cacheDir.walkTopDown().sumOf { it.length() } }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ReelKitBrandTile()
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.welcome_back), style = MaterialTheme.typography.headlineMedium)
                        Text(
                            stringResource(R.string.studio_subtitle),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { navigate(ReelKitRoute.Settings) },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface)
                            .border(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings))
                    }
                }
            }
            item {
                Card(
                    onClick = {
                        val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                            ?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        val url = clip?.let { PlatformPolicyGuard.extractFirstUrl(it) }
                        onOpenLink(url)
                    },
                    modifier = Modifier.heightIn(min = 68.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.5.dp, ReelKitPalette.brandGradient),
                    elevation = CardDefaults.cardElevation(defaultElevation = ReelKitPalette.cardElevation),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 68.dp)
                            .background(ReelKitPalette.subtleGradient)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            stringResource(R.string.quick_paste),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                stringResource(R.string.paste),
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
            item {
                SectionHeader(
                    title = stringResource(R.string.quick_actions),
                    accent = ReelKitPalette.coral,
                    trailing = { TextButtonLabel(stringResource(R.string.see_all)) { navigate(ReelKitRoute.Tools) } },
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        QuickAction(R.string.split_status, R.string.qa_split_sub, Icons.Rounded.ContentCut, ReelKitPalette.coral, Modifier.weight(1f)) { navigate(ReelKitRoute.StatusSplitter) }
                        QuickAction(R.string.compress_video, R.string.qa_compress_sub, Icons.Rounded.Compress, ReelKitPalette.violet, Modifier.weight(1f)) { navigate(ReelKitRoute.VideoCompressor) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        QuickAction(R.string.audio_extractor, R.string.qa_audio_sub, Icons.Rounded.MusicNote, ReelKitPalette.cyan, Modifier.weight(1f)) { navigate(ReelKitRoute.AudioExtractor) }
                        QuickAction(R.string.make_sticker, R.string.qa_sticker_sub, Icons.Rounded.AutoAwesome, ReelKitPalette.coral, Modifier.weight(1f)) { navigate(ReelKitRoute.StickerMaker) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        QuickAction(R.string.status_saver, R.string.qa_status_sub, Icons.Rounded.SaveAlt, ReelKitPalette.success, Modifier.weight(1f)) { navigate(ReelKitRoute.StatusSaver) }
                        QuickAction(R.string.vault, R.string.qa_vault_sub, Icons.Rounded.Shield, ReelKitPalette.violet, Modifier.weight(1f)) { navigate(ReelKitRoute.Vault) }
                    }
                }
            }
            item {
                SectionHeader(
                    title = stringResource(R.string.recent_outputs),
                    accent = ReelKitPalette.violet,
                    trailing = { TextButtonLabel(stringResource(R.string.open_library)) { navigate(ReelKitRoute.Library) } },
                )
            }
            if (recent.isEmpty()) {
                item {
                    EmptyStateCard(
                        title = stringResource(R.string.empty_outputs),
                        detail = stringResource(R.string.empty_outputs_hint),
                        icon = Icons.Rounded.VideoLibrary,
                    )
                }
            } else {
                items(recent.take(4), key = { it.id }) { MediaRow(it, imageLoader) { navigate(ReelKitRoute.Library) } }
            }
            item {
                StudioCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(stringResource(R.string.storage_cache), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.cache_size_display, formatBytes(cacheBytes)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButtonLabel(stringResource(R.string.settings)) { navigate(ReelKitRoute.Settings) }
                    }
                }
            }
            item { Spacer(Modifier.height(4.dp)) }
        }
        com.reelkit.app.ui.components.FixedHeightAdBannerSlot()
    }
}

@Composable
private fun MediaRow(item: MediaItemEntity, imageLoader: ImageLoader, onClick: () -> Unit) {
    StudioCard(onClick = onClick) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MediaThumbnail(item, imageLoader)
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${localizedMediaType(item.mediaType)} · ${localizedSourceTool(item.sourceTool)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QuickAction(
    label: Int,
    subtitle: Int,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = ReelKitPalette.cardElevation),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 112.dp)
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
            }
            Column {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun ToolsScreen(onTool: (ReelKitRoute) -> Unit) {
    val categories = listOf(
        Triple(
            R.string.video_reels,
            ReelKitPalette.coral,
            listOf(
                ToolSpec(R.string.video_compressor, R.string.compressor_sub, Icons.Rounded.Compress, ReelKitRoute.VideoCompressor, ReelKitPalette.violet),
                ToolSpec(R.string.audio_extractor, R.string.audio_extractor_sub, Icons.Rounded.MusicNote, ReelKitRoute.AudioExtractor, ReelKitPalette.cyan),
                ToolSpec(R.string.vertical_blur, R.string.vertical_blur_sub, Icons.Rounded.BlurOn, ReelKitRoute.VerticalBlur, ReelKitPalette.coral),
                ToolSpec(R.string.quick_edit, R.string.quick_edit_sub, Icons.Rounded.Edit, ReelKitRoute.QuickEdit, ReelKitPalette.coral),
            ),
        ),
        Triple(
            R.string.whatsapp_tools,
            ReelKitPalette.success,
            listOf(
                ToolSpec(R.string.status_splitter, R.string.status_splitter_sub, Icons.Rounded.ContentCut, ReelKitRoute.StatusSplitter, ReelKitPalette.success),
                ToolSpec(R.string.status_saver, R.string.status_saver_sub, Icons.Rounded.SaveAlt, ReelKitRoute.StatusSaver, ReelKitPalette.success),
                ToolSpec(R.string.sticker_maker, R.string.sticker_maker_sub, Icons.Rounded.AutoAwesome, ReelKitRoute.StickerMaker, ReelKitPalette.violet),
            ),
        ),
        Triple(
            R.string.link_audio,
            ReelKitPalette.cyan,
            listOf(
                ToolSpec(R.string.link_saver, R.string.link_saver_sub, Icons.Rounded.Link, ReelKitRoute.LinkSaver, ReelKitPalette.cyan),
                ToolSpec(R.string.voice_tools, R.string.voice_tools_sub, Icons.Rounded.GraphicEq, ReelKitRoute.VoiceTools, ReelKitPalette.cyan),
            ),
        ),
    )
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).testTag("tools_list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { Text(stringResource(R.string.tools), style = MaterialTheme.typography.headlineSmall) }
            categories.forEach { (heading, accent, tools) ->
                item { SectionHeader(title = stringResource(heading), accent = accent) }
                items(tools) { tool ->
                    ToolHeroCard(
                        title = stringResource(tool.title),
                        subtitle = stringResource(tool.subtitle),
                        icon = tool.icon,
                        accent = tool.accent,
                        modifier = Modifier.testTag("tool_card_${tool.route.path}"),
                        onClick = { onTool(tool.route) },
                    )
                }
            }
        }
        com.reelkit.app.ui.components.FixedHeightAdBannerSlot()
    }
}

private data class ToolSpec(val title: Int, val subtitle: Int, val icon: ImageVector, val route: ReelKitRoute, val accent: Color)

@Composable
fun SettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val preferences by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showPrivacy by remember { mutableStateOf(false) }
    var showOwnership by remember { mutableStateOf(false) }
    val showPrivacyOptions by ConsentManager.privacyOptionsRequired.collectAsStateWithLifecycle()
    var cacheRevision by remember { mutableIntStateOf(0) }
    val cacheBytes by produceState(initialValue = 0L, cacheRevision, context) {
        value = withContext(Dispatchers.IO) { context.cacheDir.walkTopDown().sumOf { it.length() } }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item { ReelKitTopBar(stringResource(R.string.settings), onBack) }
            item {
                StudioCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.language), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleLarge)
                    }
                    SettingChoice(stringResource(R.string.system), preferences.appLanguage == AppLanguage.SYSTEM) {
                        scope.launch { container.preferences.setLanguage(AppLanguage.SYSTEM); AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList()) }
                    }
                    SettingChoice(stringResource(R.string.arabic), preferences.appLanguage == AppLanguage.AR) {
                        scope.launch { container.preferences.setLanguage(AppLanguage.AR); AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar")) }
                    }
                    SettingChoice(stringResource(R.string.english), preferences.appLanguage == AppLanguage.EN) {
                        scope.launch { container.preferences.setLanguage(AppLanguage.EN); AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en")) }
                    }
                }
            }
            item {
                StudioCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Text(stringResource(R.string.appearance), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleLarge)
                    }
                    SettingChoice(stringResource(R.string.dark), preferences.themeMode == ThemeMode.DARK) {
                        scope.launch { container.preferences.setTheme(ThemeMode.DARK) }
                    }
                    SettingChoice(stringResource(R.string.light), preferences.themeMode == ThemeMode.LIGHT) {
                        scope.launch { container.preferences.setTheme(ThemeMode.LIGHT) }
                    }
                    SettingChoice(stringResource(R.string.system), preferences.themeMode == ThemeMode.SYSTEM) {
                        scope.launch { container.preferences.setTheme(ThemeMode.SYSTEM) }
                    }
                }
            }
            item {
                StudioCard {
                    Text(stringResource(R.string.storage_cache), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.cache_size_display, formatBytes(cacheBytes)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                                }
                                cacheRevision++
                                snackbarHostState.showSnackbar(context.getString(R.string.cache_cleared))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.clear_cache)) }
                }
            }
            if (showPrivacyOptions) {
                item {
                    StudioCard {
                        Text(stringResource(R.string.ad_privacy_title), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.ad_privacy_subtitle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            onClick = {
                                (context.findActivity())?.let { activity ->
                                    ConsentManager.showPrivacyOptionsForm(activity) { err ->
                                        if (err != null) scope.launch { snackbarHostState.showSnackbar(err) }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.ad_privacy_manage)) }
                    }
                }
            }
            item {
                StudioCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ReelKitBrandTile()
                        Column {
                            Text(stringResource(R.string.about), style = MaterialTheme.typography.titleLarge)
                            Text(
                                stringResource(R.string.version, BuildConfig.VERSION_NAME),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsActionRow(Icons.Rounded.Shield, stringResource(R.string.privacy)) { showPrivacy = true }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SettingsActionRow(Icons.Rounded.Info, stringResource(R.string.ownership)) { showOwnership = true }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    SettingsActionRow(
                        Icons.AutoMirrored.Rounded.OpenInNew,
                        stringResource(R.string.open_privacy_policy),
                        trailingIcon = Icons.AutoMirrored.Rounded.OpenInNew,
                    ) {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://mahmoud6601.github.io/reelkit-privacy/"))) }
                    }
                }
            }
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp))
    }

    if (showOwnership) {
        InformationDialog(
            title = stringResource(R.string.ownership),
            detail = stringResource(R.string.ownership_detail),
            confirmLabel = stringResource(R.string.disclaimer_accept),
            onDismiss = { showOwnership = false },
            onConfirm = {
                showOwnership = false
                scope.launch { container.preferences.setDisclaimerAccepted(true) }
            },
        )
    }
    if (showPrivacy) {
        InformationDialog(
            title = stringResource(R.string.privacy),
            detail = stringResource(R.string.privacy_detail),
            confirmLabel = stringResource(R.string.close),
            onDismiss = { showPrivacy = false },
        )
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    label: String,
    trailingIcon: ImageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Icon(trailingIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SettingChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = onClick)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun InformationDialog(
    title: String,
    detail: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit = onDismiss,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
    )
}

@Composable
private fun TextButtonLabel(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> stringResource(R.string.bytes_count, bytes)
    bytes < 1024 * 1024 -> stringResource(R.string.kilobytes_count, bytes / 1024f)
    else -> stringResource(R.string.megabytes_count, bytes / (1024f * 1024f))
}
