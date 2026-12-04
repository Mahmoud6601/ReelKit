package com.reelkit.app.vault

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object PinSecurity {
    const val MAX_ATTEMPTS = 5
    const val LOCKOUT_MS = 30_000L
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 100_000
    private const val KEY_LENGTH_BITS = 256

    fun generateSalt(): ByteArray = ByteArray(16).also(SecureRandom()::nextBytes)

    fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun verifyPin(pin: String, salt: ByteArray, expectedHash: ByteArray): Boolean =
        MessageDigest.isEqual(hashPin(pin, salt), expectedHash)

    fun normalizeAnswer(answer: String): String =
        answer.trim().lowercase().replace(Regex("\\s+"), " ")

    fun hashAnswer(answer: String, salt: ByteArray): ByteArray =
        hashPin(normalizeAnswer(answer), salt)

    fun verifyAnswer(answer: String, salt: ByteArray, expectedHash: ByteArray): Boolean {
        val normalized = normalizeAnswer(answer)
        if (normalized.isEmpty()) return false
        return MessageDigest.isEqual(hashPin(normalized, salt), expectedHash)
    }

    fun isLocked(nowMs: Long, lockoutUntilMs: Long): Boolean = nowMs < lockoutUntilMs
}
