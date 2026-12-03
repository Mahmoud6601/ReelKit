package com.reelkit.app.whatsapp.status

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.reelkit.app.data.prefs.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import java.io.File

sealed interface StatusListing {
    data class Ready(val images: List<Uri>, val videos: List<Uri>) : StatusListing
    data object PermissionRequired : StatusListing
    data object Empty : StatusListing
}

enum class StatusSource { WHATSAPP, BUSINESS, CUSTOM }

class WhatsAppStatusRepository(private val context: Context, private val prefs: UserPreferencesRepository) {
    fun pickerIntent(source: StatusSource): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        val initial = when (source) {
            StatusSource.WHATSAPP -> Uri.parse("content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Fcom.whatsapp%2FWhatsApp%2FMedia%2F.Statuses")
            StatusSource.BUSINESS -> Uri.parse("content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Fcom.whatsapp.w4b%2FWhatsApp%20Business%2FMedia%2F.Statuses")
            StatusSource.CUSTOM -> null
        }
        if (initial != null) putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    suspend fun acceptTree(source: StatusSource, uri: Uri) {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        when (source) {
            StatusSource.WHATSAPP -> prefs.setWhatsAppTree(uri.toString())
            StatusSource.BUSINESS -> prefs.setWhatsAppBusinessTree(uri.toString())
            StatusSource.CUSTOM -> prefs.setCustomStatusTree(uri.toString())
        }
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
                val root = DocumentFile.fromTreeUri(context, Uri.parse(saved)) ?: return StatusListing.PermissionRequired
                val children = root.listFiles().filter { it.isFile && !it.name.orEmpty().equals(".nomedia", true) }
                val images = children.filter {
                    it.type?.startsWith("image/") == true ||
                        it.name.orEmpty().substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp")
                }.map { it.uri }
                val videos = children.filter {
                    it.type?.startsWith("video/") == true ||
                        it.name.orEmpty().substringAfterLast('.', "").lowercase() in setOf("mp4", "3gp", "mkv", "webm")
                }.map { it.uri }
                return if (images.isEmpty() && videos.isEmpty()) StatusListing.Empty else StatusListing.Ready(images, videos)
            } catch (_: SecurityException) {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        Uri.parse(saved),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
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
            for (path in candidates) {
                val directory = File(extRoot, path)
                val files = directory.listFiles()?.filter { it.isFile && it.name != ".nomedia" } ?: continue
                val images = files.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }.map { Uri.fromFile(it) }
                val videos = files.filter { it.extension.lowercase() in setOf("mp4", "3gp", "mkv", "webm") }.map { Uri.fromFile(it) }
                if (images.isNotEmpty() || videos.isNotEmpty()) return StatusListing.Ready(images, videos)
            }
        }
        return StatusListing.PermissionRequired
    }
}
