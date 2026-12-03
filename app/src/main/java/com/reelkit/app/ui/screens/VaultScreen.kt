package com.reelkit.app.ui.screens

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.reelkit.app.R
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.vault.PinSecurity
import com.reelkit.app.vault.VaultCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64

@Composable
fun VaultScreen(container: AppContainer, initialUri: Uri? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity = context as? FragmentActivity
    val owner = LocalLifecycleOwner.current
    val window = (context as? Activity)?.window
    var unlocked by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var setupPin by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<File?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val prefs by container.preferences.preferences.collectAsStateWithLifecycle(UserPreferences())
    val media by container.database.mediaDao().observeVault().collectAsStateWithLifecycle(emptyList())
    var queuedImport by remember(initialUri) { mutableStateOf(initialUri) }
    var deleteOriginal by remember { mutableStateOf<Uri?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { deleteOriginal = null }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { picked ->
            scope.launch {
                runCatching {
                    importEncrypted(context, container, picked)
                    if (picked.authority == MediaStore.AUTHORITY || picked.scheme == "file") {
                        deleteOriginal = picked
                    }
                    snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
                }.onFailure { error = it.message }
            }
        }
    }

    // Keep FLAG_SECURE active for the entire time VaultScreen is mounted, including in Android Recents.
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                unlocked = false
                opened = null
                scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(prefs.vaultLockoutUntilMs) {
        while (prefs.vaultLockoutUntilMs > System.currentTimeMillis()) {
            now = System.currentTimeMillis()
            delay(500)
        }
        now = System.currentTimeMillis()
    }
    LaunchedEffect(unlocked, queuedImport) {
        if (unlocked && queuedImport != null) {
            val incoming = queuedImport!!
            queuedImport = null
            runCatching {
                importEncrypted(context, container, incoming)
                snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
            }.onFailure { error = it.message }
        }
    }

    deleteOriginal?.let { uri ->
        AlertDialog(
            onDismissRequest = { deleteOriginal = null },
            title = { Text(stringResource(R.string.vault)) },
            text = { Text(stringResource(R.string.remove_original_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= 30 && uri.authority == MediaStore.AUTHORITY) {
                        val request = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
                        deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    } else {
                        runCatching {
                            if (uri.scheme == "file") uri.path?.let(::File)?.delete()
                            else context.contentResolver.delete(uri, null, null)
                        }
                        deleteOriginal = null
                    }
                }) { Text(stringResource(R.string.remove_original)) }
            },
            dismissButton = { TextButton(onClick = { deleteOriginal = null }) { Text(stringResource(R.string.keep_original)) } },
        )
    }

    if (opened != null) {
        Dialog(
            onDismissRequest = {
                opened = null
                scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() }
            },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (opened?.extension?.lowercase() in setOf("jpg", "jpeg", "png", "webp")) {
                    AsyncImage(model = Uri.fromFile(opened), contentDescription = null, modifier = Modifier.weight(1f).fillMaxWidth())
                } else {
                    VideoPlayerCard(Uri.fromFile(opened!!), Modifier.weight(1f))
                }
                Button(onClick = {
                    opened = null
                    scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() }
                }) { Text(stringResource(R.string.close)) }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ReelKitTopBar(stringResource(R.string.vault))
            if (!unlocked) {
                val firstSetup = prefs.vaultPinHash == null
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(if (firstSetup) R.string.vault_pin_setup else R.string.vault_pin_enter), style = MaterialTheme.typography.titleLarge)
                    Text("● ".repeat(pin.length) + "○ ".repeat((6 - pin.length).coerceAtLeast(0)), style = MaterialTheme.typography.headlineMedium)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val wait = (prefs.vaultLockoutUntilMs - now).coerceAtLeast(0)
                    if (wait > 0) {
                        Text(stringResource(R.string.vault_cooldown, (wait + 999) / 1000))
                    } else {
                        (1..3).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                ((row - 1) * 3 + 1..row * 3).forEach { digit ->
                                    OutlinedButton(onClick = { if (pin.length < 6) pin += digit.toString() }, modifier = Modifier.size(72.dp).padding(4.dp)) {
                                        Text(digit.toString())
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { pin = pin.dropLast(1) }) { Text("⌫") }
                            OutlinedButton(onClick = { if (pin.length < 6) pin += "0" }, modifier = Modifier.size(72.dp).padding(4.dp)) { Text("0") }
                            TextButton(onClick = {
                                scope.launch {
                                    if (pin.length != 6) {
                                        error = context.getString(R.string.vault_pin_six)
                                    } else if (firstSetup) {
                                        if (setupPin == null) {
                                            setupPin = pin; pin = ""; error = context.getString(R.string.vault_pin_confirm)
                                        } else if (setupPin == pin) {
                                            val salt = PinSecurity.generateSalt()
                                            val hash = withContext(Dispatchers.Default) { PinSecurity.hashPin(pin, salt) }
                                            container.preferences.setVaultPin(
                                                Base64.getEncoder().encodeToString(hash),
                                                Base64.getEncoder().encodeToString(salt),
                                            )
                                            container.preferences.setVaultAttempts(0, 0)
                                            unlocked = true; pin = ""; setupPin = null; error = null
                                        } else {
                                            setupPin = null; pin = ""; error = context.getString(R.string.vault_pin_mismatch)
                                        }
                                    } else {
                                        val salt = Base64.getDecoder().decode(prefs.vaultPinSalt)
                                        val hash = Base64.getDecoder().decode(prefs.vaultPinHash)
                                        val ok = withContext(Dispatchers.Default) { PinSecurity.verifyPin(pin, salt, hash) }
                                        if (ok) {
                                            container.preferences.setVaultAttempts(0, 0)
                                            unlocked = true; error = null
                                        } else {
                                            val attempts = prefs.vaultFailedAttempts + 1
                                            container.preferences.setVaultAttempts(
                                                if (attempts >= PinSecurity.MAX_ATTEMPTS) 0 else attempts,
                                                if (attempts >= PinSecurity.MAX_ATTEMPTS) System.currentTimeMillis() + PinSecurity.LOCKOUT_MS else 0,
                                            )
                                            error = context.getString(R.string.vault_pin_wrong)
                                        }
                                        pin = ""
                                    }
                                }
                            }) { Text(stringResource(R.string.unlock)) }
                        }
                        if (!firstSetup && activity != null && BiometricManager.from(context).canAuthenticate(
                                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK,
                            ) == BiometricManager.BIOMETRIC_SUCCESS
                        ) {
                            TextButton(onClick = {
                                val prompt = BiometricPrompt(
                                    activity,
                                    ContextCompat.getMainExecutor(context),
                                    object : BiometricPrompt.AuthenticationCallback() {
                                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                            unlocked = true
                                            error = null
                                            scope.launch { container.preferences.setVaultAttempts(0, 0) }
                                        }
                                    },
                                )
                                prompt.authenticate(
                                    BiometricPrompt.PromptInfo.Builder()
                                        .setTitle(context.getString(R.string.vault))
                                        .setSubtitle(context.getString(R.string.vault_biometric))
                                        .setNegativeButtonText(context.getString(R.string.cancel))
                                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)
                                        .build(),
                                )
                            }) { Text(stringResource(R.string.vault_biometric)) }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { gallery.launch("video/*") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.vault_import_video)) }
                    OutlinedButton(onClick = { gallery.launch("image/*") }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.vault_import_image)) }
                }
                if (media.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        EmptyStateCard(stringResource(R.string.empty_vault))
                    }
                } else {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(media, key = { it.id }) { item ->
                            VaultItem(
                                item = item,
                                onPreview = {
                                    scope.launch {
                                        runCatching {
                                            val encrypted = item.filePath?.let(::File)?.takeIf { it.isFile }
                                                ?: error(context.getString(R.string.read_media_failed))
                                            val temp = withContext(Dispatchers.IO) {
                                                val fallbackExt = defaultExtensionFor(item.mediaType)
                                                val decryptedName = encrypted.nameWithoutExtension.ifBlank { "item_${item.id}.$fallbackExt" }
                                                File(context.cacheDir, "vault_play/$decryptedName").also { out ->
                                                    out.parentFile?.mkdirs()
                                                    VaultCrypto.decrypt(encrypted, out)
                                                }
                                            }
                                            opened = temp
                                        }.onFailure { error = it.message }
                                    }
                                },
                                onRestore = {
                                    scope.launch {
                                        runCatching {
                                            val encrypted = item.filePath?.let(::File)?.takeIf { it.isFile }
                                                ?: error(context.getString(R.string.read_media_failed))
                                            withContext(Dispatchers.IO) {
                                                val temp = File(context.cacheDir, "restore_${item.id}_${encrypted.nameWithoutExtension}")
                                                try {
                                                    VaultCrypto.decrypt(encrypted, temp)
                                                    val kind = when (item.mediaType) {
                                                        MediaType.AUDIO -> SavedMediaKind.AUDIO
                                                        MediaType.IMAGE, MediaType.STICKER -> SavedMediaKind.IMAGE
                                                        MediaType.VIDEO -> SavedMediaKind.VIDEO
                                                    }
                                                    MediaStoreSaver.save(context, temp, kind, "vault_restore")
                                                } finally {
                                                    temp.delete()
                                                }
                                            }
                                            snackbarHostState.showSnackbar(context.getString(R.string.restored_to_gallery))
                                        }.onFailure { error = it.message }
                                    }
                                },
                                onDelete = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { item.filePath?.let(::File)?.delete() }
                                        container.database.mediaDao().delete(item.id)
                                    }
                                },
                            )
                        }
                    }
                }
                TextButton(onClick = { unlocked = false; opened = null }) { Text(stringResource(R.string.lock_vault)) }
            }
            error?.takeIf { unlocked }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(4.dp))
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp))
    }
}

@Composable
private fun VaultItem(item: MediaItemEntity, onPreview: () -> Unit, onRestore: () -> Unit, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onPreview) { Text(stringResource(R.string.vault_preview)) }
                TextButton(onClick = onRestore) { Text(stringResource(R.string.vault_restore)) }
                TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.delete)) }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.delete_media_confirm)) },
            confirmButton = { TextButton(onClick = { onDelete(); confirm = false }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun defaultExtensionFor(type: MediaType): String = when (type) {
    MediaType.IMAGE -> "jpg"
    MediaType.STICKER -> "webp"
    MediaType.AUDIO -> "m4a"
    MediaType.VIDEO -> "mp4"
}

private suspend fun importEncrypted(context: android.content.Context, container: AppContainer, uri: Uri) = withContext(Dispatchers.IO) {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "private_media"
    val mime = context.contentResolver.getType(uri)
    val mediaType = when {
        mime?.startsWith("image/") == true -> MediaType.IMAGE
        mime?.startsWith("audio/") == true -> MediaType.AUDIO
        else -> MediaType.VIDEO
    }
    val hasExt = name.contains('.') && name.substringAfterLast('.').length in 2..5
    val fileNameWithExt = if (hasExt) name else "$name.${defaultExtensionFor(mediaType)}"
    val safeName = fileNameWithExt.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val source = File(context.cacheDir, "vault_source_${System.currentTimeMillis()}_$safeName")
    var encrypted: File? = null
    try {
        context.contentResolver.openInputStream(uri)?.use { input -> source.outputStream().use { input.copyTo(it) } }
            ?: error(context.getString(R.string.read_media_failed))
        encrypted = File(context.filesDir, "vault/${System.currentTimeMillis()}_$safeName.rkv").also {
            it.parentFile?.mkdirs()
            File(it.parentFile, ".nomedia").createNewFile()
        }
        VaultCrypto.encrypt(source, encrypted)
        container.database.mediaDao().upsert(
            MediaItemEntity(
                title = name.substringBeforeLast('.', name),
                uriString = Uri.fromFile(encrypted).toString(),
                filePath = encrypted.absolutePath,
                mediaType = mediaType,
                sourceTool = "vault",
                sizeBytes = source.length(),
                isInVault = true,
            ),
        )
    } catch (t: Throwable) {
        encrypted?.delete()
        throw t
    } finally {
        source.delete()
    }
}
