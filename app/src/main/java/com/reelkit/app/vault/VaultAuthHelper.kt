package com.reelkit.app.vault

import android.content.Context
import android.os.Build
import android.security.keystore.UserNotAuthenticatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.reelkit.app.R
import com.reelkit.app.ads.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Runs [block] and handles auth-bound Keystore exceptions consistently across Vault, Library, and Link Saver:
 * - Prompts Biometric/Device-Credential authentication on [UserNotAuthenticatedException] and retries once.
 * - Surfaces a clear localized recovery message on [VaultKeyInvalidatedException].
 */
suspend fun <T> runWithVaultAuth(
    context: Context,
    onBiometricStateChanged: ((Boolean) -> Unit)? = null,
    block: suspend () -> T,
): T {
    return try {
        block()
    } catch (_: UserNotAuthenticatedException) {
        val hostActivity = context.findActivity() as? FragmentActivity
            ?: throw IllegalStateException(context.getString(R.string.vault_auth_required))
        val authed = withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                onBiometricStateChanged?.invoke(true)
                val prompt = BiometricPrompt(
                    hostActivity,
                    ContextCompat.getMainExecutor(context),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            onBiometricStateChanged?.invoke(false)
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            onBiometricStateChanged?.invoke(false)
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                )
                val infoBuilder = BiometricPrompt.PromptInfo.Builder()
                    .setTitle(context.getString(R.string.vault))
                    .setSubtitle(context.getString(R.string.vault_auth_required))
                if (Build.VERSION.SDK_INT >= 30) {
                    infoBuilder.setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    infoBuilder.setDeviceCredentialAllowed(true)
                }
                prompt.authenticate(infoBuilder.build())
            }
        }
        if (!authed) throw IllegalStateException(context.getString(R.string.vault_auth_required))
        try {
            block()
        } catch (t: Throwable) {
            if (VaultCrypto.isKeyInvalidated(t)) {
                throw IllegalStateException(context.getString(R.string.vault_key_invalidated), t)
            }
            throw t
        }
    } catch (t: Throwable) {
        if (VaultCrypto.isKeyInvalidated(t)) {
            throw IllegalStateException(context.getString(R.string.vault_key_invalidated), t)
        }
        throw t
    }
}
