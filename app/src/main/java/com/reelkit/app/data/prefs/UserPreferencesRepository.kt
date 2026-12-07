package com.reelkit.app.data.prefs

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.reelkit.app.vault.VaultCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import javax.crypto.SecretKey

internal fun createPreferencesCorruptionHandler(): ReplaceFileCorruptionHandler<Preferences> =
    ReplaceFileCorruptionHandler { emptyPreferences() }

internal fun hasVaultEncryptedFiles(filesDir: File?): Boolean = runCatching {
    File(filesDir, "vault")
        .listFiles { file -> file.isFile && !file.name.equals(".nomedia", ignoreCase = true) }
        ?.isNotEmpty() == true
}.getOrDefault(false)

private val Context.userPreferencesDataStore by preferencesDataStore(
    name = "reelkit_prefs",
    corruptionHandler = createPreferencesCorruptionHandler(),
)

enum class ThemeMode { DARK, LIGHT, SYSTEM }
enum class AppLanguage { SYSTEM, AR, EN }

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val disclaimerAccepted: Boolean = false,
    val vaultPinHash: String? = null,
    val vaultPinSalt: String? = null,
    val vaultFailedAttempts: Int = 0,
    val vaultLockoutUntilMs: Long = 0,
    val vaultLockoutStreak: Int = 0,
    val vaultQ1Hash: String? = null,
    val vaultQ1Salt: String? = null,
    val vaultQ2Hash: String? = null,
    val vaultQ2Salt: String? = null,
    val vaultQ3Hash: String? = null,
    val vaultQ3Salt: String? = null,
    val vaultCorrupted: Boolean = false,
    val vaultAuthKeyInvalidated: Boolean = false,
    val vaultRecoveryFailedAttempts: Int = 0,
    val vaultRecoveryLockoutUntilMs: Long = 0,
    val vaultRecoveryLockoutStreak: Int = 0,
    val whatsappTreeUri: String? = null,
    val whatsappBusinessTreeUri: String? = null,
    val customStatusTreeUri: String? = null,
    val lastInterstitialTimestampMs: Long = 0,
    val unlockedAudiogramThemes: Set<String> = emptySet(),
) {
    val hasRecoveryQuestions: Boolean
        get() = vaultQ1Hash != null && vaultQ1Salt != null &&
            vaultQ2Hash != null && vaultQ2Salt != null &&
            vaultQ3Hash != null && vaultQ3Salt != null
}

class UserPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val hasOrphanedVaultData: () -> Boolean = { false },
) {
    constructor(context: Context) : this(
        dataStore = context.userPreferencesDataStore,
        hasOrphanedVaultData = { hasVaultEncryptedFiles(context.filesDir) },
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun decryptSecret(raw: String?): Pair<String?, Boolean> {
        if (raw == null) return null to false
        return runCatching {
            val key = VaultCrypto.prefsKey()
            VaultCrypto.decryptString(raw, key) to false
        }.getOrElse {
            null to true
        }
    }

    private fun encryptSecret(plain: String): String =
        VaultCrypto.encryptString(plain, VaultCrypto.prefsKey())

    val preferences: Flow<UserPreferences> = dataStore.data
        .catch { e ->
            if (e is java.io.IOException) emit(emptyPreferences()) else throw e
        }
        .map { prefs ->
            val rawSecrets = listOf(
                Keys.pinHash to prefs[Keys.pinHash],
                Keys.pinSalt to prefs[Keys.pinSalt],
                Keys.q1Hash to prefs[Keys.q1Hash],
                Keys.q1Salt to prefs[Keys.q1Salt],
                Keys.q2Hash to prefs[Keys.q2Hash],
                Keys.q2Salt to prefs[Keys.q2Salt],
                Keys.q3Hash to prefs[Keys.q3Hash],
                Keys.q3Salt to prefs[Keys.q3Salt],
            )
            val decoded = rawSecrets.map { (k, v) -> k to decryptSecret(v) }
            val anyDecryptFailed = decoded.any { it.second.second }
            val decryptedMap = decoded.associate { (k, res) -> k to res.first }

            // Migrate any legacy plaintext secrets in-place on first read.
            val needsMigration = !anyDecryptFailed && rawSecrets.any { (_, v) -> v != null && !VaultCrypto.isEncryptedString(v) }
            if (needsMigration) {
                ioScope.launch { migratePlaintextSecrets(rawSecrets) }
            }

            val pinHash = decryptedMap[Keys.pinHash]
            val pinSalt = decryptedMap[Keys.pinSalt]
            val halfPin = (pinHash == null) != (pinSalt == null)
            val orphanedVault = pinHash == null && hasOrphanedVaultData()

            val qFields = listOf(
                decryptedMap[Keys.q1Hash], decryptedMap[Keys.q1Salt],
                decryptedMap[Keys.q2Hash], decryptedMap[Keys.q2Salt],
                decryptedMap[Keys.q3Hash], decryptedMap[Keys.q3Salt],
            )
            val halfRecovery = qFields.any { it != null } && qFields.any { it == null }

            UserPreferences(
                themeMode = prefs[Keys.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
                appLanguage = prefs[Keys.language]?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() } ?: AppLanguage.SYSTEM,
                disclaimerAccepted = prefs[Keys.disclaimer] ?: false,
                vaultPinHash = pinHash,
                vaultPinSalt = pinSalt,
                vaultFailedAttempts = prefs[Keys.failedAttempts] ?: 0,
                vaultLockoutUntilMs = prefs[Keys.lockout] ?: 0,
                vaultLockoutStreak = prefs[Keys.lockoutStreak] ?: 0,
                vaultQ1Hash = decryptedMap[Keys.q1Hash],
                vaultQ1Salt = decryptedMap[Keys.q1Salt],
                vaultQ2Hash = decryptedMap[Keys.q2Hash],
                vaultQ2Salt = decryptedMap[Keys.q2Salt],
                vaultQ3Hash = decryptedMap[Keys.q3Hash],
                vaultQ3Salt = decryptedMap[Keys.q3Salt],
                vaultCorrupted = anyDecryptFailed || halfPin || halfRecovery || orphanedVault,
                vaultAuthKeyInvalidated = prefs[Keys.authKeyInvalidated] ?: false,
                vaultRecoveryFailedAttempts = prefs[Keys.recoveryFailedAttempts] ?: 0,
                vaultRecoveryLockoutUntilMs = prefs[Keys.recoveryLockout] ?: 0,
                vaultRecoveryLockoutStreak = prefs[Keys.recoveryLockoutStreak] ?: 0,
                whatsappTreeUri = prefs[Keys.whatsappTree],
                whatsappBusinessTreeUri = prefs[Keys.businessTree],
                customStatusTreeUri = prefs[Keys.customTree],
                lastInterstitialTimestampMs = prefs[Keys.interstitial] ?: 0,
                unlockedAudiogramThemes = prefs[Keys.audiogramThemes] ?: emptySet(),
            )
        }

    private suspend fun migratePlaintextSecrets(snapshot: List<Pair<Preferences.Key<String>, String?>>) {
        runCatching {
            val key: SecretKey = VaultCrypto.prefsKey()
            dataStore.edit { mutable ->
                snapshot.forEach { (k, _) ->
                    val current = mutable[k]
                    if (current != null && !VaultCrypto.isEncryptedString(current)) {
                        mutable[k] = VaultCrypto.encryptString(current, key)
                    }
                }
            }
        }
    }

    suspend fun setTheme(value: ThemeMode) = dataStore.edit { it[Keys.theme] = value.name }
    suspend fun setLanguage(value: AppLanguage) = dataStore.edit { it[Keys.language] = value.name }
    suspend fun setDisclaimerAccepted(value: Boolean) = dataStore.edit { it[Keys.disclaimer] = value }

    suspend fun setVaultPin(hash: String, salt: String) {
        val encHash = encryptSecret(hash)
        val encSalt = encryptSecret(salt)
        dataStore.edit {
            it[Keys.pinHash] = encHash
            it[Keys.pinSalt] = encSalt
        }
    }

    suspend fun clearVaultPinOnly() = dataStore.edit {
        it.remove(Keys.pinHash)
        it.remove(Keys.pinSalt)
        it.remove(Keys.failedAttempts)
        it.remove(Keys.lockout)
        it.remove(Keys.lockoutStreak)
    }

    suspend fun setVaultAttempts(attempts: Int, lockoutUntilMs: Long, lockoutStreak: Int = 0) =
        dataStore.edit {
            it[Keys.failedAttempts] = attempts
            it[Keys.lockout] = lockoutUntilMs
            it[Keys.lockoutStreak] = lockoutStreak
        }

    suspend fun setVaultRecovery(
        q1Hash: String,
        q1Salt: String,
        q2Hash: String,
        q2Salt: String,
        q3Hash: String,
        q3Salt: String,
    ) {
        val e1h = encryptSecret(q1Hash); val e1s = encryptSecret(q1Salt)
        val e2h = encryptSecret(q2Hash); val e2s = encryptSecret(q2Salt)
        val e3h = encryptSecret(q3Hash); val e3s = encryptSecret(q3Salt)
        dataStore.edit {
            it[Keys.q1Hash] = e1h; it[Keys.q1Salt] = e1s
            it[Keys.q2Hash] = e2h; it[Keys.q2Salt] = e2s
            it[Keys.q3Hash] = e3h; it[Keys.q3Salt] = e3s
        }
    }

    suspend fun clearVaultAll() = dataStore.edit {
        it.remove(Keys.pinHash); it.remove(Keys.pinSalt)
        it.remove(Keys.failedAttempts); it.remove(Keys.lockout); it.remove(Keys.lockoutStreak)
        it.remove(Keys.q1Hash); it.remove(Keys.q1Salt)
        it.remove(Keys.q2Hash); it.remove(Keys.q2Salt)
        it.remove(Keys.q3Hash); it.remove(Keys.q3Salt)
        it.remove(Keys.authKeyInvalidated)
        it.remove(Keys.recoveryFailedAttempts)
        it.remove(Keys.recoveryLockout)
        it.remove(Keys.recoveryLockoutStreak)
    }

    suspend fun setVaultRecoveryAttempts(attempts: Int, lockoutUntilMs: Long, lockoutStreak: Int = 0) =
        dataStore.edit {
            it[Keys.recoveryFailedAttempts] = attempts
            it[Keys.recoveryLockout] = lockoutUntilMs
            it[Keys.recoveryLockoutStreak] = lockoutStreak
        }

    suspend fun setWhatsAppTree(uri: String?) = dataStore.edit { if (uri == null) it.remove(Keys.whatsappTree) else it[Keys.whatsappTree] = uri }
    suspend fun setWhatsAppBusinessTree(uri: String?) = dataStore.edit { if (uri == null) it.remove(Keys.businessTree) else it[Keys.businessTree] = uri }
    suspend fun setCustomStatusTree(uri: String?) = dataStore.edit { if (uri == null) it.remove(Keys.customTree) else it[Keys.customTree] = uri }
    suspend fun setLastInterstitialTimestamp(value: Long) = dataStore.edit { it[Keys.interstitial] = value }
    suspend fun unlockAudiogramTheme(value: String) = dataStore.edit { it[Keys.audiogramThemes] = it[Keys.audiogramThemes].orEmpty() + value }

    private object Keys {
        val theme = stringPreferencesKey("theme_mode")
        val language = stringPreferencesKey("app_language")
        val disclaimer = booleanPreferencesKey("disclaimer_accepted")
        val pinHash = stringPreferencesKey("vault_pin_hash")
        val pinSalt = stringPreferencesKey("vault_pin_salt")
        val failedAttempts = intPreferencesKey("vault_failed_attempts")
        val lockout = longPreferencesKey("vault_lockout_until_ms")
        val lockoutStreak = intPreferencesKey("vault_lockout_streak")
        val q1Hash = stringPreferencesKey("vault_q1_hash")
        val q1Salt = stringPreferencesKey("vault_q1_salt")
        val q2Hash = stringPreferencesKey("vault_q2_hash")
        val q2Salt = stringPreferencesKey("vault_q2_salt")
        val q3Hash = stringPreferencesKey("vault_q3_hash")
        val q3Salt = stringPreferencesKey("vault_q3_salt")
        val authKeyInvalidated = booleanPreferencesKey("vault_auth_key_invalidated")
        val recoveryFailedAttempts = intPreferencesKey("vault_recovery_failed_attempts")
        val recoveryLockout = longPreferencesKey("vault_recovery_lockout_until_ms")
        val recoveryLockoutStreak = intPreferencesKey("vault_recovery_lockout_streak")
        val whatsappTree = stringPreferencesKey("whatsapp_tree_uri")
        val businessTree = stringPreferencesKey("whatsapp_business_tree_uri")
        val customTree = stringPreferencesKey("custom_status_tree_uri")
        val interstitial = longPreferencesKey("last_interstitial_timestamp_ms")
        val audiogramThemes = stringSetPreferencesKey("unlocked_audiogram_themes")
    }

    companion object {
        fun isVaultAuthKeyInvalidatedBlocking(context: Context): Boolean = runCatching {
            runBlocking {
                context.userPreferencesDataStore.data
                    .catch { e ->
                        if (e is java.io.IOException) emit(emptyPreferences()) else throw e
                    }
                    .first()[Keys.authKeyInvalidated] == true
            }
        }.onFailure { t ->
            runCatching { Log.w("UserPrefs", "Failed reading vault auth key invalidation marker", t) }
        }.getOrDefault(false)

        fun markVaultAuthKeyInvalidatedBlocking(context: Context) {
            runCatching {
                runBlocking {
                    context.userPreferencesDataStore.edit { it[Keys.authKeyInvalidated] = true }
                }
            }.onFailure { t ->
                runCatching { Log.w("UserPrefs", "Failed persisting vault auth key invalidation marker", t) }
            }
        }
    }
}
