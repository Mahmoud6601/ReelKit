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

    @Test fun encryptStringDecryptStringRoundTripAndTamperRejection() {
        val secret = "v2:600000:c29tZWhhc2g="
        val encrypted = VaultCrypto.encryptString(secret, key)
        assertTrue(VaultCrypto.isEncryptedString(encrypted))
        assertFalse(encrypted.contains(secret))
        assertEquals(secret, VaultCrypto.decryptString(encrypted, key))
        assertThrows(Exception::class.java) {
            VaultCrypto.decryptString(encrypted, SecretKeySpec(ByteArray(32) { 99 }, "AES"))
        }
        val tampered = encrypted.dropLast(2) + if (encrypted.endsWith("AA")) "BB" else "AA"
        assertThrows(Exception::class.java) {
            VaultCrypto.decryptString(tampered, key)
        }
    }

    @Test fun v1TruncatedStreamFailsAuthenticationAndV1UpgradesToV2() {
        val plain = ByteArray(VaultCrypto.CHUNK_SIZE + 123) { (it * 7).toByte() }
        // Build a valid V1 ciphertext (2 chunks: CHUNK_SIZE + 123).
        val v1Out = ByteArrayOutputStream()
        val data = java.io.DataOutputStream(v1Out)
        data.write(byteArrayOf(0x52, 0x4b, 0x56, 0x31)) // RKV1
        data.writeInt(VaultCrypto.CHUNK_SIZE)
        var offset = 0
        var idx = 0L
        while (offset < plain.size) {
            val count = minOf(VaultCrypto.CHUNK_SIZE, plain.size - offset)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val aad = java.nio.ByteBuffer.allocate(12).putLong(idx).putInt(count).array()
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plain, offset, count)
            data.writeByte(iv.size)
            data.write(iv)
            data.writeInt(ct.size)
            data.write(ct)
            offset += count
            idx++
        }
        data.flush()
        val fullV1 = v1Out.toByteArray()

        // V1 lacks an isLast finality marker on chunk boundaries; inside-chunk & 0-chunk truncations fail here.
        // Truncated inside second chunk must fail with AEADBadTagException.
        val truncatedV1 = fullV1.copyOf(fullV1.size - 10)
        assertThrows(AEADBadTagException::class.java) { decrypt(truncatedV1) }

        // Header-only V1 with 0 chunks must also fail as truncated.
        val zeroChunkV1 = fullV1.copyOf(8)
        assertThrows(AEADBadTagException::class.java) { decrypt(zeroChunkV1) }

        // decryptAndUpgradeV1 upgrades V1 file to V2 atomically in-place.
        val v1File = kotlin.io.path.createTempFile("vault_v1_", ".rkv").toFile()
        val plainFile = kotlin.io.path.createTempFile("vault_plain_", ".bin").toFile()
        try {
            v1File.writeBytes(fullV1)
            assertTrue(VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key))
            assertArrayEquals(plain, plainFile.readBytes())
            val header = ByteArray(4).also { h -> v1File.inputStream().use { it.read(h) } }
            assertEquals("RKV2", String(header, Charsets.US_ASCII))
            // Second pass sees V2, returns false, still decrypts identically.
            assertFalse(VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key))
            assertArrayEquals(plain, plainFile.readBytes())
        } finally {
            v1File.delete()
            plainFile.delete()
        }
    }
}
