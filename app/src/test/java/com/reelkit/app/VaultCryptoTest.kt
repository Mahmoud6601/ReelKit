package com.reelkit.app

import com.reelkit.app.data.db.MediaType
import com.reelkit.app.ui.screens.cleanVaultRestoredName
import com.reelkit.app.ui.screens.toolsForLibraryMediaType
import com.reelkit.app.vault.VaultCrypto
import com.reelkit.app.vault.VaultKeyInvalidatedException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class VaultCryptoTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val legacyKey = SecretKeySpec(ByteArray(32) { (it + 77).toByte() }, "AES")
    private class FakeUserAuthRequired : RuntimeException("simulated user auth required")

    private fun encrypt(bytes: ByteArray) = ByteArrayOutputStream().also { VaultCrypto.encrypt(ByteArrayInputStream(bytes), it, key) }.toByteArray()
    private fun decrypt(bytes: ByteArray, secret: SecretKeySpec = key) = ByteArrayOutputStream().also { VaultCrypto.decrypt(ByteArrayInputStream(bytes), it, secret) }.toByteArray()

    private fun encryptV1(plain: ByteArray, secret: SecretKeySpec = key): ByteArray {
        val v1Out = ByteArrayOutputStream()
        val data = java.io.DataOutputStream(v1Out)
        data.write(byteArrayOf(0x52, 0x4b, 0x56, 0x31)) // RKV1
        data.writeInt(VaultCrypto.CHUNK_SIZE)
        var offset = 0
        var idx = 0L
        while (offset < plain.size || (plain.isEmpty() && idx == 0L)) {
            val count = minOf(VaultCrypto.CHUNK_SIZE, plain.size - offset)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            val iv = cipher.iv
            val aad = ByteBuffer.allocate(12).putLong(idx).putInt(count).array()
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(plain, offset, count)
            data.writeByte(iv.size)
            data.write(iv)
            data.writeInt(ct.size)
            data.write(ct)
            offset += count
            idx++
            if (plain.isEmpty()) break
        }
        data.flush()
        return v1Out.toByteArray()
    }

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
        val fullV1 = encryptV1(plain)

        // V1 lacks an isLast finality marker on chunk boundaries; boundary truncation requires
        // expectedPlainSize > 0 in decrypt/decryptAndUpgradeV1 (undetectable only when size is null/0).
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

    @Test fun v1ChunkBoundaryTruncationRejectedWhenExpectedSizeProvided() {
        val plain = ByteArray(VaultCrypto.CHUNK_SIZE + 123) { (it * 11).toByte() }
        val fullV1 = encryptV1(plain)
        // Truncate strictly at chunk-0 end: 8B header + (1B ivLen + 12B iv + 4B cipherSize + (CHUNK_SIZE + 16))
        val chunk0End = 8 + 1 + 12 + 4 + (VaultCrypto.CHUNK_SIZE + 16)
        val boundaryTruncatedV1 = fullV1.copyOf(chunk0End)

        val v1File = kotlin.io.path.createTempFile("vault_v1_trunc_", ".rkv").toFile()
        val plainFile = kotlin.io.path.createTempFile("vault_plain_trunc_", ".bin").toFile()
        try {
            v1File.writeBytes(boundaryTruncatedV1)
            assertThrows(AEADBadTagException::class.java) {
                VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key, expectedPlainSize = plain.size.toLong())
            }
            assertFalse(plainFile.exists())
            assertArrayEquals(boundaryTruncatedV1, v1File.readBytes())
            assertEquals("RKV1", String(v1File.readBytes().copyOf(4), Charsets.US_ASCII))

            // Unknown legacy sizes (null or 0) preserve backward-compatible behavior.
            VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key, expectedPlainSize = null)
            assertEquals(VaultCrypto.CHUNK_SIZE, plainFile.length().toInt())

            v1File.writeBytes(boundaryTruncatedV1)
            VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key, expectedPlainSize = 0L)
            assertEquals(VaultCrypto.CHUNK_SIZE, plainFile.length().toInt())

            // Full V1 file with matching expectedPlainSize decrypts and upgrades cleanly to V2.
            v1File.writeBytes(fullV1)
            assertTrue(VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key, expectedPlainSize = plain.size.toLong()))
            assertArrayEquals(plain, plainFile.readBytes())
            assertEquals("RKV2", String(v1File.readBytes().copyOf(4), Charsets.US_ASCII))

            // Defense-in-depth on V2: size mismatch deletes output and throws AEADBadTagException.
            assertThrows(AEADBadTagException::class.java) {
                VaultCrypto.decryptAndUpgradeV1(v1File, plainFile, key, expectedPlainSize = plain.size.toLong() + 1L)
            }
            assertFalse(plainFile.exists())
        } finally {
            v1File.delete()
            plainFile.delete()
        }
    }

    @Test fun resolveSecureEncryptKeySurfacesInvalidationSetsMarkerAndNeverFallsBack() {
        // 1. Probe throws invalidated -> sets marker, throws VaultKeyInvalidatedException, never recreates.
        var marker1 = false
        var getCalls1 = 0
        assertThrows(VaultKeyInvalidatedException::class.java) {
            VaultCrypto.resolveSecureEncryptKey(
                isMarkerSet = { marker1 },
                setMarker = { marker1 = true },
                getAuthKey = { getCalls1++; key },
                probeAuthKey = { throw VaultKeyInvalidatedException() },
            )
        }
        assertTrue(marker1)
        assertEquals(1, getCalls1)

        // 2. Persisted marker already set -> immediate VaultKeyInvalidatedException without touching keystore.
        var getCalls2 = 0
        var probeCalls2 = 0
        assertThrows(VaultKeyInvalidatedException::class.java) {
            VaultCrypto.resolveSecureEncryptKey(
                isMarkerSet = { true },
                setMarker = {},
                getAuthKey = { getCalls2++; key },
                probeAuthKey = { probeCalls2++ },
            )
        }
        assertEquals(0, getCalls2)
        assertEquals(0, probeCalls2)

        // 3. Non-invalidation keystore/probe error propagates without legacy fallback or setting marker.
        var marker3 = false
        val thrown = assertThrows(IllegalStateException::class.java) {
            VaultCrypto.resolveSecureEncryptKey(
                isMarkerSet = { marker3 },
                setMarker = { marker3 = true },
                getAuthKey = { key },
                probeAuthKey = { throw IllegalStateException("Keystore error") },
            )
        }
        assertEquals("Keystore error", thrown.message)
        assertFalse(marker3)

        // 4. User-auth-required propagates immediately for BiometricPrompt without setting marker.
        var marker4 = false
        assertThrows(FakeUserAuthRequired::class.java) {
            VaultCrypto.resolveSecureEncryptKey(
                isMarkerSet = { marker4 },
                setMarker = { marker4 = true },
                getAuthKey = { key },
                probeAuthKey = { throw FakeUserAuthRequired() },
                isUserAuthRequired = { it is FakeUserAuthRequired },
            )
        }
        assertFalse(marker4)
    }

    @Test fun decryptCandidateLoopContinuationAndInvalidationMarker() {
        val candidates = listOf(
            VaultCrypto.DecryptCandidate(key, isAuthBound = true),
            VaultCrypto.DecryptCandidate(legacyKey, isAuthBound = false),
        )

        // 1. Non-AEAD failure on auth candidate still tries legacy candidate and succeeds.
        var triedLegacy1 = false
        val winner1 = VaultCrypto.decryptWithCandidates(
            candidates = candidates,
            isMarkerSet = { false },
            setMarker = {},
            attemptDecrypt = { c ->
                if (c.isAuthBound) throw IllegalArgumentException("Corrupt header")
                triedLegacy1 = true
            },
        )
        assertTrue(triedLegacy1)
        assertFalse(winner1.isAuthBound)

        // 2. User-auth-required propagates immediately without falling through to legacy or marking invalidated.
        var triedLegacy2 = false
        var marker2 = false
        assertThrows(FakeUserAuthRequired::class.java) {
            VaultCrypto.decryptWithCandidates(
                candidates = candidates,
                isMarkerSet = { marker2 },
                setMarker = { marker2 = true },
                attemptDecrypt = { c ->
                    if (c.isAuthBound) throw FakeUserAuthRequired()
                    triedLegacy2 = true
                },
                isUserAuthRequired = { it is FakeUserAuthRequired },
            )
        }
        assertFalse(triedLegacy2)
        assertFalse(marker2)

        // 3a. Invalidation on auth candidate sets marker AND still tries legacy (legacy succeeds -> returns legacy).
        var marker3a = false
        val winner3a = VaultCrypto.decryptWithCandidates(
            candidates = candidates,
            isMarkerSet = { marker3a },
            setMarker = { marker3a = true },
            attemptDecrypt = { c ->
                if (c.isAuthBound) throw VaultKeyInvalidatedException()
            },
        )
        assertTrue(marker3a)
        assertFalse(winner3a.isAuthBound)

        // 3b. Invalidation on auth candidate + legacy AEAD failure -> throws VaultKeyInvalidatedException.
        var marker3b = false
        assertThrows(VaultKeyInvalidatedException::class.java) {
            VaultCrypto.decryptWithCandidates(
                candidates = candidates,
                isMarkerSet = { marker3b },
                setMarker = { marker3b = true },
                attemptDecrypt = { c ->
                    if (c.isAuthBound) throw VaultKeyInvalidatedException()
                    throw AEADBadTagException("legacy mismatch")
                },
            )
        }
        assertTrue(marker3b)

        // 4. Persisted marker already set + generic AEAD from all candidates -> surfaces VaultKeyInvalidatedException.
        assertThrows(VaultKeyInvalidatedException::class.java) {
            VaultCrypto.decryptWithCandidates(
                candidates = candidates,
                isMarkerSet = { true },
                setMarker = {},
                attemptDecrypt = { throw AEADBadTagException("wrong key") },
            )
        }

        // 5. Marker false + both AEAD -> throws AEADBadTagException, NOT VaultKeyInvalidatedException.
        assertThrows(AEADBadTagException::class.java) {
            VaultCrypto.decryptWithCandidates(
                candidates = candidates,
                isMarkerSet = { false },
                setMarker = {},
                attemptDecrypt = { throw AEADBadTagException("wrong key") },
            )
        }
    }

    @Test fun cleanVaultRestoredNameStripsTimestampItemIdAndGuaranteesExt() {
        assertEquals(
            "clip.mp4",
            cleanVaultRestoredName("1764880000000_42_clip.mp4", "restore_42", "mp4"),
        )
        assertEquals(
            "my_photo.jpg",
            cleanVaultRestoredName("1764880000000_my_photo.jpg", "restore_9", "jpg"),
        )
        assertEquals(
            "voice_note.m4a",
            cleanVaultRestoredName("1764880000000_7_voice_note", "restore_7", "m4a"),
        )
        assertEquals(
            "restore_5.mp4",
            cleanVaultRestoredName("1764880000000_", "restore_5", "mp4"),
        )
    }

    @Test fun libraryToolsFilteredByMediaType() {
        val audioRoutes = toolsForLibraryMediaType(MediaType.AUDIO).map { it.first }
        assertTrue("tool/voice-tools" in audioRoutes)
        assertTrue("tool/audio-extractor" in audioRoutes)
        assertFalse("tool/status-splitter" in audioRoutes)

        val imageRoutes = toolsForLibraryMediaType(MediaType.IMAGE).map { it.first }
        assertEquals(listOf("tool/sticker-maker"), imageRoutes)

        val videoRoutes = toolsForLibraryMediaType(MediaType.VIDEO).map { it.first }
        assertTrue("tool/status-splitter" in videoRoutes)
        assertTrue("tool/video-compressor" in videoRoutes)
    }
}
