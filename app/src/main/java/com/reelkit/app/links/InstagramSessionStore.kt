package com.reelkit.app.links

import android.content.Context
import android.webkit.CookieManager
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.moveFileAtomically
import java.io.File
import javax.crypto.SecretKey

/**
 * Encrypts and persists validated Instagram session cookies under filesDir/auth/ig_session.enc
 * so WebView cookie cleanup or app restarts never discard an active login session.
 */
object InstagramSessionStore {
    private val storeLock = Any()

    @Volatile
    private var appFilesDir: File? = null

    @Volatile
    private var cachedSession: String? = null

    private const val RELATIVE_PATH = "auth/ig_session.enc"

    fun init(context: Context) {
        val baseDir = context.applicationContext.filesDir
        synchronized(storeLock) {
            appFilesDir = baseDir
        }
        val saved = runCatching { read() }.getOrNull()
        if (!saved.isNullOrBlank()) {
            seedWebViewCookies(saved)
        }
    }

    internal fun save(
        cookies: String,
        filesDirOverride: File? = null,
        keyProvider: () -> SecretKey = { VaultCrypto.prefsKey() },
    ): Boolean {
        val normalized = cookies.trim()
        if (!ProfileMediaExtractor.hasValidInstagramSessionCookie(normalized)) return false
        val useAppCache = filesDirOverride == null
        synchronized(storeLock) {
            val baseDir = filesDirOverride ?: appFilesDir
            if (baseDir != null) {
                val tmp = File(baseDir, "$RELATIVE_PATH.tmp")
                val persisted = runCatching {
                    val target = File(baseDir, RELATIVE_PATH)
                    val parent = target.parentFile
                    if (parent != null) {
                        if (parent.isFile) error("Auth directory path is a file")
                        parent.mkdirs()
                        File(parent, ".nomedia").apply { if (!exists()) createNewFile() }
                    }
                    val encrypted = VaultCrypto.encryptString(normalized, keyProvider())
                    tmp.writeText(encrypted, Charsets.UTF_8)
                    moveFileAtomically(tmp, target)
                }.isSuccess
                if (!persisted) {
                    runCatching { tmp.delete() }
                    return false
                }
            }
            if (useAppCache) {
                cachedSession = normalized
            }
        }
        if (useAppCache) {
            seedWebViewCookies(normalized)
        }
        return true
    }

    internal fun read(
        filesDirOverride: File? = null,
        keyProvider: () -> SecretKey = { VaultCrypto.prefsKey() },
    ): String? {
        val useAppCache = filesDirOverride == null
        synchronized(storeLock) {
            if (useAppCache) {
                cachedSession?.takeIf { ProfileMediaExtractor.hasValidInstagramSessionCookie(it) }?.let { return it }
            }
            val baseDir = filesDirOverride ?: appFilesDir ?: return null
            val file = File(baseDir, RELATIVE_PATH)
            if (!file.isFile) return null
            val decrypted = runCatching {
                val stored = file.readText(Charsets.UTF_8).trim()
                VaultCrypto.decryptString(stored, keyProvider())
            }.getOrNull()?.trim()
            if (decrypted.isNullOrBlank() || !ProfileMediaExtractor.hasValidInstagramSessionCookie(decrypted)) {
                runCatching { file.delete() }
                if (useAppCache) cachedSession = null
                return null
            }
            if (useAppCache) {
                cachedSession = decrypted
            }
            return decrypted
        }
    }

    internal fun clear(filesDirOverride: File? = null) {
        val useAppCache = filesDirOverride == null
        synchronized(storeLock) {
            if (useAppCache) {
                cachedSession = null
            }
            val baseDir = filesDirOverride ?: appFilesDir ?: return
            runCatching { File(baseDir, RELATIVE_PATH).delete() }
            runCatching { File(baseDir, "$RELATIVE_PATH.tmp").delete() }
        }
    }

    private fun seedWebViewCookies(cookies: String) {
        runCatching {
            val cm = CookieManager.getInstance()
            val existing = ProfileMediaExtractor.readRawWebViewInstagramCookies()
            if (existing.isNullOrBlank()) {
                buildInstagramRestoredCookieStrings(cookies).forEach { line ->
                    runCatching { cm.setCookie("https://www.instagram.com/", line) }
                }
                runCatching { cm.flush() }
            }
        }
    }
}
