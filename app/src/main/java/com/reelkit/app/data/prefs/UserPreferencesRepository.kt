package com.reelkit.app.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.userPreferencesDataStore by preferencesDataStore("reelkit_prefs")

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
    val vaultQ1Hash: String? = null,
    val vaultQ1Salt: String? = null,
    val vaultQ2Hash: String? = null,
    val vaultQ2Salt: String? = null,
    val vaultQ3Hash: String? = null,
    val vaultQ3Salt: String? = null,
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

class UserPreferencesRepository(private val context: Context) {
    val preferences: Flow<UserPreferences> = context.userPreferencesDataStore.data.map { prefs ->
        UserPreferences(
            themeMode = prefs[Keys.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
            appLanguage = prefs[Keys.language]?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() } ?: AppLanguage.SYSTEM,
            disclaimerAccepted = prefs[Keys.disclaimer] ?: false,
            vaultPinHash = prefs[Keys.pinHash],
            vaultPinSalt = prefs[Keys.pinSalt],
            vaultFailedAttempts = prefs[Keys.failedAttempts] ?: 0,
            vaultLockoutUntilMs = prefs[Keys.lockout] ?: 0,
            vaultQ1Hash = prefs[Keys.q1Hash],
            vaultQ1Salt = prefs[Keys.q1Salt],
            vaultQ2Hash = prefs[Keys.q2Hash],
            vaultQ2Salt = prefs[Keys.q2Salt],
            vaultQ3Hash = prefs[Keys.q3Hash],
            vaultQ3Salt = prefs[Keys.q3Salt],
            whatsappTreeUri = prefs[Keys.whatsappTree],
            whatsappBusinessTreeUri = prefs[Keys.businessTree],
            customStatusTreeUri = prefs[Keys.customTree],
            lastInterstitialTimestampMs = prefs[Keys.interstitial] ?: 0,
            unlockedAudiogramThemes = prefs[Keys.audiogramThemes] ?: emptySet(),
        )
    }

    suspend fun setTheme(value: ThemeMode) = context.userPreferencesDataStore.edit { it[Keys.theme] = value.name }
    suspend fun setLanguage(value: AppLanguage) = context.userPreferencesDataStore.edit { it[Keys.language] = value.name }
    suspend fun setDisclaimerAccepted(value: Boolean) = context.userPreferencesDataStore.edit { it[Keys.disclaimer] = value }
    suspend fun setVaultPin(hash: String, salt: String) = context.userPreferencesDataStore.edit {
        it[Keys.pinHash] = hash
        it[Keys.pinSalt] = salt
    }
    suspend fun setVaultAttempts(attempts: Int, lockoutUntilMs: Long) = context.userPreferencesDataStore.edit {
        it[Keys.failedAttempts] = attempts
        it[Keys.lockout] = lockoutUntilMs
    }
    suspend fun setVaultRecovery(
        q1Hash: String,
        q1Salt: String,
        q2Hash: String,
        q2Salt: String,
        q3Hash: String,
        q3Salt: String,
    ) = context.userPreferencesDataStore.edit {
        it[Keys.q1Hash] = q1Hash
        it[Keys.q1Salt] = q1Salt
        it[Keys.q2Hash] = q2Hash
        it[Keys.q2Salt] = q2Salt
        it[Keys.q3Hash] = q3Hash
        it[Keys.q3Salt] = q3Salt
    }
    suspend fun setWhatsAppTree(uri: String?) = context.userPreferencesDataStore.edit { if (uri == null) it.remove(Keys.whatsappTree) else it[Keys.whatsappTree] = uri }
    suspend fun setWhatsAppBusinessTree(uri: String?) = context.userPreferencesDataStore.edit { if (uri == null) it.remove(Keys.businessTree) else it[Keys.businessTree] = uri }
    suspend fun setCustomStatusTree(uri: String?) = context.userPreferencesDataStore.edit { if (uri == null) it.remove(Keys.customTree) else it[Keys.customTree] = uri }
    suspend fun setLastInterstitialTimestamp(value: Long) = context.userPreferencesDataStore.edit { it[Keys.interstitial] = value }
    suspend fun unlockAudiogramTheme(value: String) = context.userPreferencesDataStore.edit { it[Keys.audiogramThemes] = it[Keys.audiogramThemes].orEmpty() + value }

    private object Keys {
        val theme = stringPreferencesKey("theme_mode")
        val language = stringPreferencesKey("app_language")
        val disclaimer = booleanPreferencesKey("disclaimer_accepted")
        val pinHash = stringPreferencesKey("vault_pin_hash")
        val pinSalt = stringPreferencesKey("vault_pin_salt")
        val failedAttempts = intPreferencesKey("vault_failed_attempts")
        val lockout = longPreferencesKey("vault_lockout_until_ms")
        val q1Hash = stringPreferencesKey("vault_q1_hash")
        val q1Salt = stringPreferencesKey("vault_q1_salt")
        val q2Hash = stringPreferencesKey("vault_q2_hash")
        val q2Salt = stringPreferencesKey("vault_q2_salt")
        val q3Hash = stringPreferencesKey("vault_q3_hash")
        val q3Salt = stringPreferencesKey("vault_q3_salt")
        val whatsappTree = stringPreferencesKey("whatsapp_tree_uri")
        val businessTree = stringPreferencesKey("whatsapp_business_tree_uri")
        val customTree = stringPreferencesKey("custom_status_tree_uri")
        val interstitial = longPreferencesKey("last_interstitial_timestamp_ms")
        val audiogramThemes = stringSetPreferencesKey("unlocked_audiogram_themes")
    }
}
