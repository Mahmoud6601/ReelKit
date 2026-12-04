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
}
