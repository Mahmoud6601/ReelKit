package com.reelkit.app.vault

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class PinVerifyResult(val matched: Boolean, val needsRehash: Boolean)

object PinSecurity {
    const val MAX_ATTEMPTS = 5
    const val LOCKOUT_MS = 30_000L
    const val MIN_RECOVERY_ANSWER_LENGTH = 3
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val LEGACY_PBKDF2_ITERATIONS = 100_000
    const val PBKDF2_ITERATIONS = 600_000
    private const val KEY_LENGTH_BITS = 256
    private const val HASH_PREFIX = "v2:"
    private val ARABIC_DIACRITICS = Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
    private val LOCKOUT_LADDER_MS = longArrayOf(30_000L, 60_000L, 300_000L, 900_000L)

    fun generateSalt(): ByteArray = ByteArray(16).also(SecureRandom()::nextBytes)

    fun lockoutDurationMs(consecutiveLockouts: Int): Long {
        val idx = (consecutiveLockouts - 1).coerceIn(0, LOCKOUT_LADDER_MS.lastIndex)
        return LOCKOUT_LADDER_MS[idx]
    }

    fun hashPin(pin: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun hashPinEncoded(pin: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): String =
        "$HASH_PREFIX$iterations:${Base64.getEncoder().encodeToString(hashPin(pin, salt, iterations))}"

    fun verifyPin(pin: String, salt: ByteArray, expectedHash: ByteArray, iterations: Int = PBKDF2_ITERATIONS): Boolean =
        MessageDigest.isEqual(hashPin(pin, salt, iterations), expectedHash)

    fun verifyEncodedPin(pin: String, salt: ByteArray, storedHash: String): PinVerifyResult {
        val (iterations, expectedBytes) = decodeStoredHash(storedHash) ?: return PinVerifyResult(matched = false, needsRehash = false)
        val matched = verifyPin(pin, salt, expectedBytes, iterations)
        return PinVerifyResult(matched = matched, needsRehash = matched && iterations < PBKDF2_ITERATIONS)
    }

    fun normalizeAnswer(answer: String): String =
        answer.trim()
            .lowercase(Locale.ROOT)
            .replace(ARABIC_DIACRITICS, "")
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ة', 'ه')
            .replace('ى', 'ي')
            .replace(Regex("\\s+"), " ")

    fun hashAnswer(answer: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): ByteArray =
        hashPin(normalizeAnswer(answer), salt, iterations)

    fun hashAnswerEncoded(answer: String, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): String =
        "$HASH_PREFIX$iterations:${Base64.getEncoder().encodeToString(hashAnswer(answer, salt, iterations))}"

    private fun normalizeLegacyAnswer(answer: String): String =
        answer.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    fun verifyAnswer(answer: String, salt: ByteArray, expectedHash: ByteArray, iterations: Int = PBKDF2_ITERATIONS): Boolean {
        val normalized = normalizeAnswer(answer)
        if (normalized.length < MIN_RECOVERY_ANSWER_LENGTH) return false
        return MessageDigest.isEqual(hashPin(normalized, salt, iterations), expectedHash)
    }

    fun verifyEncodedAnswer(answer: String, salt: ByteArray, storedHash: String): PinVerifyResult {
        val (iterations, expectedBytes) = decodeStoredHash(storedHash) ?: return PinVerifyResult(matched = false, needsRehash = false)
        val isLegacyFormat = !storedHash.startsWith(HASH_PREFIX)
        val normalized = normalizeAnswer(answer)
        if (normalized.length >= MIN_RECOVERY_ANSWER_LENGTH &&
            MessageDigest.isEqual(hashPin(normalized, salt, iterations), expectedBytes)
        ) {
            return PinVerifyResult(matched = true, needsRehash = iterations < PBKDF2_ITERATIONS || isLegacyFormat)
        }
        if (isLegacyFormat) {
            val legacyNormalized = normalizeLegacyAnswer(answer)
            if (legacyNormalized.isNotEmpty() &&
                MessageDigest.isEqual(hashPin(legacyNormalized, salt, iterations), expectedBytes)
            ) {
                return PinVerifyResult(matched = true, needsRehash = true)
            }
        }
        return PinVerifyResult(matched = false, needsRehash = false)
    }

    private fun decodeStoredHash(stored: String): Pair<Int, ByteArray>? = runCatching {
        if (stored.startsWith(HASH_PREFIX)) {
            val parts = stored.removePrefix(HASH_PREFIX).split(':', limit = 2)
            val iterations = parts[0].toInt()
            require(iterations in 10_000..5_000_000)
            iterations to Base64.getDecoder().decode(parts[1])
        } else {
            LEGACY_PBKDF2_ITERATIONS to Base64.getDecoder().decode(stored)
        }
    }.getOrNull()

    fun isLocked(nowMs: Long, lockoutUntilMs: Long): Boolean = nowMs < lockoutUntilMs
}
