package com.reelkit.app.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object VaultCrypto {
    private const val ALIAS = "reelkit_vault_master_key"
    const val CHUNK_SIZE = 64 * 1024
    private const val TAG_BITS = 128
    private val MAGIC_V1 = byteArrayOf(0x52, 0x4b, 0x56, 0x31) // RKV1
    private val MAGIC_V2 = byteArrayOf(0x52, 0x4b, 0x56, 0x32) // RKV2

    private fun masterKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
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

    fun encrypt(input: File, output: File) = encrypt(input, output, masterKey())

    fun encrypt(input: InputStream, output: File, key: SecretKey = masterKey()): Long {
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
            output.outputStream().use { encrypt(counting, it, key) }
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

    fun decrypt(input: File, output: File) = decrypt(input, output, masterKey())

    fun decrypt(input: File, output: File, key: SecretKey) {
        try {
            input.inputStream().use { source -> output.outputStream().use { decrypt(source, it, key) } }
        } catch (t: Throwable) {
            output.delete()
            throw t
        }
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
            // Peek 1 byte to know deterministically whether any bytes follow this chunk.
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
        if (isV2 && !lastChunkSeen) throw AEADBadTagException("Truncated vault file")
        sink.flush()
    }

    private fun aadV1(index: Long, size: Int) =
        ByteBuffer.allocate(12).putLong(index).putInt(size).array()

    private fun aadV2(index: Long, size: Int, isLast: Boolean) =
        ByteBuffer.allocate(13).putLong(index).putInt(size).put(if (isLast) 1.toByte() else 0.toByte()).array()
}
