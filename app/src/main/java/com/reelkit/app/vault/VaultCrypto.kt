package com.reelkit.app.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object VaultCrypto {
    private const val ALIAS = "reelkit_vault_master_key"
    const val CHUNK_SIZE = 64 * 1024
    private const val TAG_BITS = 128
    private fun masterKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return generator.generateKey()
    }
    fun encrypt(input: File, output: File) = encrypt(input, output, masterKey())
    fun encrypt(input: File, output: File, key: SecretKey) { try { input.inputStream().use { source -> output.outputStream().use { encrypt(source, it, key) } } } catch (t: Throwable) { output.delete(); throw t } }
    fun decrypt(input: File, output: File) = decrypt(input, output, masterKey())
    fun decrypt(input: File, output: File, key: SecretKey) { try { input.inputStream().use { source -> output.outputStream().use { decrypt(source, it, key) } } } catch (t: Throwable) { output.delete(); throw t } }
    fun encrypt(input: InputStream, output: OutputStream, key: SecretKey) {
        val data = DataOutputStream(BufferedOutputStream(output)); data.write(byteArrayOf(0x52,0x4b,0x56,0x31)); data.writeInt(CHUNK_SIZE)
        val buffer = ByteArray(CHUNK_SIZE); var index = 0L
        while (true) {
            var count = 0; while (count < buffer.size) { val n = input.read(buffer, count, buffer.size - count); if (n < 0) break; count += n }
            if (count == 0 && index > 0) break
            val iv = ByteArray(12).also(java.security.SecureRandom()::nextBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv)); cipher.updateAAD(aad(index, count))
            val encrypted = cipher.doFinal(buffer, 0, count)
            data.writeByte(iv.size); data.write(iv); data.writeInt(encrypted.size); data.write(encrypted); index++
            if (count == 0 || count < CHUNK_SIZE) break
        }
        data.flush()
    }
    fun decrypt(input: InputStream, output: OutputStream, key: SecretKey) {
        val data = DataInputStream(BufferedInputStream(input)); val magic = ByteArray(4); data.readFully(magic)
        require(magic.contentEquals(byteArrayOf(0x52,0x4b,0x56,0x31))) { "Invalid vault file" }
        require(data.readInt() == CHUNK_SIZE) { "Unsupported vault format" }
        var index = 0L; val sink = BufferedOutputStream(output)
        while (true) {
            val ivLength = data.read(); if (ivLength < 0) break
            require(ivLength == 12) { "Invalid IV" }
            val iv = ByteArray(ivLength); data.readFully(iv); val cipherSize = data.readInt(); val plainSize = cipherSize - 16
            require(plainSize in 0..CHUNK_SIZE && cipherSize == plainSize + 16) { "Invalid chunk" }
            val encrypted = ByteArray(cipherSize); data.readFully(encrypted)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv)); cipher.updateAAD(aad(index, plainSize))
            sink.write(cipher.doFinal(encrypted)); index++
        }
        sink.flush()
    }
    private fun aad(index: Long, size: Int) = java.nio.ByteBuffer.allocate(12).putLong(index).putInt(size).array()
}
