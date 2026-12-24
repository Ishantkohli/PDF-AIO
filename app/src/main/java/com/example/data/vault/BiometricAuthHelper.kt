package com.example.data.vault

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Biometric + Device PIN / Pattern / Password authentication helper for Private Document Vault.
 */
object BiometricAuthHelper {

    enum class AuthAvailability {
        READY,
        NO_SECURITY_CONFIGURED,
        HARDWARE_UNAVAILABLE
    }

    private val allowedAuthenticatorsCompat: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }

    fun checkAvailability(context: Context): AuthAvailability {
        val manager = BiometricManager.from(context)
        val status = manager.canAuthenticate(allowedAuthenticatorsCompat)
        return when (status) {
            BiometricManager.BIOMETRIC_SUCCESS -> AuthAvailability.READY
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km?.isDeviceSecure == true) AuthAvailability.READY else AuthAvailability.NO_SECURITY_CONFIGURED
            }
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> {
                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                if (km?.isDeviceSecure == true) AuthAvailability.READY else AuthAvailability.HARDWARE_UNAVAILABLE
            }
            else -> AuthAvailability.HARDWARE_UNAVAILABLE
        }
    }

    enum class CryptoAuthError {
        CANCELED,
        LOCKOUT,
        HARDWARE_UNAVAILABLE,
        NOT_ENROLLED,
        KEY_INVALIDATED,
        FAILED
    }

    private val cryptoAllowedAuthenticators: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            // API 24-29: CryptoObject strictly requires BIOMETRIC_STRONG (no device credential fallback).
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        }

    fun checkCryptoAvailability(context: Context): AuthAvailability {
        val manager = BiometricManager.from(context)
        return when (manager.canAuthenticate(cryptoAllowedAuthenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS -> AuthAvailability.READY
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> AuthAvailability.NO_SECURITY_CONFIGURED
            else -> AuthAvailability.HARDWARE_UNAVAILABLE
        }
    }

    /**
     * Authenticates a user for a hardware-bound [BiometricPrompt.CryptoObject].
     * Never silently downgrades security: on API 24–29 it uses strictly BIOMETRIC_STRONG
     * with a negative button fallback to manual password entry.
     */
    fun authenticateWithCryptoObject(
        activity: FragmentActivity,
        cryptoObject: BiometricPrompt.CryptoObject,
        title: String,
        subtitle: String,
        negativeButtonText: String = "Use password",
        onSuccess: (BiometricPrompt.CryptoObject?) -> Unit,
        onError: (CryptoAuthError, String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onSuccess(result.cryptoObject)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                val mapped = when (errorCode) {
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                    BiometricPrompt.ERROR_CANCELED -> CryptoAuthError.CANCELED
                    BiometricPrompt.ERROR_LOCKOUT,
                    BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> CryptoAuthError.LOCKOUT
                    BiometricPrompt.ERROR_NO_BIOMETRICS,
                    BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL -> CryptoAuthError.NOT_ENROLLED
                    BiometricPrompt.ERROR_HW_NOT_PRESENT,
                    BiometricPrompt.ERROR_HW_UNAVAILABLE -> CryptoAuthError.HARDWARE_UNAVAILABLE
                    else -> CryptoAuthError.FAILED
                }
                onError(mapped, errString.toString())
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setConfirmationRequired(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(cryptoAllowedAuthenticators)
        } else {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            builder.setNegativeButtonText(negativeButtonText)
        }

        try {
            prompt.authenticate(builder.build(), cryptoObject)
        } catch (e: Exception) {
            onError(CryptoAuthError.FAILED, "Biometric authentication could not be started.")
        }
    }

    @Suppress("DEPRECATION")
    fun authenticate(
        activity: FragmentActivity,
        title: String = "Unlock Private Document Vault",
        subtitle: String = "Verify with fingerprint, face, or device PIN",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                    errorCode != BiometricPrompt.ERROR_CANCELED
                ) {
                    onError(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                onError("Authentication not recognized. Try again.")
            }
        }

        val prompt = BiometricPrompt(activity, executor, callback)
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(allowedAuthenticatorsCompat)
        } else {
            // Required for API 24-29 when supporting both Biometric + Device PIN/Password
            builder.setDeviceCredentialAllowed(true)
        }

        try {
            prompt.authenticate(builder.build())
        } catch (e: Exception) {
            onError(e.localizedMessage ?: "Biometric prompt unavailable on this device.")
        }
    }
}
