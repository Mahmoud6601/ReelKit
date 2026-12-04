package com.reelkit.app

import com.reelkit.app.vault.VaultCrypto
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class VaultCryptoTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private fun encrypt(bytes: ByteArray) = ByteArrayOutputStream().also { VaultCrypto.encrypt(ByteArrayInputStream(bytes), it, key) }.toByteArray()
    private fun decrypt(bytes: ByteArray, secret: SecretKeySpec = key) = ByteArrayOutputStream().also { VaultCrypto.decrypt(ByteArrayInputStream(bytes), it, secret) }.toByteArray()

    @Test fun roundTripsSmallMultiChunkAndBoundaries() {
        listOf(0, 17, VaultCrypto.CHUNK_SIZE, 5 * VaultCrypto.CHUNK_SIZE + 17).forEach { size ->
            val bytes = ByteArray(size) { (it * 31).toByte() }
            assertArrayEquals(bytes, decrypt(encrypt(bytes)))
        }
    }

    @Test fun randomIvsProduceDifferentCiphertext() {
        assertFalse(encrypt(ByteArray(17)).contentEquals(encrypt(ByteArray(17))))
    }

    @Test fun wrongKeyFailsAuthentication() {
        assertThrows(AEADBadTagException::class.java) {
            decrypt(encrypt(ByteArray(17)), SecretKeySpec(ByteArray(32) { 42 }, "AES"))
        }
    }

    @Test fun corruptedCiphertextFailsAuthentication() {
        val bytes = encrypt(ByteArray(5 * VaultCrypto.CHUNK_SIZE + 17))
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { decrypt(bytes) }
    }

    @Test fun truncatedFinalChunkFailsAuthentication() {
        val full = encrypt(ByteArray(2 * VaultCrypto.CHUNK_SIZE + 17))
        // Drop the final chunk cleanly on chunk boundary: only chunk 0..1 remain, without isLast=1.
        // Header = 8 bytes; chunk size for CHUNK_SIZE plaintext in V2 = 1(ivLen) + 12(iv) + 1(isLast) + 4(len) + (CHUNK_SIZE + 16)
        val chunkRecordBytes = 1 + 12 + 1 + 4 + VaultCrypto.CHUNK_SIZE + 16
        val truncatedOnChunkBoundary = full.copyOf(8 + chunkRecordBytes)
        assertThrows(AEADBadTagException::class.java) { decrypt(truncatedOnChunkBoundary) }
    }

    @Test fun streamingEncryptFileMatchesInMemoryAndDeletesPartialOnFailure() {
        val payload = ByteArray(2 * VaultCrypto.CHUNK_SIZE + 123) { (it * 13).toByte() }
        val outFile = kotlin.io.path.createTempFile("vault_stream_", ".rkv").toFile()
        try {
            val count = VaultCrypto.encrypt(ByteArrayInputStream(payload), outFile, key)
            assertEquals(payload.size.toLong(), count)
            assertArrayEquals(payload, decrypt(outFile.readBytes()))

            val brokenStream = object : java.io.InputStream() {
                private var readSoFar = 0
                override fun read(): Int {
                    if (readSoFar++ >= 1024) throw java.io.IOException("simulated stream failure")
                    return 7
                }
            }
            val partial = File(outFile.parentFile, "partial_${System.nanoTime()}.rkv")
            try {
                assertThrows(java.io.IOException::class.java) {
                    VaultCrypto.encrypt(brokenStream, partial, key)
                }
                assertFalse(partial.exists())
            } finally {
                partial.delete()
            }
        } finally {
            outFile.delete()
        }
    }
}
