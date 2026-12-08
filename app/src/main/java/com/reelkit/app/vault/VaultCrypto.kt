package com.reelkit.app.vault

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.UserNotAuthenticatedException
import android.util.Log
import com.reelkit.app.data.prefs.UserPreferencesRepository
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VaultKeyInvalidatedException(cause: Throwable? = null) :
    java.security.GeneralSecurityException("Vault authentication key was permanently invalidated", cause)

internal fun moveFileAtomically(source: File, target: File) {
    try {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (_: UnsupportedOperationException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

object VaultCrypto {
    private const val ALIAS = "reelkit_vault_master_key"
    private const val AUTH_ALIAS = "reelkit_vault_master_key_auth"
    private const val PREFS_ALIAS = "reelkit_vault_prefs_key"
    const val CHUNK_SIZE = 64 * 1024
    private const val TAG_BITS = 128
    private const val AUTH_VALIDITY_SECONDS = 900
    private const val ENC_STRING_PREFIX = "enc1:"
    private val MAGIC_V1 = byteArrayOf(0x52, 0x4b, 0x56, 0x31) // RKV1
    private val MAGIC_V2 = byteArrayOf(0x52, 0x4b, 0x56, 0x32) // RKV2

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun isDeviceSecure(context: Context): Boolean =
        runCatching { context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true }.getOrDefault(false)

    private fun existingKey(alias: String): SecretKey? =
        runCatching { keyStore().getKey(alias, null) as? SecretKey }.getOrNull()

    private fun legacyMasterKey(): SecretKey {
        existingKey(ALIAS)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun authBoundMasterKey(): SecretKey {
        existingKey(AUTH_ALIAS)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val builder = KeyGenParameterSpec.Builder(
            AUTH_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(false)
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setUserAuthenticationParameters(
                AUTH_VALIDITY_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(AUTH_VALIDITY_SECONDS)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    /** Deletes the auth-bound Keystore entry during an explicit user-triggered Vault reset. */
    fun deleteAuthKey() {
        runCatching { keyStore().deleteEntry(AUTH_ALIAS) }
            .onFailure { t -> runCatching { Log.w("VaultCrypto", "Failed to delete vault auth key", t) } }
    }

    internal fun resolveSecureEncryptKey(
        isMarkerSet: () -> Boolean,
        setMarker: () -> Unit,
        getAuthKey: () -> SecretKey,
        probeAuthKey: (SecretKey) -> Unit,
        isUserAuthRequired: (Throwable) -> Boolean = { findUserNotAuthenticated(it) != null },
        isInvalidated: (Throwable) -> Boolean = { isKeyInvalidated(it) },
    ): SecretKey {
        if (isMarkerSet()) {
            throw VaultKeyInvalidatedException()
        }
        val auth = try {
            getAuthKey()
        } catch (t: Throwable) {
            if (isUserAuthRequired(t)) throw (findUserNotAuthenticated(t) ?: t)
            if (isInvalidated(t)) {
                setMarker()
                throw VaultKeyInvalidatedException(t)
            }
            runCatching { Log.w("VaultCrypto", "Failed to acquire auth-bound vault key on secure device", t) }
            throw t
        }
        return try {
            probeAuthKey(auth)
            auth
        } catch (t: Throwable) {
            if (isUserAuthRequired(t)) throw (findUserNotAuthenticated(t) ?: t)
            if (isInvalidated(t)) {
                setMarker()
                throw VaultKeyInvalidatedException(t)
            }
            runCatching { Log.w("VaultCrypto", "Auth-bound vault key probe failed on secure device", t) }
            throw t
        }
    }

    private fun masterKeyForEncrypt(context: Context? = null): SecretKey {
        if (context != null && isDeviceSecure(context)) {
            return resolveSecureEncryptKey(
                isMarkerSet = { UserPreferencesRepository.isVaultAuthKeyInvalidatedBlocking(context) },
                setMarker = { UserPreferencesRepository.markVaultAuthKeyInvalidatedBlocking(context) },
                getAuthKey = { authBoundMasterKey() },
                probeAuthKey = { key -> Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, key) },
            )
        }
        return legacyMasterKey()
    }

    fun prefsKey(): SecretKey {
        existingKey(PREFS_ALIAS)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                PREFS_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    fun encryptString(plain: String, key: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == 12) { "Unexpected IV length" }
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteBuffer.allocate(iv.size + ciphertext.size).put(iv).put(ciphertext).array()
        return ENC_STRING_PREFIX + Base64.getEncoder().encodeToString(packed)
    }

    fun decryptString(stored: String, key: SecretKey): String {
        if (!stored.startsWith(ENC_STRING_PREFIX)) return stored
        val raw = Base64.getDecoder().decode(stored.removePrefix(ENC_STRING_PREFIX))
        require(raw.size > 12 + 16) { "Corrupt encrypted preference" }
        val iv = raw.copyOfRange(0, 12)
        val ciphertext = raw.copyOfRange(12, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
    }

    fun isEncryptedString(value: String?): Boolean = value?.startsWith(ENC_STRING_PREFIX) == true

    fun encrypt(input: File, output: File, context: Context? = null) = encrypt(input, output, masterKeyForEncrypt(context))

    fun encrypt(input: InputStream, output: File, key: SecretKey? = null, context: Context? = null): Long {
        val resolvedKey = key ?: masterKeyForEncrypt(context)
        var totalRead = 0L
        val counting = object : InputStream() {
            override fun read(): Int {
                val b = input.read()
                if (b >= 0) totalRead++
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = input.read(b, off, len)
                if (n > 0) totalRead += n
                return n
            }

            override fun close() = input.close()
        }
        try {
            output.parentFile?.mkdirs()
            output.outputStream().use { encrypt(counting, it, resolvedKey) }
            return totalRead
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
    }

    fun encrypt(input: File, output: File, key: SecretKey) {
        try {
            input.inputStream().use { source -> output.outputStream().use { encrypt(source, it, key) } }
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
    }

    fun isKeyInvalidated(t: Throwable): Boolean {
        var cur: Throwable? = t
        var hops = 0
        while (cur != null && hops < 8) {
            if (cur is VaultKeyInvalidatedException || cur is KeyPermanentlyInvalidatedException) return true
            cur = cur.cause
            hops++
        }
        return false
    }

    private fun findUserNotAuthenticated(t: Throwable): UserNotAuthenticatedException? {
        var cur: Throwable? = t
        var hops = 0
        while (cur != null && hops < 8) {
            if (cur is UserNotAuthenticatedException) return cur
            cur = cur.cause
            hops++
        }
        return null
    }

    internal data class DecryptCandidate(val key: SecretKey, val isAuthBound: Boolean)

    internal fun decryptWithCandidates(
        candidates: List<DecryptCandidate>,
        isMarkerSet: () -> Boolean,
        setMarker: () -> Unit,
        attemptDecrypt: (DecryptCandidate) -> Unit,
        isUserAuthRequired: (Throwable) -> Boolean = { findUserNotAuthenticated(it) != null },
        isInvalidated: (Throwable) -> Boolean = { isKeyInvalidated(it) },
    ): DecryptCandidate {
        var lastError: Throwable? = null
        var invalidatedError: Throwable? = null
        for (candidate in candidates) {
            try {
                attemptDecrypt(candidate)
                return candidate
            } catch (t: Throwable) {
                if (isUserAuthRequired(t)) throw (findUserNotAuthenticated(t) ?: t)
                if (candidate.isAuthBound && isInvalidated(t)) {
                    invalidatedError = t
                    setMarker()
                } else {
                    lastError = t
                }
            }
        }
        if (invalidatedError != null || isMarkerSet()) {
            throw VaultKeyInvalidatedException(invalidatedError ?: lastError)
        }
        throw lastError ?: AEADBadTagException("Unable to decrypt vault item")
    }

    fun decrypt(
        input: File,
        output: File,
        context: Context? = null,
        expectedPlainSize: Long? = null,
    ) {
        val deviceSecure = context != null && isDeviceSecure(context)
        val authKey = existingKey(AUTH_ALIAS)
        val legacyKey = existingKey(ALIAS)
        val candidates = buildList {
            if (authKey != null) add(DecryptCandidate(authKey, isAuthBound = true))
            if (legacyKey != null) add(DecryptCandidate(legacyKey, isAuthBound = false))
        }.ifEmpty { listOf(DecryptCandidate(legacyMasterKey(), isAuthBound = false)) }

        val isMarkerSet: () -> Boolean = {
            context != null && UserPreferencesRepository.isVaultAuthKeyInvalidatedBlocking(context)
        }
        val setMarker: () -> Unit = {
            if (context != null) UserPreferencesRepository.markVaultAuthKeyInvalidatedBlocking(context)
        }

        val winner = decryptWithCandidates(
            candidates = candidates,
            isMarkerSet = isMarkerSet,
            setMarker = setMarker,
            attemptDecrypt = { candidate ->
                decryptAndUpgradeV1(input, output, candidate.key, expectedPlainSize)
            },
        )
        // If decrypted under legacy key on a secure device (and auth key is not invalidated),
        // transparently migrate file to auth-bound key as V2.
        if (!winner.isAuthBound && deviceSecure && !isMarkerSet()) {
            val targetAuthKey = authKey ?: runCatching { authBoundMasterKey() }.getOrNull()
            if (targetAuthKey != null) {
                reencryptAtomically(output, input, targetAuthKey)
            }
        }
    }

    fun decrypt(input: File, output: File, key: SecretKey) {
        try {
            input.inputStream().use { source -> output.outputStream().use { decrypt(source, it, key) } }
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
    }

    /** Decrypts into a caller-owned RAM buffer; reset between key candidates prevents mixed data. */
    fun decrypt(input: File, output: ByteArrayOutputStream, context: Context) {
        val candidates = buildList {
            existingKey(AUTH_ALIAS)?.let { add(DecryptCandidate(it, isAuthBound = true)) }
            existingKey(ALIAS)?.let { add(DecryptCandidate(it, isAuthBound = false)) }
        }.ifEmpty { listOf(DecryptCandidate(legacyMasterKey(), isAuthBound = false)) }
        try {
            decryptWithCandidates(
                candidates = candidates,
                isMarkerSet = { UserPreferencesRepository.isVaultAuthKeyInvalidatedBlocking(context) },
                setMarker = { UserPreferencesRepository.markVaultAuthKeyInvalidatedBlocking(context) },
                attemptDecrypt = { candidate ->
                    output.reset()
                    input.inputStream().use { decrypt(it, output, candidate.key) }
                },
            )
        } catch (t: Throwable) {
            output.reset()
            throw t
        }
    }

    /**
     * Decrypts [encryptedFile] to [output] and, when the stored format is V1, upgrades [encryptedFile]
     * in-place to V2 atomically. Returns true if the file was upgraded from V1.
     */
    fun decryptAndUpgradeV1(
        encryptedFile: File,
        output: File,
        key: SecretKey,
        expectedPlainSize: Long? = null,
    ): Boolean {
        val header = ByteArray(4)
        encryptedFile.inputStream().use { ins ->
            val read = ins.read(header)
            if (read < 4) throw AEADBadTagException("Truncated vault file")
        }
        val wasV1 = header.contentEquals(MAGIC_V1)
        decrypt(encryptedFile, output, key)
        if (expectedPlainSize != null && expectedPlainSize > 0L) {
            if (output.length() != expectedPlainSize) {
                output.delete()
                throw AEADBadTagException("Truncated vault file")
            }
        }
        // When expectedPlainSize is null or <= 0 (legacy rows with unknown plaintext size),
        // V1 chunk-boundary truncation is cryptographically undetectable from the file alone;
        // preserve current behavior without requiring a DB migration.
        if (wasV1) {
            reencryptAtomically(output, encryptedFile, key)
        }
        return wasV1
    }

    private fun reencryptAtomically(plainFile: File, targetEncrypted: File, key: SecretKey) {
        val tmp = File(targetEncrypted.parentFile, "${targetEncrypted.name}.v2tmp")
        try {
            encrypt(plainFile, tmp, key)
            moveFileAtomically(tmp, targetEncrypted)
        } catch (t: Throwable) {
            runCatching { Log.w("VaultCrypto", "Vault background upgrade failed; keeping original encrypted file", t) }
        } finally {
            tmp.delete()
        }
    }

    fun sweepOrphanedVaultFiles(
        vaultDir: File,
        trackedPaths: Set<String>,
        minAgeMs: Long = 10 * 60_000L,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        require(minAgeMs >= 0L)
        if (!vaultDir.isDirectory || Files.isSymbolicLink(vaultDir.toPath())) return 0
        val root = runCatching { vaultDir.canonicalFile }.getOrNull() ?: return 0
        // If a tracked path cannot be resolved, leave every file intact rather than risk data loss.
        val tracked = runCatching { trackedPaths.map { File(it).canonicalPath }.toSet() }.getOrNull() ?: return 0
        var removed = 0
        root.listFiles()?.forEach { file ->
            runCatching {
                if (file.extension !in setOf("rkv", "v2tmp")) return@runCatching
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return@runCatching
                if (file.canonicalFile.parentFile != root || file.canonicalPath in tracked) return@runCatching
                val modified = file.lastModified()
                if (modified <= nowMs && nowMs - modified >= minAgeMs && file.delete()) removed++
            }
        }
        return removed
    }

    fun encrypt(input: InputStream, output: OutputStream, key: SecretKey) {
        val data = DataOutputStream(BufferedOutputStream(output))
        data.write(MAGIC_V2)
        data.writeInt(CHUNK_SIZE)
        val bufferedInput = BufferedInputStream(input)
        val buffer = ByteArray(CHUNK_SIZE)
        var index = 0L
        while (true) {
            var count = 0
            while (count < buffer.size) {
                val n = bufferedInput.read(buffer, count, buffer.size - count)
                if (n < 0) break
                count += n
            }
            if (count == 0 && index > 0) break
            bufferedInput.mark(1)
            val hasMore = count == CHUNK_SIZE && bufferedInput.read() >= 0
            if (hasMore) bufferedInput.reset()
            val isLast = !hasMore
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            require(iv.size == 12) { "Unexpected IV length" }
            cipher.updateAAD(aadV2(index, count, isLast))
            val encrypted = cipher.doFinal(buffer, 0, count)
            data.writeByte(iv.size)
            data.write(iv)
            data.writeByte(if (isLast) 1 else 0)
            data.writeInt(encrypted.size)
            data.write(encrypted)
            index++
            if (isLast) break
        }
        data.flush()
    }

    fun decrypt(input: InputStream, output: OutputStream, key: SecretKey) {
        val data = DataInputStream(BufferedInputStream(input))
        val magic = ByteArray(4)
        try {
            data.readFully(magic)
            val isV2 = when {
                magic.contentEquals(MAGIC_V2) -> true
                magic.contentEquals(MAGIC_V1) -> false
                else -> throw IllegalArgumentException("Invalid vault file")
            }
            require(data.readInt() == CHUNK_SIZE) { "Unsupported vault format" }
            var index = 0L
            var lastChunkSeen = false
            val sink = BufferedOutputStream(output)
            while (true) {
                val ivLength = data.read()
                if (ivLength < 0) break
                if (isV2 && lastChunkSeen) throw AEADBadTagException("Unexpected trailing data after final chunk")
                require(ivLength == 12) { "Invalid IV" }
                val iv = ByteArray(ivLength)
                data.readFully(iv)
                val isLast = if (isV2) {
                    val flag = data.read()
                    require(flag == 0 || flag == 1) { "Invalid chunk finality marker" }
                    flag == 1
                } else false
                val cipherSize = data.readInt()
                val plainSize = cipherSize - 16
                require(plainSize in 0..CHUNK_SIZE && cipherSize == plainSize + 16) { "Invalid chunk" }
                val encrypted = ByteArray(cipherSize)
                data.readFully(encrypted)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(if (isV2) aadV2(index, plainSize, isLast) else aadV1(index, plainSize))
                sink.write(cipher.doFinal(encrypted))
                index++
                if (isLast) lastChunkSeen = true
            }
            if ((isV2 && !lastChunkSeen) || (!isV2 && index == 0L)) {
                throw AEADBadTagException("Truncated vault file")
            }
            sink.flush()
        } catch (_: EOFException) {
            throw AEADBadTagException("Truncated vault file")
        }
    }

    private fun aadV1(index: Long, size: Int) =
        ByteBuffer.allocate(12).putLong(index).putInt(size).array()

    private fun aadV2(index: Long, size: Int, isLast: Boolean) =
        ByteBuffer.allocate(13).putLong(index).putInt(size).put(if (isLast) 1.toByte() else 0.toByte()).array()
}
