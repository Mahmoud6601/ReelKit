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
        writeText(Json.encodeToString(VaultIntakeManifest(items)))
    }
}

internal suspend fun consumeVaultIntake(
    imports: List<VaultIntakeItem>,
    batchFile: File?,
    importAndCleanup: suspend (VaultIntakeItem) -> Unit,
) {
    val remaining = imports.toMutableList()
    try {
        for (entry in imports) {
            importAndCleanup(entry)
            remaining.removeAt(0)
        }
    } finally {
        if (batchFile != null) {
            // Synchronous persistence also runs when the importing coroutine is cancelled.
            if (remaining.isEmpty()) {
                check(!batchFile.exists() || batchFile.delete()) { "Could not remove completed vault intake" }
            } else {
                val staged = File(batchFile.parentFile, "${batchFile.name}.tmp")
                try {
                    staged.writeText(Json.encodeToString(VaultIntakeManifest(remaining)))
                    try {
                        java.nio.file.Files.move(staged.toPath(), batchFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        java.nio.file.Files.move(staged.toPath(), batchFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally { staged.delete() }
            }
        }
    }
}
