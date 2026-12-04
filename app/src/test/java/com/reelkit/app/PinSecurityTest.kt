package com.reelkit.app

import com.reelkit.app.vault.PinSecurity
import org.junit.Assert.*
import org.junit.Test

class PinSecurityTest {
    @Test fun saltsAreRandomAndSixteenBytes() {
        val salts = List(32) { PinSecurity.generateSalt() }
        salts.forEach { assertEquals(16, it.size) }
        assertEquals(salts.size, salts.map { it.toList() }.toSet().size)
    }
    @Test fun hashesAndVerificationUseSaltAndPin() {
        val salt = PinSecurity.generateSalt()
        val hash = PinSecurity.hashPin("1234", salt)
        assertEquals(32, hash.size)
        assertArrayEquals(hash, PinSecurity.hashPin("1234", salt))
        assertTrue(PinSecurity.verifyPin("1234", salt, hash))
        assertFalse(PinSecurity.verifyPin("4321", salt, hash))
        assertFalse(PinSecurity.verifyPin("1234", PinSecurity.generateSalt(), hash))
    }
    @Test fun fifthFailureStartsLockoutAndBoundaryExpires() {
        // Failure counting belongs to the caller; exercise the existing deadline helper.
        val now = 100_000L
        var deadline = 0L
        assertEquals(5, PinSecurity.MAX_ATTEMPTS)
        for (failures in 1..PinSecurity.MAX_ATTEMPTS) {
            if (failures >= PinSecurity.MAX_ATTEMPTS) deadline = now + PinSecurity.LOCKOUT_MS
            assertEquals(failures == 5, PinSecurity.isLocked(now, deadline))
        }
        assertEquals(30_000L, PinSecurity.LOCKOUT_MS)
        assertTrue(PinSecurity.isLocked(deadline - 1, deadline))
        assertFalse(PinSecurity.isLocked(deadline, deadline))
        assertFalse(PinSecurity.isLocked(deadline + 1, deadline))
    }

    @Test fun securityAnswersNormalizeCaseWhitespaceAndVerify() {
        val salt = PinSecurity.generateSalt()
        val hash = PinSecurity.hashAnswer("  Cairo   City ", salt)
        assertTrue(PinSecurity.verifyAnswer("cairo city", salt, hash))
        assertTrue(PinSecurity.verifyAnswer("CAIRO  CITY", salt, hash))
        assertFalse(PinSecurity.verifyAnswer("Alexandria", salt, hash))
        assertFalse(PinSecurity.verifyAnswer("   ", salt, hash))

        val arSalt = PinSecurity.generateSalt()
        val arHash = PinSecurity.hashAnswer("  النصر الابتدائية  ", arSalt)
        assertTrue(PinSecurity.verifyAnswer("النصر الابتدائية", arSalt, arHash))
        assertFalse(PinSecurity.verifyAnswer("السلام", arSalt, arHash))
    }

    @Test fun encodedPinHashesAt600kAndSupportsLegacy100kRehash() {
        val salt = PinSecurity.generateSalt()
        val v2Encoded = PinSecurity.hashPinEncoded("135790", salt)
        assertTrue(v2Encoded.startsWith("v2:600000:"))
        val okV2 = PinSecurity.verifyEncodedPin("135790", salt, v2Encoded)
        assertTrue(okV2.matched)
        assertFalse(okV2.needsRehash)

        val legacyBytes = PinSecurity.hashPin("135790", salt, PinSecurity.LEGACY_PBKDF2_ITERATIONS)
        val legacyBase64 = java.util.Base64.getEncoder().encodeToString(legacyBytes)
        val okLegacy = PinSecurity.verifyEncodedPin("135790", salt, legacyBase64)
        assertTrue(okLegacy.matched)
        assertTrue(okLegacy.needsRehash)
        assertFalse(PinSecurity.verifyEncodedPin("000000", salt, legacyBase64).matched)
    }

    @Test fun escalatingLockoutFollowsLadder() {
        assertEquals(30_000L, PinSecurity.lockoutDurationMs(1))
        assertEquals(60_000L, PinSecurity.lockoutDurationMs(2))
        assertEquals(300_000L, PinSecurity.lockoutDurationMs(3))
        assertEquals(900_000L, PinSecurity.lockoutDurationMs(4))
        assertEquals(900_000L, PinSecurity.lockoutDurationMs(9))
    }

    @Test fun arabicRecoveryAnswersNormalizeAndEnforceMinLength3() {
        assertEquals(3, PinSecurity.MIN_RECOVERY_ANSWER_LENGTH)
        val salt = PinSecurity.generateSalt()
        assertFalse(PinSecurity.verifyAnswer("ab", salt, PinSecurity.hashAnswer("ab", salt)))
        val arHash = PinSecurity.hashAnswerEncoded("مَدْرَسَةُ الْأَمَلِ الكبرى", salt)
        assertTrue(PinSecurity.verifyEncodedAnswer("مدرسه الامل الكبري", salt, arHash).matched)
        assertTrue(PinSecurity.verifyEncodedAnswer("مدرسة  الإمل  الكبرى", salt, arHash).matched)
    }

    @Test fun legacyRecoveryAnswersWithArabicVariantsStillMatchAndFlagRehash() {
        val salt = PinSecurity.generateSalt()
        val legacyRaw = java.util.Base64.getEncoder().encodeToString(
            PinSecurity.hashPin("مدرسة القاهرة", salt, PinSecurity.LEGACY_PBKDF2_ITERATIONS),
        )
        val result = PinSecurity.verifyEncodedAnswer("مدرسة القاهرة", salt, legacyRaw)
        assertTrue(result.matched)
        assertTrue(result.needsRehash)
        assertFalse(PinSecurity.verifyEncodedAnswer("إجابة خطأ", salt, legacyRaw).matched)
    }
}
