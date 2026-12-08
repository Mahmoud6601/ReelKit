package com.reelkit.app.ui.components

import android.content.Context
import android.util.Log
import androidx.media3.transformer.ExportException
import com.reelkit.app.R
import com.reelkit.app.vault.VaultKeyInvalidatedException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeoutException

private fun safeString(context: Context, res: Int, fallback: String): String =
    runCatching { context.getString(res) }.getOrDefault(fallback)

private val knownMessageResources = intArrayOf(
    R.string.silent_video, R.string.choose_audio, R.string.media_empty,
    R.string.media_unreadable, R.string.media_no_tracks, R.string.media_no_space,
    R.string.not_enough_storage_space, R.string.read_media_failed,
    R.string.youtube_policy_message, R.string.invalid_link, R.string.webview_fallback_message,
    R.string.webview_unavailable, R.string.private_profile_posts_unavailable,
    R.string.profile_not_found, R.string.mp3_unsupported_format, R.string.vault_pin_six,
    R.string.vault_pin_mismatch, R.string.vault_pin_wrong, R.string.vault_recovery_wrong,
    R.string.vault_answers_short, R.string.storage_permission_required,
    R.string.vault_key_invalidated, R.string.download_failed, R.string.error_generic,
    R.string.player_error, R.string.whatsapp_open_failed, R.string.ringtone_permission,
    R.string.media_not_found, R.string.webview_url_blocked,
    R.string.processing_failed_friendly, R.string.processing_timeout_friendly,
)

// Match both complete messages and resource templates containing positional format arguments.
private fun matchesMessageTemplate(message: String, template: String): Boolean {
    if (message == template) return true
    val placeholders = Regex("%\\d+\\$[ds]")
    if (!placeholders.containsMatchIn(template)) return false
    val pattern = StringBuilder("^")
    var offset = 0
    placeholders.findAll(template).forEach { match ->
        pattern.append(Regex.escape(template.substring(offset, match.range.first)))
        pattern.append(if (match.value.endsWith('d')) "-?\\d+" else ".+?")
        offset = match.range.last + 1
    }
    pattern.append(Regex.escape(template.substring(offset))).append('$')
    return Regex(pattern.toString()).matches(message)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun formatUserFacingError(
    context: Context,
    rawMessage: String?,
    cause: Throwable? = null,
    fallbackRes: Int = R.string.processing_failed_friendly,
): String {
    val chain = mutableListOf<Throwable>()
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current = cause
    while (current != null && seen.add(current)) {
        chain += current
        current = current.cause
    }
    val messages = (listOfNotNull(rawMessage) + chain.mapNotNull { it.message })
        .map(String::trim).filter(String::isNotBlank)
    val message = rawMessage?.trim().orEmpty()
    if (chain.any { it is TimeoutException }) {
        return safeString(context, R.string.processing_timeout_friendly, "Processing took too long and was stopped. Try a shorter clip.")
    }
    if (messages.any { text ->
            listOf("ENOSPC", "No space", "Not enough storage").any { text.contains(it, ignoreCase = true) }
        }) {
        return safeString(context, R.string.media_no_space, "There is not enough free space to process this media.")
    }
    if (chain.any { it is VaultKeyInvalidatedException }) {
        return safeString(context, R.string.vault_key_invalidated, "Vault keys were invalidated. Reset Vault to start fresh.")
    }
    val youtubePolicy = runCatching { context.getString(R.string.youtube_policy_message) }.getOrNull()
    if (youtubePolicy != null && youtubePolicy in messages) return youtubePolicy
    if (chain.any { it is SecurityException }) {
        return safeString(context, R.string.storage_permission_required, "Storage permission is required to save media on this Android version.")
    }
    for (res in knownMessageResources) {
        val localized = runCatching { context.getString(res) }.getOrNull() ?: continue
        messages.firstOrNull { matchesMessageTemplate(it, localized) }?.let { return it }
    }
    val technical = Regex(
        "Exception|androidx\\.|java\\.|kotlin\\.|Codec|Muxer|HTTP\\s|errorCode|failed:|\\bat\\s+[\\w.$]+\\(|[\\w.$]+\\.(?:kt|java):\\d+|[a-z]+(?:\\.[a-z][\\w$]*){2,}",
        RegexOption.IGNORE_CASE,
    )
    if (message.isBlank() || chain.any { it is ExportException } || technical.containsMatchIn(message)) {
        runCatching { Log.w("ReelKitError", rawMessage, cause) }
        return safeString(context, fallbackRes, "Processing failed")
    }
    return message
}
