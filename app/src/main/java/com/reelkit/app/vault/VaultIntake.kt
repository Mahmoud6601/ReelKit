package com.reelkit.app.vault

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class VaultIntakeItem(
    val sourceUriOrPath: String,
    val deleteFilePathsAfterImport: List<String> = emptyList(),
    val sourceLibraryMediaId: Long? = null,
    val mediaStoreDeleteUri: String? = null,
)

@Serializable
data class VaultIntakeManifest(val items: List<VaultIntakeItem>)

class VaultSourceMissingException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

internal data class VaultIntakeResult(
    val importedCount: Int,
    val skippedMissingCount: Int,
    val lastSkippedMessage: String? = null,
)

internal fun parseVaultIntakeManifestItems(text: String): List<VaultIntakeItem>? {
    val trimmed = text.trimStart()
    if (trimmed.isEmpty()) return emptyList()
    if (trimmed.startsWith("{")) {
        return try {
            Json.decodeFromString<VaultIntakeManifest>(text).items
        } catch (_: kotlinx.serialization.SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val validLegacyUris = lines.all { it.startsWith("file:") || it.startsWith("content:") || it.startsWith("/") }
    return if (validLegacyUris) lines.map { VaultIntakeItem(it) } else null
}

internal fun writeManifestFileAtomically(target: File, items: List<VaultIntakeItem>) {
    val staged = File(target.parentFile, "${target.name}.tmp")
    try {
        staged.writeText(Json.encodeToString(VaultIntakeManifest(items)))
        try {
            java.nio.file.Files.move(staged.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            java.nio.file.Files.move(staged.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    } finally { staged.delete() }
}

@Synchronized
fun writeVaultIntakeManifest(context: Context, items: List<VaultIntakeItem>): File {
    val directory = File(context.cacheDir, "vault_intake").apply { mkdirs() }
    val paths = items.map { it.sourceUriOrPath }.toSet()
    // Reuse an existing pending batch, preserving its cleanup metadata.
    val matches = directory.listFiles { f -> f.isFile && f.extension == "rki" }.orEmpty().sortedBy { it.name }.filter { file ->
        val existing = runCatching { Json.decodeFromString<VaultIntakeManifest>(file.readText()).items }.getOrNull()
        existing != null && existing.map { it.sourceUriOrPath }.toSet() == paths
    }
    matches.firstOrNull()?.let { pending ->
        matches.drop(1).forEach { duplicate ->
            check(duplicate.delete()) { "Could not remove duplicate vault intake" }
        }
        return pending
    }
    return File(directory, "intake_${System.nanoTime()}.rki").apply {
        writeManifestFileAtomically(this, items)
    }
}

internal suspend fun consumeVaultIntake(
    imports: List<VaultIntakeItem>,
    batchFile: File?,
    importAndCleanup: suspend (VaultIntakeItem) -> Unit,
): VaultIntakeResult {
    val remaining = imports.toMutableList()
    var importedCount = 0
    var skippedMissingCount = 0
    var lastSkippedMessage: String? = null
    try {
        for (entry in imports) {
            try {
                importAndCleanup(entry)
                remaining.removeAt(0)
                importedCount++
            } catch (e: VaultSourceMissingException) {
                remaining.removeAt(0)
                skippedMissingCount++
                lastSkippedMessage = e.message
            }
        }
    } finally {
        if (batchFile != null) {
            // Synchronous persistence also runs when the importing coroutine is cancelled.
            if (remaining.isEmpty()) {
                check(!batchFile.exists() || batchFile.delete()) { "Could not remove completed vault intake" }
            } else {
                writeManifestFileAtomically(batchFile, remaining)
            }
        }
    }
    return VaultIntakeResult(importedCount, skippedMissingCount, lastSkippedMessage)
}
