package com.reelkit.app.whatsapp.status

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.reelkit.app.data.prefs.UserPreferencesRepository
import com.reelkit.app.data.prefs.UserPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.io.File

sealed interface StatusListing {
    data class Ready(val images: List<Uri>, val videos: List<Uri>) : StatusListing
    data object PermissionRequired : StatusListing
    data object Empty : StatusListing
}

enum class StatusSource { WHATSAPP, BUSINESS, CUSTOM }

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
private val VIDEO_EXTENSIONS = setOf("mp4", "3gp", "mkv", "webm")

internal fun listLegacyStatusDirectories(candidateDirs: List<File>): StatusListing {
    var foundReadableStatusDir = false
    for (directory in candidateDirs) {
        if (!directory.isDirectory) continue
        val rawFiles = directory.listFiles() ?: continue
        foundReadableStatusDir = true
        val images = mutableListOf<Uri>()
        val videos = mutableListOf<Uri>()
        rawFiles.filter { it.isFile && !it.name.equals(".nomedia", ignoreCase = true) }.forEach { file ->
            when (file.extension.lowercase()) {
                in IMAGE_EXTENSIONS -> images += Uri.fromFile(file)
                in VIDEO_EXTENSIONS -> videos += Uri.fromFile(file)
            }
        }
        if (images.isNotEmpty() || videos.isNotEmpty()) return StatusListing.Ready(images, videos)
    }
    return if (foundReadableStatusDir) StatusListing.Empty else StatusListing.PermissionRequired
}

class WhatsAppStatusRepository internal constructor(
    private val context: Context,
    private val prefs: UserPreferencesRepository,
    private val takePersistablePermission: (Uri) -> Unit = { uri ->
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    },
    private val releasePersistablePermission: (Uri) -> Unit = { uri ->
        context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    },
    private val treeListingProvider: ((String) -> List<DocumentFile>)? = null,
) {
    constructor(context: Context, prefs: UserPreferencesRepository) : this(
        context = context,
        prefs = prefs,
        takePersistablePermission = { uri ->
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        releasePersistablePermission = { uri ->
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        treeListingProvider = null,
    )

    private fun UserPreferences.savedTree(source: StatusSource): String? = when (source) {
        StatusSource.WHATSAPP -> whatsappTreeUri
        StatusSource.BUSINESS -> whatsappBusinessTreeUri
        StatusSource.CUSTOM -> customStatusTreeUri
    }

    private fun UserPreferences.otherSavedTrees(source: StatusSource): List<String> =
        StatusSource.entries.filter { it != source }.mapNotNull { savedTree(it) }

    fun pickerIntent(source: StatusSource): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        val initial = when (source) {
            StatusSource.WHATSAPP -> "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Fcom.whatsapp%2FWhatsApp%2FMedia%2F.Statuses".toUri()
            StatusSource.BUSINESS -> "content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Fcom.whatsapp.w4b%2FWhatsApp%20Business%2FMedia%2F.Statuses".toUri()
            StatusSource.CUSTOM -> null
        }
        if (initial != null) putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    suspend fun acceptTree(source: StatusSource, uri: Uri) {
        val preferences = prefs.preferences.first()
        val oldSaved = preferences.savedTree(source)
        val otherSaved = preferences.otherSavedTrees(source)
        takePersistablePermission(uri)
        when (source) {
            StatusSource.WHATSAPP -> prefs.setWhatsAppTree(uri.toString())
            StatusSource.BUSINESS -> prefs.setWhatsAppBusinessTree(uri.toString())
            StatusSource.CUSTOM -> prefs.setCustomStatusTree(uri.toString())
        }
        if (!oldSaved.isNullOrBlank() && oldSaved != uri.toString() && oldSaved !in otherSaved) {
            runCatching { releasePersistablePermission(oldSaved.toUri()) }
        }
    }

    suspend fun hasSavedTree(source: StatusSource): Boolean {
        val preferences = prefs.preferences.first()
        val saved = when (source) {
            StatusSource.WHATSAPP -> preferences.whatsappTreeUri
            StatusSource.BUSINESS -> preferences.whatsappBusinessTreeUri
            StatusSource.CUSTOM -> preferences.customStatusTreeUri
        }
        return !saved.isNullOrBlank()
    }

    suspend fun list(source: StatusSource): StatusListing {
        val preferences = prefs.preferences.first()
        val saved = when (source) {
            StatusSource.WHATSAPP -> preferences.whatsappTreeUri
            StatusSource.BUSINESS -> preferences.whatsappBusinessTreeUri
            StatusSource.CUSTOM -> preferences.customStatusTreeUri
        }
        if (saved != null) {
            try {
                val listed = treeListingProvider?.invoke(saved) ?: run {
                    val root = DocumentFile.fromTreeUri(context, saved.toUri())
                        ?: throw IllegalStateException("Status tree unavailable")
                    resolveStatusRoot(root).listFiles().toList()
                }
                val children = listed.filter { it.isFile && !it.name.orEmpty().equals(".nomedia", true) }
                val images = mutableListOf<Uri>()
                val videos = mutableListOf<Uri>()
                children.forEach { child ->
                    val ext = child.name.orEmpty().substringAfterLast('.', "").lowercase()
                    val mime = child.type.orEmpty()
                    when {
                        mime.startsWith("image/") || (!mime.startsWith("video/") && ext in IMAGE_EXTENSIONS) -> images += child.uri
                        mime.startsWith("video/") || ext in VIDEO_EXTENSIONS -> videos += child.uri
                    }
                }
                return if (images.isEmpty() && videos.isEmpty()) StatusListing.Empty else StatusListing.Ready(images, videos)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (saved !in preferences.otherSavedTrees(source)) {
                    runCatching { releasePersistablePermission(saved.toUri()) }
                }
                when (source) {
                    StatusSource.WHATSAPP -> prefs.setWhatsAppTree(null)
                    StatusSource.BUSINESS -> prefs.setWhatsAppBusinessTree(null)
                    StatusSource.CUSTOM -> prefs.setCustomStatusTree(null)
                }
                return StatusListing.PermissionRequired
            }
        }
        if (Build.VERSION.SDK_INT <= 29 && source != StatusSource.CUSTOM) {
            val candidates = when (source) {
                StatusSource.WHATSAPP -> listOf(
                    "WhatsApp/Media/.Statuses",
                    "Android/media/com.whatsapp/WhatsApp/Media/.Statuses",
                )
                StatusSource.BUSINESS -> listOf(
                    "WhatsApp Business/Media/.Statuses",
                    "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",
                )
                StatusSource.CUSTOM -> emptyList()
            }
            @Suppress("DEPRECATION")
            val extRoot = Environment.getExternalStorageDirectory()
            return listLegacyStatusDirectories(candidates.map { File(extRoot, it) })
        }
        return StatusListing.PermissionRequired
    }

    internal fun findNestedChildCaseInsensitive(dir: DocumentFile, name: String): DocumentFile? =
        dir.listFiles().firstOrNull { it.isDirectory && it.name.equals(name, ignoreCase = true) }

    private fun resolveStatusRoot(treeRoot: DocumentFile): DocumentFile {
        if (treeRoot.name.equals(".Statuses", ignoreCase = true)) return treeRoot
        return resolveNestedStatusRoot(treeRoot) { dir, name -> findNestedChildCaseInsensitive(dir, name) }
    }
}

internal fun <T> resolveNestedStatusRoot(root: T, child: (T, String) -> T?): T {
    val paths = listOf(
        listOf(".Statuses"), listOf("Media", ".Statuses"),
        listOf("WhatsApp", "Media", ".Statuses"), listOf("WhatsApp Business", "Media", ".Statuses"),
        listOf("com.whatsapp", "WhatsApp", "Media", ".Statuses"),
        listOf("com.whatsapp.w4b", "WhatsApp Business", "Media", ".Statuses"),
    )
    for (path in paths) {
        var current: T? = root
        for (name in path) current = current?.let { child(it, name) }
        if (current != null) return current
    }
    return root
}
