package com.reelkit.app.ui.screens

import com.reelkit.app.vault.VaultIntakeItem
import com.reelkit.app.vault.VaultSourceMissingException
import com.reelkit.app.vault.parseVaultIntakeManifestItems
import com.reelkit.app.ads.findActivity
import android.net.Uri
import android.os.StatFs
import com.reelkit.app.vault.consumeVaultIntake
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reelkit.app.ui.components.rememberVideoImageLoader
import coil.compose.AsyncImage
import com.reelkit.app.R
import com.reelkit.app.data.db.MediaItemEntity
import com.reelkit.app.data.db.MediaType
import com.reelkit.app.data.prefs.UserPreferences
import com.reelkit.app.di.AppContainer
import com.reelkit.app.media.MediaStoreSaver
import com.reelkit.app.media.SavedMediaKind
import com.reelkit.app.media.rememberMediaSavePermissionGate
import com.reelkit.app.ui.components.EmptyStateCard
import com.reelkit.app.ui.components.ReelKitTopBar
import com.reelkit.app.ui.components.StudioCard
import com.reelkit.app.ui.components.formatUserFacingError
import com.reelkit.app.ui.components.StudioPrimaryButton
import com.reelkit.app.ui.components.VideoPlayerCard
import com.reelkit.app.ui.theme.ReelKitPalette
import com.reelkit.app.vault.PinSecurity
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.VaultThumbnailCache
import com.reelkit.app.vault.VaultThumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64

internal fun wipeVaultStorageAndCaches(filesDir: File, cacheDir: File) {
    runCatching { File(filesDir, "vault").deleteRecursively() }
    runCatching { File(filesDir, "vault_thumbs").deleteRecursively() }
    runCatching { File(cacheDir, "vault_play").deleteRecursively() }
    runCatching { File(cacheDir, "vault_intake").deleteRecursively() }
    runCatching { File(cacheDir, "vault_restore").deleteRecursively() }
    runCatching { File(cacheDir, "restore").deleteRecursively() }
    runCatching {
        cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("vault_source_") || file.name.startsWith("vault_lib_")) {
                file.deleteRecursively()
            }
        }
    }
}

private enum class VaultAuthStage {
    PIN_ENTRY,
    SETUP_RECOVERY,
    RECOVER_ANSWERS,
    RESET_PIN,
}

@Composable
fun VaultScreen(container: AppContainer, initialUri: Uri? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity = context.findActivity() as? FragmentActivity
    val owner = LocalLifecycleOwner.current
    val window = context.findActivity()?.window
    var unlocked by remember { mutableStateOf(false) }
    val thumbCache = remember { VaultThumbnailCache(maxEntries = 36) }
    val thumbDecodeSemaphore = remember { Semaphore(2) }
    var thumbnailSession by remember { mutableIntStateOf(0) }
    var needsThumbAuth by remember { mutableStateOf(false) }
    var thumbAuthAttempted by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf(VaultAuthStage.PIN_ENTRY) }
    var pin by remember { mutableStateOf("") }
    var setupPin by remember { mutableStateOf<String?>(null) }
    var q1 by remember { mutableStateOf("") }
    var q2 by remember { mutableStateOf("") }
    var q3 by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<File?>(null) }
    var openingPreview by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showSecuritySheet by remember { mutableStateOf(false) }
    var biometricInProgress by remember { mutableStateOf(false) }
    var verifyingPin by remember { mutableStateOf(false) }
    var recoveryFromSettings by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    val prefsState by container.preferences.preferences.collectAsStateWithLifecycle(initialValue = null as UserPreferences?)
    val prefs = prefsState
    val media by container.database.mediaDao().observeVault().collectAsStateWithLifecycle(emptyList())
    var handledInitialUri by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteOriginal by remember { mutableStateOf<Uri?>(null) }
    var pendingOriginals by remember { mutableStateOf<List<Uri>>(emptyList()) }
    LaunchedEffect(deleteOriginal, pendingOriginals) {
        if (deleteOriginal == null && pendingOriginals.isNotEmpty()) {
            deleteOriginal = pendingOriginals.first()
            pendingOriginals = pendingOriginals.drop(1)
        }
    }
    val snackbarHostState = remember { SnackbarHostState() }

    suspend fun runWithVaultKey(block: suspend () -> Unit) {
        com.reelkit.app.vault.runWithVaultAuth(
            context = context,
            onBiometricStateChanged = { biometricInProgress = it },
        ) {
            block()
        }
    }

    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { deleteOriginal = null }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { picked ->
            scope.launch {
                runCatching {
                    runWithVaultKey { importEncrypted(context, container, picked) }
                    com.reelkit.app.ads.AdManager.maybeShowInterstitial(context)
                    val deletableMediaUri = MediaStoreSaver.resolveMediaStoreDeleteUri(context, picked)
                    val documentSupportsDelete = withContext(Dispatchers.IO) {
                        runCatching {
                            DocumentsContract.isDocumentUri(context, picked) &&
                                context.contentResolver.query(picked, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use {
                                    it.moveToFirst() && it.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0
                                } == true
                        }.getOrDefault(false)
                    }
                    if (deletableMediaUri != null || picked.scheme == "file" || documentSupportsDelete) {
                        deleteOriginal = deletableMediaUri ?: picked
                    }
                    snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
                }.onFailure { error = formatUserFacingError(context, it.message, it) }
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
            if (event == Lifecycle.Event.ON_PAUSE) {
                thumbCache.clear()
                needsThumbAuth = false
                thumbAuthAttempted = false
                thumbnailSession++
            }
            if (event == Lifecycle.Event.ON_RESUME) thumbnailSession++
            if (event == Lifecycle.Event.ON_PAUSE && unlocked && !biometricInProgress) {
                thumbCache.clear(); unlocked = false
                opened = null
                openingPreview = false
                pin = ""
                setupPin = null
                stage = VaultAuthStage.PIN_ENTRY
                scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() }
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val lockoutUntilMs = prefs?.vaultLockoutUntilMs ?: 0L
    val recoveryLockoutUntilMs = prefs?.vaultRecoveryLockoutUntilMs ?: 0L
    LaunchedEffect(lockoutUntilMs, recoveryLockoutUntilMs) {
        while (maxOf(lockoutUntilMs, recoveryLockoutUntilMs) > System.currentTimeMillis()) {
            now = System.currentTimeMillis()
            delay(500)
        }
        now = System.currentTimeMillis()
    }
    val runWithStorageSavePermission = rememberMediaSavePermissionGate(context) {
        scope.launch { snackbarHostState.showSnackbar(context.getString(R.string.storage_permission_required)) }
    }
    LaunchedEffect(unlocked) {
        if (!unlocked) {
            thumbCache.clear()
            needsThumbAuth = false
            thumbAuthAttempted = false
        }
    }
    LaunchedEffect(unlocked, needsThumbAuth) {
        if (!unlocked || !needsThumbAuth || thumbAuthAttempted) return@LaunchedEffect
        thumbAuthAttempted = true
        runCatching {
            runWithVaultKey { }
        }.onSuccess {
            needsThumbAuth = false
            thumbnailSession++
        }.onFailure { failure ->
            needsThumbAuth = false
            if (VaultCrypto.isKeyInvalidated(failure)) {
                error = formatUserFacingError(context, failure.message, failure)
            }
        }
    }
    LaunchedEffect(unlocked, initialUri) {
        if (unlocked) {
            val directUri = initialUri?.takeIf { it.toString() != handledInitialUri }
            val sources = File(context.cacheDir, "vault_intake")
                .listFiles { f -> f.isFile && f.extension == "rki" }.orEmpty().sortedBy { it.name }
                .map { Uri.fromFile(it) }.plus(listOfNotNull(directUri))
                .distinctBy { incoming ->
                    if (incoming.scheme == "file") incoming.path?.let { File(it).canonicalPath } else incoming.toString()
                }
            if (sources.isEmpty()) return@LaunchedEffect
            var totalImported = 0
            var firstError: String? = null
            for (incoming in sources) {
                try {
                    val batchFile = incoming.takeIf { it.scheme == "file" && it.path?.endsWith(".rki") == true }?.path?.let(::File)
                        ?.takeIf { file -> listOf("vault_intake", "downloads").any { file.canonicalFile.parentFile == File(context.cacheDir, it).canonicalFile } }
                    val imports: List<VaultIntakeItem> = if (batchFile != null) {
                        val text = withContext(Dispatchers.IO) { batchFile.readText() }
                        val parsed = parseVaultIntakeManifestItems(text)
                        if (parsed == null) {
                            withContext(Dispatchers.IO) {
                                check(!batchFile.exists() || batchFile.delete()) { "Could not remove corrupt vault intake" }
                            }
                            if (firstError == null) firstError = context.getString(R.string.read_media_failed)
                            if (incoming == directUri) handledInitialUri = directUri.toString()
                            continue
                        }
                        parsed
                    } else listOf(VaultIntakeItem(
                        sourceUriOrPath = incoming.toString(),
                        mediaStoreDeleteUri = MediaStoreSaver.resolveMediaStoreDeleteUri(context, incoming)?.toString(),
                    ))
                    val res = consumeVaultIntake(imports, batchFile) { entry ->
                        runWithVaultKey { importEncrypted(context, container, Uri.parse(entry.sourceUriOrPath)) }
                        withContext(Dispatchers.IO) {
                            entry.deleteFilePathsAfterImport.forEach { path ->
                                val file = File(path)
                                check(!file.exists() || file.delete()) { "Could not delete imported source" }
                            }
                        }
                        entry.sourceLibraryMediaId?.let { container.database.mediaDao().delete(it) }
                        entry.mediaStoreDeleteUri?.let { pendingOriginals = pendingOriginals + Uri.parse(it) }
                    }
                    totalImported += res.importedCount
                    if (res.skippedMissingCount > 0 && firstError == null) {
                        firstError = res.lastSkippedMessage ?: context.getString(R.string.read_media_failed)
                    }
                    if (incoming == directUri) handledInitialUri = directUri.toString()
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    if (firstError == null) firstError = formatUserFacingError(context, t.message, t)
                }
            }
            if (firstError != null) error = firstError
            if (totalImported > 0) {
                com.reelkit.app.ads.AdManager.maybeShowInterstitial(context)
                snackbarHostState.showSnackbar(context.getString(R.string.saved_to_vault))
            }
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
                                when {
                                    uri.scheme == "file" -> uri.path?.let(::File)?.delete()
                                    DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.deleteDocument(context.contentResolver, uri)
                                    else -> context.contentResolver.delete(uri, null, null)
                                }
                            }
                        }
                        deleteOriginal = null
                    }
                }) { Text(stringResource(R.string.remove_original)) }
            },
            dismissButton = { TextButton(onClick = { deleteOriginal = null }) { Text(stringResource(R.string.keep_original)) } },
        )
    }

    if (showSecuritySheet && unlocked) {
        AlertDialog(
            onDismissRequest = { showSecuritySheet = false },
            title = { Text(stringResource(R.string.vault_security_settings)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            showSecuritySheet = false
                            thumbCache.clear(); unlocked = false
                            opened = null
                            pin = ""
                            setupPin = null
                            stage = VaultAuthStage.RESET_PIN
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(stringResource(R.string.vault_change_pin))
                    }
                    OutlinedButton(
                        onClick = {
                            showSecuritySheet = false
                            thumbCache.clear(); unlocked = false
                            opened = null
                            q1 = ""; q2 = ""; q3 = ""; error = null
                            recoveryFromSettings = true
                            stage = VaultAuthStage.SETUP_RECOVERY
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(stringResource(R.string.vault_update_recovery))
                    }
                    OutlinedButton(
                        onClick = {
                            showSecuritySheet = false
                            showResetConfirm = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(stringResource(R.string.vault_reset), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSecuritySheet = false }) { Text(stringResource(R.string.close)) }
            },
        )
    }

    if (opened != null || openingPreview) {
        Dialog(
            onDismissRequest = {
                opened = null
                openingPreview = false
                scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() }
            },
            properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
        ) {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (openingPreview) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else if (opened?.extension?.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif")) {
                        AsyncImage(imageLoader = rememberVideoImageLoader(), model = Uri.fromFile(opened), contentDescription = null, modifier = Modifier.weight(1f).fillMaxWidth())
                    } else {
                        VideoPlayerCard(Uri.fromFile(opened!!), Modifier.weight(1f))
                    }
                    StudioPrimaryButton(
                        text = stringResource(R.string.close),
                        onClick = {
                            opened = null
                            openingPreview = false
                            scope.launch(Dispatchers.IO) { File(context.cacheDir, "vault_play").deleteRecursively() }
                        },
                    )
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!unlocked) ReelKitTopBar(title = stringResource(R.string.vault))
            if (prefs == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (prefs.vaultCorrupted || (prefs.vaultPinHash == null && media.isNotEmpty())) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    StudioCard(accentBorder = MaterialTheme.colorScheme.error.copy(alpha = 0.5f)) {
                        Text(stringResource(R.string.vault_corrupted_title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.vault_corrupted_desc), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { showResetConfirm = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.vault_reset))
                        }
                    }
                }
            } else if (!unlocked) {
                val firstSetup = prefs.vaultPinHash == null
                when (stage) {
                    VaultAuthStage.SETUP_RECOVERY -> {
                        SecurityQuestionsForm(
                            title = stringResource(R.string.vault_recovery_setup_title),
                            subtitle = stringResource(R.string.vault_recovery_setup_desc),
                            buttonLabel = stringResource(R.string.vault_save_recovery),
                            q1 = q1,
                            q2 = q2,
                            q3 = q3,
                            onQ1Change = { q1 = it; error = null },
                            onQ2Change = { q2 = it; error = null },
                            onQ3Change = { q3 = it; error = null },
                            error = error,
                            onSubmit = {
                                if (PinSecurity.normalizeAnswer(q1).length < PinSecurity.MIN_RECOVERY_ANSWER_LENGTH ||
                                    PinSecurity.normalizeAnswer(q2).length < PinSecurity.MIN_RECOVERY_ANSWER_LENGTH ||
                                    PinSecurity.normalizeAnswer(q3).length < PinSecurity.MIN_RECOVERY_ANSWER_LENGTH
                                ) {
                                    error = context.getString(R.string.vault_answers_short)
                                    return@SecurityQuestionsForm
                                }
                                scope.launch {
                                    val encoder = Base64.getEncoder()
                                    val creds = withContext(Dispatchers.Default) {
                                        val salt1 = PinSecurity.generateSalt()
                                        val hash1 = PinSecurity.hashAnswerEncoded(q1, salt1)
                                        val salt2 = PinSecurity.generateSalt()
                                        val hash2 = PinSecurity.hashAnswerEncoded(q2, salt2)
                                        val salt3 = PinSecurity.generateSalt()
                                        val hash3 = PinSecurity.hashAnswerEncoded(q3, salt3)
                                        listOf(
                                            hash1, encoder.encodeToString(salt1),
                                            hash2, encoder.encodeToString(salt2),
                                            hash3, encoder.encodeToString(salt3),
                                        )
                                    }
                                    container.preferences.setVaultRecovery(
                                        q1Hash = creds[0],
                                        q1Salt = creds[1],
                                        q2Hash = creds[2],
                                        q2Salt = creds[3],
                                        q3Hash = creds[4],
                                        q3Salt = creds[5],
                                    )
                                    q1 = ""; q2 = ""; q3 = ""; error = null
                                    recoveryFromSettings = false
                                    stage = VaultAuthStage.PIN_ENTRY
                                    unlocked = true
                                    snackbarHostState.showSnackbar(context.getString(R.string.vault_recovery_saved))
                                }
                            },
                            onCancel = {
                                q1 = ""; q2 = ""; q3 = ""; error = null
                                if (recoveryFromSettings) {
                                    recoveryFromSettings = false
                                    stage = VaultAuthStage.PIN_ENTRY
                                    unlocked = true
                                } else {
                                    scope.launch {
                                        container.preferences.clearVaultPinOnly()
                                        pin = ""; setupPin = null
                                        stage = VaultAuthStage.PIN_ENTRY
                                    }
                                }
                            },
                        )
                    }

                    VaultAuthStage.RECOVER_ANSWERS -> {
                        val recoveryWait = (prefs.vaultRecoveryLockoutUntilMs - now).coerceAtLeast(0L)
                        if (recoveryWait > 0L) {
                            Column(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                val sec = ((recoveryWait + 999) / 1000).toInt()
                                StudioCard {
                                    Text(
                                        text = pluralStringResource(R.plurals.vault_cooldown, sec, sec),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                TextButton(onClick = { q1 = ""; q2 = ""; q3 = ""; error = null; stage = VaultAuthStage.PIN_ENTRY }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                        } else {
                            SecurityQuestionsForm(
                                title = stringResource(R.string.vault_recover_title),
                                subtitle = stringResource(R.string.vault_recovery_setup_desc),
                                buttonLabel = stringResource(R.string.vault_verify_answers),
                                q1 = q1,
                                q2 = q2,
                                q3 = q3,
                                onQ1Change = { q1 = it; error = null },
                                onQ2Change = { q2 = it; error = null },
                                onQ3Change = { q3 = it; error = null },
                                error = error,
                                onSubmit = {
                                    if (verifyingPin) return@SecurityQuestionsForm
                                    scope.launch {
                                        verifyingPin = true
                                        try {
                                            val latest = container.preferences.preferences.first()
                                            if (!latest.hasRecoveryQuestions) return@launch
                                            val decoder = Base64.getDecoder()
                                            val results = runCatching {
                                                withContext(Dispatchers.Default) {
                                                    Triple(
                                                        PinSecurity.verifyEncodedAnswer(q1, decoder.decode(latest.vaultQ1Salt), latest.vaultQ1Hash!!),
                                                        PinSecurity.verifyEncodedAnswer(q2, decoder.decode(latest.vaultQ2Salt), latest.vaultQ2Hash!!),
                                                        PinSecurity.verifyEncodedAnswer(q3, decoder.decode(latest.vaultQ3Salt), latest.vaultQ3Hash!!),
                                                    )
                                                }
                                            }.getOrNull()
                                            if (results != null && results.first.matched && results.second.matched && results.third.matched) {
                                                if (results.first.needsRehash || results.second.needsRehash || results.third.needsRehash) {
                                                    val encoder = Base64.getEncoder()
                                                    val upgraded = withContext(Dispatchers.Default) {
                                                        val s1 = PinSecurity.generateSalt(); val s2 = PinSecurity.generateSalt(); val s3 = PinSecurity.generateSalt()
                                                        listOf(
                                                            PinSecurity.hashAnswerEncoded(q1, s1), encoder.encodeToString(s1),
                                                            PinSecurity.hashAnswerEncoded(q2, s2), encoder.encodeToString(s2),
                                                            PinSecurity.hashAnswerEncoded(q3, s3), encoder.encodeToString(s3),
                                                        )
                                                    }
                                                    container.preferences.setVaultRecovery(upgraded[0], upgraded[1], upgraded[2], upgraded[3], upgraded[4], upgraded[5])
                                                }
                                                container.preferences.setVaultRecoveryAttempts(0, 0, 0)
                                                q1 = ""; q2 = ""; q3 = ""; pin = ""; setupPin = null; error = null
                                                stage = VaultAuthStage.RESET_PIN
                                            } else {
                                                val attempts = latest.vaultRecoveryFailedAttempts + 1
                                                if (attempts >= PinSecurity.MAX_ATTEMPTS) {
                                                    val nextStreak = latest.vaultRecoveryLockoutStreak + 1
                                                    container.preferences.setVaultRecoveryAttempts(
                                                        attempts = 0,
                                                        lockoutUntilMs = System.currentTimeMillis() + PinSecurity.lockoutDurationMs(nextStreak),
                                                        lockoutStreak = nextStreak,
                                                    )
                                                } else {
                                                    container.preferences.setVaultRecoveryAttempts(attempts, 0, latest.vaultRecoveryLockoutStreak)
                                                }
                                                error = context.getString(R.string.vault_recovery_wrong)
                                            }
                                        } finally {
                                            verifyingPin = false
                                        }
                                    }
                                },
                                onCancel = {
                                    q1 = ""; q2 = ""; q3 = ""; error = null
                                    stage = VaultAuthStage.PIN_ENTRY
                                },
                            )
                        }
                    }

                    VaultAuthStage.PIN_ENTRY, VaultAuthStage.RESET_PIN -> {
                        val isCreateFlow = firstSetup || stage == VaultAuthStage.RESET_PIN
                        val titleRes = when {
                            setupPin != null -> R.string.vault_pin_confirm
                            stage == VaultAuthStage.RESET_PIN -> R.string.vault_set_new_pin
                            firstSetup -> R.string.vault_pin_setup
                            else -> R.string.vault_pin_enter
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (stage == VaultAuthStage.RESET_PIN) Icons.Rounded.Key else Icons.Rounded.Shield,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                repeat(6) { idx ->
                                    val filled = idx < pin.length
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (filled) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.surfaceVariant,
                                            )
                                            .border(
                                                width = 1.dp,
                                                color = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                shape = CircleShape,
                                            ),
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 22.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                error?.let {
                                    Text(
                                        text = it,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                            val wait = if (stage == VaultAuthStage.RESET_PIN) 0L else (prefs.vaultLockoutUntilMs - now).coerceAtLeast(0)
                            if (wait > 0) {
                                val sec = ((wait + 999) / 1000).toInt()
                                StudioCard {
                                    Text(
                                        text = pluralStringResource(R.plurals.vault_cooldown, sec, sec),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            } else {
                                (1..3).forEach { row ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                        ((row - 1) * 3 + 1..row * 3).forEach { digit ->
                                            PinKeypadDigit(
                                                label = digit.toString(),
                                                onClick = { if (pin.length < 6) { pin += digit.toString(); error = null } },
                                            )
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    PinKeypadIcon(
                                        icon = Icons.Rounded.Clear,
                                        label = stringResource(R.string.clear),
                                        onClick = { pin = ""; error = null },
                                    )
                                    PinKeypadDigit(
                                        label = "0",
                                        onClick = { if (pin.length < 6) { pin += "0"; error = null } },
                                    )
                                    PinKeypadIcon(
                                        icon = Icons.AutoMirrored.Rounded.Backspace,
                                        label = stringResource(R.string.backspace),
                                        onClick = { if (pin.isNotEmpty()) pin = pin.dropLast(1) },
                                    )
                                }
                                val submitPin: () -> Unit = submitPin@ {
                                    if (verifyingPin) return@submitPin
                                    scope.launch {
                                        if (pin.length != 6) {
                                            error = context.getString(R.string.vault_pin_six)
                                            return@launch
                                        }
                                        if (isCreateFlow) {
                                            if (setupPin == null) {
                                                setupPin = pin
                                                pin = ""
                                                error = null
                                            } else if (setupPin == pin) {
                                                verifyingPin = true
                                                try {
                                                    val salt = PinSecurity.generateSalt()
                                                    val encodedHash = withContext(Dispatchers.Default) { PinSecurity.hashPinEncoded(pin, salt) }
                                                    container.preferences.setVaultPin(
                                                        encodedHash,
                                                        Base64.getEncoder().encodeToString(salt),
                                                    )
                                                    container.preferences.setVaultAttempts(0, 0, 0)
                                                    pin = ""
                                                    setupPin = null
                                                    error = null
                                                    if (!prefs.hasRecoveryQuestions) {
                                                        q1 = ""; q2 = ""; q3 = ""
                                                        recoveryFromSettings = false
                                                        stage = VaultAuthStage.SETUP_RECOVERY
                                                    } else {
                                                        stage = VaultAuthStage.PIN_ENTRY
                                                        unlocked = true
                                                    }
                                                } finally {
                                                    verifyingPin = false
                                                }
                                            } else {
                                                setupPin = null
                                                pin = ""
                                                error = context.getString(R.string.vault_pin_mismatch)
                                            }
                                        } else {
                                            verifyingPin = true
                                            try {
                                                val latest = container.preferences.preferences.first()
                                                val result = runCatching {
                                                    val decoder = Base64.getDecoder()
                                                    val salt = decoder.decode(latest.vaultPinSalt)
                                                    val encodedHash = latest.vaultPinHash!!
                                                    withContext(Dispatchers.Default) { PinSecurity.verifyEncodedPin(pin, salt, encodedHash) }
                                                }.getOrDefault(com.reelkit.app.vault.PinVerifyResult(matched = false, needsRehash = false))
                                                if (result.matched) {
                                                    if (result.needsRehash) {
                                                        val newSalt = PinSecurity.generateSalt()
                                                        val newEncoded = withContext(Dispatchers.Default) { PinSecurity.hashPinEncoded(pin, newSalt) }
                                                        container.preferences.setVaultPin(newEncoded, Base64.getEncoder().encodeToString(newSalt))
                                                    }
                                                    container.preferences.setVaultAttempts(0, 0, 0)
                                                    unlocked = true
                                                    error = null
                                                } else {
                                                    val attempts = latest.vaultFailedAttempts + 1
                                                    if (attempts >= PinSecurity.MAX_ATTEMPTS) {
                                                        val nextStreak = latest.vaultLockoutStreak + 1
                                                        container.preferences.setVaultAttempts(
                                                            attempts = 0,
                                                            lockoutUntilMs = System.currentTimeMillis() + PinSecurity.lockoutDurationMs(nextStreak),
                                                            lockoutStreak = nextStreak,
                                                        )
                                                    } else {
                                                        container.preferences.setVaultAttempts(attempts, 0, latest.vaultLockoutStreak)
                                                    }
                                                    error = context.getString(R.string.vault_pin_wrong)
                                                }
                                                pin = ""
                                            } finally {
                                                verifyingPin = false
                                            }
                                        }
                                    }
                                }
                                val bioManager = remember(context) { BiometricManager.from(context) }
                                val strongBioAvailable = bioManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
                                val weakBioAvailable = !strongBioAvailable &&
                                    bioManager.canAuthenticate(
                                        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK,
                                    ) == BiometricManager.BIOMETRIC_SUCCESS
                                val credentialAvailable = Build.VERSION.SDK_INT >= 30 && bioManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
                                val supportsKeystoreAuth = Build.VERSION.SDK_INT >= 30 && (strongBioAvailable || credentialAvailable)
                                val unlockBiometric: () -> Unit = {
                                    biometricInProgress = true
                                    val prompt = BiometricPrompt(
                                        requireNotNull(activity),
                                        ContextCompat.getMainExecutor(context),
                                        object : BiometricPrompt.AuthenticationCallback() {
                                            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                                                biometricInProgress = false
                                                unlocked = true
                                                error = null
                                                scope.launch { container.preferences.setVaultAttempts(0, 0, 0) }
                                            }

                                            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                                biometricInProgress = false
                                                if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                                                    errorCode != BiometricPrompt.ERROR_USER_CANCELED
                                                ) {
                                                    error = errString.toString()
                                                }
                                            }

                                            override fun onAuthenticationFailed() {
                                                // Keep biometricInProgress = true while prompt stays visible for retry.
                                            }
                                        },
                                    )
                                    prompt.authenticate(
                                        BiometricPrompt.PromptInfo.Builder()
                                            .setTitle(context.getString(R.string.vault))
                                            .setSubtitle(context.getString(R.string.vault_biometric))
                                            .apply { if (!supportsKeystoreAuth) setNegativeButtonText(context.getString(R.string.cancel)) }
                                            .setAllowedAuthenticators(
                                                if (supportsKeystoreAuth) BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                                                else if (strongBioAvailable) BiometricManager.Authenticators.BIOMETRIC_STRONG
                                                else BiometricManager.Authenticators.BIOMETRIC_WEAK,
                                            )
                                            .build(),
                                    )
                                }
                                val keypadWidth = 200.dp
                                val canUseBiometric = !firstSetup && stage == VaultAuthStage.PIN_ENTRY && activity != null &&
                                    (strongBioAvailable || weakBioAvailable || credentialAvailable)
                                if (!isCreateFlow && canUseBiometric) {
                                    Row(
                                        Modifier.widthIn(max = 312.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Button(
                                            onClick = submitPin,
                                            enabled = !verifyingPin,
                                            modifier = Modifier.weight(1f).height(50.dp),
                                            shape = RoundedCornerShape(14.dp),
                                        ) { Text(stringResource(R.string.unlock)) }
                                        OutlinedButton(
                                            onClick = unlockBiometric,
                                            modifier = Modifier.weight(1f).height(50.dp),
                                            shape = RoundedCornerShape(14.dp),
                                        ) {
                                            Icon(Icons.Rounded.Fingerprint, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.size(6.dp))
                                            Text(stringResource(R.string.vault_biometric_short))
                                        }
                                    }
                                } else {
                                    StudioPrimaryButton(
                                        text = stringResource(if (isCreateFlow) R.string.vault_create_pin else R.string.unlock),
                                        onClick = submitPin,
                                        enabled = !verifyingPin,
                                        modifier = Modifier.width(keypadWidth),
                                    )
                                }
                                if (stage == VaultAuthStage.RESET_PIN) {
                                    TextButton(onClick = {
                                        pin = ""; setupPin = null; error = null
                                        stage = VaultAuthStage.PIN_ENTRY
                                    }) {
                                        Text(stringResource(R.string.cancel))
                                    }
                                } else if (!firstSetup) {
                                    if (prefs.hasRecoveryQuestions) {
                                        TextButton(onClick = {
                                            q1 = ""; q2 = ""; q3 = ""; pin = ""; error = null
                                            stage = VaultAuthStage.RECOVER_ANSWERS
                                        }) {
                                            Text(stringResource(R.string.vault_forgot_pin))
                                        }
                                    } else {
                                        Text(
                                            text = stringResource(R.string.vault_recovery_not_set),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        TextButton(
                                            onClick = { showResetConfirm = true },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.vault_reset))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(span = { GridItemSpan(2) }) {
                        ReelKitTopBar(
                            title = stringResource(R.string.vault),
                            trailing = {
                                TextButton(onClick = { showSecuritySheet = true }) {
                                    Text(stringResource(R.string.vault_security_settings))
                                }
                            },
                        )
                    }
                    item(span = { GridItemSpan(2) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!prefs.hasRecoveryQuestions) {
                                StudioCard(
                                    onClick = {
                                        thumbCache.clear(); unlocked = false
                                        opened = null
                                        q1 = ""; q2 = ""; q3 = ""; error = null
                                        recoveryFromSettings = true
                                        stage = VaultAuthStage.SETUP_RECOVERY
                                    },
                                    accentBorder = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(Icons.Rounded.Security, null, tint = MaterialTheme.colorScheme.primary)
                                        Column(Modifier.weight(1f)) {
                                            Text(stringResource(R.string.vault_recovery_setup_title), style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                stringResource(R.string.vault_recovery_setup_desc),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            if (prefs.vaultAuthKeyInvalidated || error == context.getString(R.string.vault_key_invalidated)) {
                                StudioCard(accentBorder = MaterialTheme.colorScheme.error.copy(alpha = 0.5f)) {
                                    Text(
                                        text = stringResource(R.string.vault_key_invalidated),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Button(
                                        onClick = { showResetConfirm = true },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(stringResource(R.string.vault_reset))
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { gallery.launch(arrayOf("video/*")) },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp),
                                ) { Text(stringResource(R.string.vault_import_video)) }
                                OutlinedButton(
                                    onClick = { gallery.launch(arrayOf("image/*")) },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp),
                                ) { Text(stringResource(R.string.vault_import_image)) }
                            }
                        }
                    }
                    if (media.isEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            EmptyStateCard(stringResource(R.string.empty_vault), icon = Icons.Rounded.Lock)
                        }
                    }
                    items(media, key = { it.id }) { item ->
                        if (unlocked && item.mediaType != MediaType.AUDIO && thumbCache.peek(item.id) == null) {
                            LaunchedEffect(item.id, item.filePath, thumbnailSession, unlocked) {
                                if (!unlocked || thumbCache.peek(item.id) != null) return@LaunchedEffect
                                val decoded = runCatching {
                                    thumbDecodeSemaphore.withPermit {
                                        withContext(Dispatchers.IO) {
                                            val encrypted = item.filePath?.let(::File)?.takeIf { it.isFile } ?: return@withContext null
                                            val thumb = VaultThumbnails.thumbFileFor(context.filesDir, encrypted)
                                            if (!thumb.isFile) {
                                                val source = File(
                                                    context.cacheDir,
                                                    "vault_play/backfill_${item.id}.${defaultExtensionFor(item.mediaType)}",
                                                )
                                                try {
                                                    source.parentFile?.mkdirs()
                                                    VaultCrypto.decrypt(
                                                        encrypted,
                                                        source,
                                                        context,
                                                        expectedPlainSize = item.sizeBytes.takeIf { it > 0L },
                                                    )
                                                    currentCoroutineContext().ensureActive()
                                                    VaultThumbnails.generateThumbnail(
                                                        context,
                                                        source,
                                                        encrypted,
                                                        item.mediaType == MediaType.VIDEO,
                                                    )
                                                } finally {
                                                    source.delete()
                                                }
                                            }
                                            if (thumb.isFile) VaultThumbnails.decryptThumbnailBitmapOrThrow(context, thumb) else null
                                        }
                                    }
                                }.getOrElse { failure ->
                                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                                    if (VaultCrypto.isKeyInvalidated(failure)) {
                                        error = formatUserFacingError(context, failure.message, failure)
                                    } else if (VaultThumbnails.isVaultAuthFailure(failure) && !thumbAuthAttempted) {
                                        needsThumbAuth = true
                                    }
                                    null
                                }
                                if (unlocked && decoded != null && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                    thumbCache.put(item.id, decoded)
                                }
                            }
                        }
                        VaultGridCard(
                            item = item,
                            thumbnail = thumbCache[item.id],
                            onPreview = {
                                openingPreview = true
                                scope.launch {
                                    runCatching {
                                        error = null
                                        runWithVaultKey {
                                            val encrypted = item.filePath?.let(::File)?.takeIf { it.isFile }
                                                ?: error(context.getString(R.string.read_media_failed))
                                            val expectedSize = item.sizeBytes.takeIf { it > 0L }
                                            val temp = withContext(Dispatchers.IO) {
                                                val fallbackExt = defaultExtensionFor(item.mediaType)
                                                val decryptedName = cleanVaultRestoredName(
                                                    encrypted.nameWithoutExtension,
                                                    fallbackBase = "item_${item.id}",
                                                    fallbackExt = fallbackExt,
                                                )
                                                File(context.cacheDir, "vault_play/$decryptedName").also { out ->
                                                    out.parentFile?.mkdirs()
                                                    VaultCrypto.decrypt(encrypted, out, context, expectedPlainSize = expectedSize)
                                                }
                                            }
                                            if (unlocked && openingPreview) opened = temp else temp.delete()
                                        }
                                    }.onFailure { error = formatUserFacingError(context, it.message, it) }
                                    openingPreview = false
                                }
                            },
                            onRestore = {
                                runWithStorageSavePermission {
                                    scope.launch {
                                        runCatching {
                                            error = null
                                            runWithVaultKey {
                                                val encrypted = item.filePath?.let(::File)?.takeIf { it.isFile }
                                                    ?: error(context.getString(R.string.read_media_failed))
                                                val expectedSize = item.sizeBytes.takeIf { it > 0L }
                                                val kind = when (item.mediaType) {
                                                    MediaType.AUDIO -> SavedMediaKind.AUDIO
                                                    MediaType.IMAGE, MediaType.STICKER -> SavedMediaKind.IMAGE
                                                    MediaType.VIDEO -> SavedMediaKind.VIDEO
                                                }
                                                withContext(Dispatchers.IO) {
                                                    val fallbackExt = defaultExtensionFor(item.mediaType)
                                                    val decryptedName = cleanVaultRestoredName(
                                                        encrypted.nameWithoutExtension,
                                                        fallbackBase = "restore_${item.id}",
                                                        fallbackExt = fallbackExt,
                                                    )
                                                    val temp = File(context.cacheDir, "vault_restore/$decryptedName").also { it.parentFile?.mkdirs() }
                                                    try {
                                                        VaultCrypto.decrypt(encrypted, temp, context, expectedPlainSize = expectedSize)
                                                        MediaStoreSaver.save(context, temp, kind, "vault_restore")
                                                    } finally {
                                                        temp.delete()
                                                    }
                                                }
                                                com.reelkit.app.ads.AdManager.maybeShowInterstitial(context)
                                                snackbarHostState.showSnackbar(context.getString(if (kind == SavedMediaKind.AUDIO) R.string.restored_to_music else R.string.restored_to_gallery))
                                            }
                                        }.onFailure { error = formatUserFacingError(context, it.message, it) }
                                    }
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    thumbCache.remove(item.id)
                                    withContext(Dispatchers.IO) {
                                        item.filePath?.let(::File)?.let { encrypted ->
                                            encrypted.delete()
                                            VaultThumbnails.thumbFileFor(context.filesDir, encrypted).delete()
                                        }
                                    }
                                    container.database.mediaDao().delete(item.id)
                                }
                            },
                        )
                    }
                    item(span = { GridItemSpan(2) }) {
                        OutlinedButton(
                            onClick = { thumbCache.clear(); unlocked = false; opened = null },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Rounded.Lock, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text(stringResource(R.string.lock_vault))
                        }
                    }
                }
            }
            error?.takeIf { unlocked }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(6.dp))
        }
        SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp))
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.vault_reset)) },
            text = { Text(stringResource(R.string.vault_reset_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false
                    opened = null
                    openingPreview = false
                    thumbCache.clear()
                    unlocked = false
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            wipeVaultStorageAndCaches(context.filesDir, context.cacheDir)
                            VaultCrypto.deleteAuthKey()
                        }
                        container.database.mediaDao().deleteVaultItems()
                        container.preferences.clearVaultAll()
                        thumbCache.clear(); unlocked = false
                        opened = null
                        pin = ""
                        setupPin = null
                        q1 = ""; q2 = ""; q3 = ""
                        error = null
                        stage = VaultAuthStage.PIN_ENTRY
                    }
                }) { Text(stringResource(R.string.vault_reset)) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun PinKeypadDigit(label: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 1.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            )
        }
    }
}

@Composable
private fun PinKeypadIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(ReelKitPalette.cardBorder, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SecurityQuestionsForm(
    title: String,
    subtitle: String,
    buttonLabel: String,
    q1: String,
    q2: String,
    q3: String,
    onQ1Change: (String) -> Unit,
    onQ2Change: (String) -> Unit,
    onQ3Change: (String) -> Unit,
    error: String?,
    onSubmit: () -> Unit,
    onCancel: (() -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StudioCard {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StudioCard {
            Text(stringResource(R.string.vault_recovery_q1), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = q1,
                onValueChange = onQ1Change,
                label = { Text(stringResource(R.string.vault_answer_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.vault_recovery_q2), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = q2,
                onValueChange = onQ2Change,
                label = { Text(stringResource(R.string.vault_answer_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.vault_recovery_q3), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = q3,
                onValueChange = onQ3Change,
                label = { Text(stringResource(R.string.vault_answer_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        StudioPrimaryButton(text = buttonLabel, onClick = onSubmit)
        if (onCancel != null) {
            TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.cancel))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun VaultGridCard(
    item: MediaItemEntity,
    thumbnail: ImageBitmap?,
    onPreview: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    val typeIcon = when (item.mediaType) {
        MediaType.VIDEO -> Icons.Rounded.PlayArrow
        MediaType.AUDIO -> Icons.Rounded.GraphicEq
        MediaType.IMAGE, MediaType.STICKER -> Icons.Rounded.Image
    }
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.92f).clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.primaryContainer).clickable(onClick = onPreview),
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = stringResource(R.string.vault_preview),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    typeIcon, stringResource(R.string.vault_preview),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(56.dp).align(Alignment.Center),
                )
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.65f),
                contentColor = Color.White,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(typeIcon, null, modifier = Modifier.size(16.dp))
                    Text(
                        android.text.format.Formatter.formatFileSize(LocalContext.current, item.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.title, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            IconButton(onClick = onRestore, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Restore, stringResource(R.string.vault_restore), modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = { confirm = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.delete), modifier = Modifier.size(20.dp))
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

internal fun cleanVaultRestoredName(
    encryptedNameWithoutExt: String,
    fallbackBase: String,
    fallbackExt: String,
): String {
    val noTimestamp = encryptedNameWithoutExt.replace(Regex("^\\d{10,}_"), "")
    val withoutItemId = noTimestamp.replaceFirst(Regex("^\\d+_(?=.+)"), "")
    val base = withoutItemId.ifBlank { fallbackBase }
    val ext = base.substringAfterLast('.', "")
    val hasValidExt = base.contains('.') && ext.matches(Regex("[A-Za-z0-9]{2,5}"))
    return if (hasValidExt) base else "$base.$fallbackExt"
}

private suspend fun importEncrypted(context: android.content.Context, container: AppContainer, uri: Uri) = withContext(Dispatchers.IO) {
    val sourceFile = uri.takeIf { it.scheme == "file" }?.path?.let(::File)
    if (sourceFile != null && !sourceFile.isFile) {
        throw VaultSourceMissingException(context.getString(R.string.read_media_failed))
    }
    val sourceSize = sourceFile?.length() ?: runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it >= 0L } else null
        }
    }.getOrNull() ?: runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull() ?: 0L
    if (StatFs(context.filesDir.absolutePath).availableBytes < sourceSize.coerceAtLeast(0L) + 8L * 1024 * 1024) {
        throw IllegalStateException(context.getString(R.string.media_no_space))
    }
    val name = sourceFile?.name ?: runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: "private_media"
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    val mediaType = when {
        mime?.startsWith("image/") == true -> MediaType.IMAGE
        mime?.startsWith("audio/") == true -> MediaType.AUDIO
        else -> MediaType.VIDEO
    }
    val hasExt = name.contains('.') && name.substringAfterLast('.').length in 2..5
    val fileNameWithExt = if (hasExt) name else "$name.${defaultExtensionFor(mediaType)}"
    val safeName = fileNameWithExt.replace(Regex("[^A-Za-z0-9._-]"), "_")
    var encrypted: File? = null
    try {
        encrypted = File(context.filesDir, "vault/${System.currentTimeMillis()}_$safeName.rkv").also {
            it.parentFile?.mkdirs()
            File(it.parentFile, ".nomedia").createNewFile()
        }
        val inputStream = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: java.io.FileNotFoundException) {
            throw VaultSourceMissingException(context.getString(R.string.read_media_failed), e)
        } catch (e: SecurityException) {
            throw VaultSourceMissingException(context.getString(R.string.read_media_failed), e)
        } ?: throw VaultSourceMissingException(context.getString(R.string.read_media_failed))
        val plainSize = inputStream.use { input ->
            VaultCrypto.encrypt(input, encrypted, context = context)
        }
        if (mediaType != MediaType.AUDIO) {
            VaultThumbnails.generateThumbnail(context, uri, encrypted, mediaType == MediaType.VIDEO)
        }
        container.database.mediaDao().upsert(
            MediaItemEntity(
                title = name.substringBeforeLast('.', name),
                uriString = Uri.fromFile(encrypted).toString(),
                filePath = encrypted.absolutePath,
                mediaType = mediaType,
                sourceTool = "vault",
                sizeBytes = plainSize,
                isInVault = true,
            ),
        )
    } catch (t: Throwable) {
        encrypted?.let { VaultThumbnails.thumbFileFor(context.filesDir, it).delete() }
        encrypted?.delete()
        throw t
    }
}
