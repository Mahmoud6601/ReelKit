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

fun writeVaultIntakeManifest(context: Context, items: List<VaultIntakeItem>): File =
    File(context.cacheDir, "vault_intake/intake_${System.nanoTime()}.rki").apply {
        parentFile?.mkdirs()
        writeText(Json.encodeToString(VaultIntakeManifest(items)))
    }
