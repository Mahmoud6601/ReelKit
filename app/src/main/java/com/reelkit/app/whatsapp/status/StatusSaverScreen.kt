package com.reelkit.app.whatsapp.status

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import com.reelkit.app.R
import com.reelkit.app.ads.AdBannerSlot
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.components.ReelKitTopBar
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun StatusSaverScreen(prefs: UserPreferencesRepository, onOpenTool:(String,Uri)->Unit, onBack: () -> Unit = {}) {
    val context= LocalContext.current; val scope= rememberCoroutineScope(); var source by remember { mutableStateOf(StatusSource.WHATSAPP) }; var videoTab by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf<StatusListing>(StatusListing.PermissionRequired) }; var selected by remember { mutableStateOf<Uri?>(null) }; var error by remember { mutableStateOf<String?>(null) }
    val repository= remember(context,prefs) { WhatsAppStatusRepository(context,prefs) }
    val videoImageLoader = remember(context) { ImageLoader.Builder(context).components { add(VideoFrameDecoder.Factory()) }.build() }
    val picker= rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result -> result.data?.data?.let { uri -> scope.launch { runCatching { repository.acceptTree(source,uri) }.onFailure { error=it.message }; listing=repository.list(source) } } }
    LaunchedEffect(source) { listing=repository.list(source) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
        ReelKitTopBar(stringResource(R.string.status_saver), onBack)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { StatusSource.entries.forEachIndexed { i,s -> SegmentedButton(selected=s==source,onClick={source=s},shape=SegmentedButtonDefaults.itemShape(i,StatusSource.entries.size)) { Text(stringResource(when(s){StatusSource.WHATSAPP->R.string.whatsapp;StatusSource.BUSINESS->R.string.whatsapp_business;StatusSource.CUSTOM->R.string.custom_folder})) } } }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick={ videoTab=false },modifier=Modifier.weight(1f)) { Text(stringResource(R.string.images)) }
            Button(onClick={ videoTab=true },modifier=Modifier.weight(1f)) { Text(stringResource(R.string.videos)) }
            TextButton(onClick={scope.launch { listing=repository.list(source) }}) { Text(stringResource(R.string.refresh)) }
        }
        when(val data=listing) {
            StatusListing.PermissionRequired -> Card { Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) { Text(stringResource(R.string.status_permission_title),style=MaterialTheme.typography.titleMedium); Text(stringResource(R.string.status_permission_detail)); Button(onClick={picker.launch(repository.pickerIntent(source))}) { Text(stringResource(R.string.grant_folder_access)) } } }
            StatusListing.Empty -> Text(stringResource(R.string.status_empty))
            is StatusListing.Ready -> {
                val items=if(videoTab)data.videos else data.images
                LazyVerticalGrid(columns=GridCells.Fixed(3),modifier=Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    items(items) { uri -> Card(Modifier.aspectRatio(1f).clickable { selected=uri }) { AsyncImage(model=ImageRequest.Builder(context).data(uri).videoFrameMillis(1000).crossfade(true).build(),imageLoader=videoImageLoader,contentDescription=null,modifier=Modifier.fillMaxSize()) } }
                }
            }
        }
        error?.let { Text(it,color=MaterialTheme.colorScheme.error) }; Spacer(Modifier.height(24.dp)); AdBannerSlot()
    }
    selected?.let { uri -> Dialog(onDismissRequest={selected=null},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(videoTab) VideoPlayerCard(uri,Modifier.weight(1f)) else AsyncImage(model=uri,contentDescription=null,modifier=Modifier.weight(1f).fillMaxWidth())
            Button(onClick={scope.launch { runCatching { val f=copyUri(context,uri); MediaStoreSaver.save(context,f,if(videoTab)SavedMediaKind.VIDEO else SavedMediaKind.IMAGE,"status_saver") }.onFailure { error=it.message } }},Modifier.fillMaxWidth()) { Text(stringResource(R.string.save_to_gallery)) }
            OutlinedButton(onClick={ runCatching { val file=copyUri(context,uri); MediaStoreSaver.shareFile(context,MediaStoreSaver.shareUriForFile(context,file),if(videoTab)"video/*" else "image/*") }.onFailure { error=it.message } },Modifier.fillMaxWidth()) { Text(stringResource(R.string.share)) }
            Text(stringResource(R.string.open_in_tool),style=MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) { listOf(R.string.split_status,R.string.compress_video,R.string.audio_extractor,R.string.vertical_blur,R.string.quick_edit,R.string.frame_grabber,R.string.make_sticker,R.string.voice_tools,R.string.vault).forEachIndexed { index,label -> TextButton(onClick={selected=null;onOpenTool(listOf("tool/status-splitter","tool/video-compressor","tool/audio-extractor","tool/vertical-blur","tool/quick-edit","tool/frame-grabber","tool/sticker-maker","tool/voice-tools","vault")[index],uri)}) { Text(stringResource(label)) } } }
        }
    } }
}

private fun copyUri(context:Context,uri:Uri):File {
    val name=context.contentResolver.query(uri,null,null,null,null)?.use { c -> val ix=c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if(c.moveToFirst() && ix>=0)c.getString(ix) else null } ?: "status_${System.currentTimeMillis()}"
    val safe=name.replace(Regex("[^A-Za-z0-9._-]"),"_"); val file=File(context.cacheDir,safe)
    context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use(input::copyTo) } ?: error("Unable to open status")
    return file
}
