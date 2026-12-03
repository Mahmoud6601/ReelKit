package com.reelkit.app.ui.screens

import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reelkit.app.R
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.vault.PinSecurity
import com.reelkit.app.vault.VaultCrypto
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64

@Composable
fun VaultScreen(container: AppContainer, initialUri: Uri? = null) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val activity = context as? FragmentActivity
    val owner = LocalLifecycleOwner.current; val window = (activity as? android.app.Activity)?.window
    var unlocked by remember { mutableStateOf(false) }; var pin by remember { mutableStateOf("") }; var setupPin by remember { mutableStateOf<String?>(null) }; var error by remember { mutableStateOf<String?>(null) }; var opened by remember { mutableStateOf<File?>(null) }; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val prefs by container.preferences.preferences.collectAsStateWithLifecycle(UserPreferences())
    val media by container.database.mediaDao().observeVault().collectAsStateWithLifecycle(emptyList())
    var queuedImport by remember(initialUri) { mutableStateOf(initialUri) }; var deleteOriginal by remember { mutableStateOf<Uri?>(null) }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { deleteOriginal = null }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let { picked -> scope.launch { runCatching { importEncrypted(context, container, picked); if (Build.VERSION.SDK_INT >= 30 && picked.authority == MediaStore.AUTHORITY) deleteOriginal = picked }.onFailure { error = it.message } } } }
    DisposableEffect(window) { window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) } }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); if (event == Lifecycle.Event.ON_STOP) { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); unlocked = false; opened = null; scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() } } }
        owner.lifecycle.addObserver(observer); onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(prefs.vaultLockoutUntilMs) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    LaunchedEffect(unlocked, queuedImport) { if (unlocked && queuedImport != null) { val incoming = queuedImport!!; queuedImport = null; runCatching { importEncrypted(context, container, incoming) }.onFailure { error = it.message } } }
    deleteOriginal?.let { uri -> AlertDialog(onDismissRequest = { deleteOriginal = null }, title = { Text(stringResource(R.string.vault)) }, text = { Text(stringResource(R.string.remove_original_confirm)) }, confirmButton = { TextButton(onClick = { if (Build.VERSION.SDK_INT >= 30) { val request = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)); deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build()) } else deleteOriginal = null }) { Text(stringResource(R.string.remove_original)) } }, dismissButton = { TextButton(onClick = { deleteOriginal = null }) { Text(stringResource(R.string.keep_original)) } }) }
    if (opened != null) Dialog(onDismissRequest = { opened = null; File(context.cacheDir, "vault_play").deleteRecursively() }, properties = DialogProperties(usePlatformDefaultWidth = false)) { Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { if (opened?.extension?.lowercase() in setOf("jpg", "jpeg", "png", "webp")) coil.compose.AsyncImage(model = Uri.fromFile(opened), contentDescription = null, modifier = Modifier.weight(1f).fillMaxWidth()) else VideoPlayerCard(Uri.fromFile(opened), Modifier.weight(1f)); Button(onClick = { opened = null; File(context.cacheDir, "vault_play").deleteRecursively() }) { Text(stringResource(R.string.close)) } } }
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ReelKitTopBar(stringResource(R.string.vault))
        if (!unlocked) {
            val firstSetup = prefs.vaultPinHash == null
            Text(stringResource(if (firstSetup) R.string.vault_pin_setup else R.string.vault_pin_enter), style = MaterialTheme.typography.titleLarge)
            Text("● ".repeat(pin.length) + "○ ".repeat((6 - pin.length).coerceAtLeast(0)), style = MaterialTheme.typography.headlineMedium)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val wait = (prefs.vaultLockoutUntilMs - now).coerceAtLeast(0)
            if (wait > 0) Text(stringResource(R.string.vault_cooldown, (wait + 999) / 1000))
            else {
                (1..3).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { ((row - 1) * 3 + 1..row * 3).forEach { digit -> OutlinedButton(onClick = { if (pin.length < 6) pin += digit.toString() }, modifier = Modifier.size(72.dp).padding(4.dp)) { Text(digit.toString()) } } } }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { TextButton(onClick = { pin = pin.dropLast(1) }) { Text("⌫") }; OutlinedButton(onClick = { if (pin.length < 6) pin += "0" }, modifier = Modifier.size(72.dp)) { Text("0") }; TextButton(onClick = {
                    scope.launch {
                        if (pin.length != 6) { error = context.getString(R.string.vault_pin_six) }
                        else if (firstSetup) { if (setupPin == null) { setupPin = pin; pin = ""; error = context.getString(R.string.vault_pin_confirm) } else if (setupPin == pin) { val salt = PinSecurity.generateSalt(); container.preferences.setVaultPin(Base64.getEncoder().encodeToString(PinSecurity.hashPin(pin, salt)), Base64.getEncoder().encodeToString(salt)); container.preferences.setVaultAttempts(0, 0); unlocked = true; pin = ""; setupPin = null; error = null } else { setupPin = null; pin = ""; error = context.getString(R.string.vault_pin_mismatch) } }
                        else { val salt = Base64.getDecoder().decode(prefs.vaultPinSalt); val hash = Base64.getDecoder().decode(prefs.vaultPinHash); if (PinSecurity.verifyPin(pin, salt, hash)) { container.preferences.setVaultAttempts(0, 0); unlocked = true; error = null } else { val attempts = prefs.vaultFailedAttempts + 1; container.preferences.setVaultAttempts(if (attempts >= PinSecurity.MAX_ATTEMPTS) 0 else attempts, if (attempts >= PinSecurity.MAX_ATTEMPTS) System.currentTimeMillis() + PinSecurity.LOCKOUT_MS else 0); error = context.getString(R.string.vault_pin_wrong) }; pin = "" }
                    }
                }) { Text(stringResource(R.string.unlock)) } }
                if (!firstSetup && activity != null && BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS) TextButton(onClick = { val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(context), object : BiometricPrompt.AuthenticationCallback() { override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { unlocked = true; scope.launch { container.preferences.setVaultAttempts(0, 0) } } }); prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(context.getString(R.string.vault)).setSubtitle(context.getString(R.string.vault_biometric)).setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK).build()) }) { Text(stringResource(R.string.vault_biometric)) }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onClick = { gallery.launch("video/*") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.vault_import_video)) }; OutlinedButton(onClick = { gallery.launch("image/*") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.vault_import_image)) } }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) { items(media, key = { it.id }) { item -> VaultItem(item, onPreview = { scope.launch { runCatching { val encrypted = File(item.filePath!!); val temp = withContext(Dispatchers.IO) { File(context.cacheDir, "vault_play/${encrypted.nameWithoutExtension}").also { it.parentFile?.mkdirs(); VaultCrypto.decrypt(encrypted, it) } }; opened = temp }.onFailure { error = it.message } } }, onRestore = { scope.launch { runCatching { val encrypted = File(item.filePath!!); withContext(Dispatchers.IO) { val temp = File(context.cacheDir, "restore_${item.id}_${encrypted.nameWithoutExtension}"); VaultCrypto.decrypt(encrypted, temp); MediaStoreSaver.save(context, temp, if(item.mediaType == MediaType.AUDIO) SavedMediaKind.AUDIO else if(item.mediaType == MediaType.IMAGE) SavedMediaKind.IMAGE else SavedMediaKind.VIDEO, "vault_restore"); temp.delete() } }.onFailure { error = it.message } } }, onDelete = { scope.launch { item.filePath?.let(::File)?.delete(); container.database.mediaDao().delete(item.id) } }) } }
            TextButton(onClick = { unlocked = false }) { Text(stringResource(R.string.lock_vault)) }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun VaultItem(item: MediaItemEntity, onPreview: () -> Unit, onRestore: () -> Unit, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Card { Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(item.title, style = MaterialTheme.typography.titleMedium); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TextButton(onClick = onPreview) { Text(stringResource(R.string.vault_preview)) }; TextButton(onClick = onRestore) { Text(stringResource(R.string.vault_restore)) }; TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.delete)) } } } }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.delete)) }, text = { Text(stringResource(R.string.delete_media_confirm)) }, confirmButton = { TextButton(onClick = { onDelete(); confirm = false }) { Text(stringResource(R.string.delete)) } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}

private suspend fun importEncrypted(context: android.content.Context, container: AppContainer, uri: Uri) = withContext(Dispatchers.IO) {
    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "private_media.mp4"
    val safeName = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val source = File(context.cacheDir, "vault_source_${System.currentTimeMillis()}_$safeName")
    var encrypted: File? = null
    try {
        context.contentResolver.openInputStream(uri)?.use { input -> source.outputStream().use { input.copyTo(it) } } ?: error(context.getString(R.string.read_media_failed))
        encrypted = File(context.filesDir, "vault/${System.currentTimeMillis()}_$safeName.rkv").also { it.parentFile?.mkdirs(); File(it.parentFile, ".nomedia").createNewFile() }
        VaultCrypto.encrypt(source, encrypted!!)
        val mime = context.contentResolver.getType(uri)
        container.database.mediaDao().upsert(MediaItemEntity(title = name.substringBeforeLast('.', name), uriString = Uri.fromFile(encrypted).toString(), filePath = encrypted!!.absolutePath, mediaType = if (mime?.startsWith("image/") == true) MediaType.IMAGE else if (mime?.startsWith("audio/") == true) MediaType.AUDIO else MediaType.VIDEO, sourceTool = "vault", sizeBytes = source.length(), isInVault = true))
    } catch (t: Throwable) {
        encrypted?.delete()
        throw t
    } finally {
        source.delete()
    }
}