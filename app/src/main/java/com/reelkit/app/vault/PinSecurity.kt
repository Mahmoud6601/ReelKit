package com.reelkit.app.vault

import java.security.MessageDigest
import java.security.SecureRandom

object PinSecurity {
    const val MAX_ATTEMPTS = 5
    const val LOCKOUT_MS = 30_000L
    fun generateSalt(): ByteArray = ByteArray(16).also(SecureRandom()::nextBytes)
    fun hashPin(pin: String, salt: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(salt + pin.toByteArray(Charsets.UTF_8))
    fun verifyPin(pin: String, salt: ByteArray, expectedHash: ByteArray): Boolean = MessageDigest.isEqual(hashPin(pin, salt), expectedHash)
    fun isLocked(nowMs: Long, lockoutUntilMs: Long) = nowMs < lockoutUntilMs
}
