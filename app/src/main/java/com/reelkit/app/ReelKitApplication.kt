package com.reelkit.app

import android.app.Application
import com.reelkit.app.di.AppContainer
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.VaultThumbnails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class ReelKitApplication : Application() {
    lateinit var container: AppContainer
        private set
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun containerOrNull(): AppContainer? = if (::container.isInitialized) container else null

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        com.reelkit.app.links.InstagramSessionStore.init(this)
        cleanupStaleCache()
    }

    private fun cleanupStaleCache() {
        appScope.launch {
            runCatching {
                val initializedContainer = containerOrNull() ?: return@runCatching
                val vaultDir = File(filesDir, "vault")
                val trackedPaths = initializedContainer.database.mediaDao().vaultFilePaths().toSet()
                if (vaultDir.isDirectory) {
                    VaultCrypto.sweepOrphanedVaultFiles(vaultDir, trackedPaths)
                }
                VaultThumbnails.sweepOrphanedThumbnails(File(filesDir, "vault_thumbs"), trackedPaths)
            }
            runCatching { File(cacheDir, "vault_play").deleteRecursively() }
            runCatching {
                cacheDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("vault_source_") || f.name.startsWith("vault_lib_") || f.name.endsWith(".part")) f.deleteRecursively()
                }
            }
            val shareCutoff = System.currentTimeMillis() - 60 * 60 * 1000L
            runCatching {
                File(cacheDir, "share").listFiles()?.forEach { f ->
                    if (f.lastModified() < shareCutoff) f.deleteRecursively()
                }
            }
            val outputCutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            listOf("downloads", "status_tmp", "vault_intake", "stickers_tmp", "voice_tmp", "studio_tmp").forEach { directory ->
                File(cacheDir, directory).listFiles()?.forEach { file ->
                    if (file.lastModified() < outputCutoff) file.deleteRecursively()
                }
            }
            runCatching {
                File(cacheDir, "shared_intake").listFiles()?.forEach { f ->
                    if (f.lastModified() < outputCutoff) f.deleteRecursively()
                }
            }
            runCatching {
                cacheDir.listFiles()?.forEach { f ->
                    val staleOutput = f.name.startsWith("reelkit_") ||
                        f.name.startsWith("voice_") ||
                        f.name.startsWith("merged_") ||
                        f.name.startsWith("audiogram_") ||
                        f.name.startsWith("sticker_")
                    if (staleOutput && f.lastModified() < outputCutoff) f.deleteRecursively()
                }
            }
        }
    }
}
