package com.example.data.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-document biometric quick-unlock credential store backed by a dedicated
 * authentication-bound Android Keystore AES-256-GCM key (`pdf_aio_protected_unlock_bio_v1`).
 *
 * Security invariants:
 * - Never stores plaintext passwords anywhere on disk.
 * - Uses AES/GCM/NoPadding with randomized IVs and per-document AAD binding.
 * - Requires user authentication (BIOMETRIC_STRONG + DEVICE_CREDENTIAL on API 30+,
 *   strictly BIOMETRIC_STRONG on API 24–29 because CryptoObject forbids device credential fallback).
 * - Invalidates the key automatically when biometric enrollment changes.
 * - Never deletes saved credentials on transient errors (cancel, lockout, hardware busy).
 * - Exposes an injectable [KeystoreBridge] solely for fast JVM unit testing.
 */
object ProtectedPdfKeystoreStore {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "pdf_aio_protected_unlock_bio_v1"
    private const val PREFS_NAME = "protected_pdf_credentials"
    private const val KEY_PREFIX = "cred_"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    enum class HardwareSecurityLevel {
        STRONGBOX,
        TEE,
        SOFTWARE_OR_UNKNOWN
    }

    data class SavedCredentialMeta(
        val docKeyHash: String,
        val displayLabel: String,
        val createdAtMs: Long,
        val lastUsedAtMs: Long,
        val isHardwareBacked: Boolean
    )

    interface KeystoreBridge {
        fun getOrCreateSecretKey(): SecretKey
        fun recreateSecretKey(): SecretKey
        fun getHardwareSecurityLevel(secretKey: SecretKey): HardwareSecurityLevel
    }

    private val defaultBridge = object : KeystoreBridge {
        override fun getOrCreateSecretKey(): SecretKey {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            return generateKey()
        }

        override fun recreateSecretKey(): SecretKey {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                runCatching { ks.deleteEntry(KEY_ALIAS) }
            }
            return generateKey()
        }

        override fun getHardwareSecurityLevel(secretKey: SecretKey): HardwareSecurityLevel {
            return runCatching {
                val factory = SecretKeyFactory.getInstance(secretKey.algorithm, ANDROID_KEYSTORE)
                val info = factory.getKeySpec(secretKey, KeyInfo::class.java) as? KeyInfo
                    ?: return@runCatching HardwareSecurityLevel.SOFTWARE_OR_UNKNOWN
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    when (info.securityLevel) {
                        KeyProperties.SECURITY_LEVEL_STRONGBOX -> HardwareSecurityLevel.STRONGBOX
                        KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> HardwareSecurityLevel.TEE
                        else -> HardwareSecurityLevel.SOFTWARE_OR_UNKNOWN
                    }
                } else {
                    @Suppress("DEPRECATION")
                    if (info.isInsideSecureHardware) HardwareSecurityLevel.TEE
                    else HardwareSecurityLevel.SOFTWARE_OR_UNKNOWN
                }
            }.getOrDefault(HardwareSecurityLevel.SOFTWARE_OR_UNKNOWN)
        }

        private fun generateKey(): SecretKey {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val builder = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setUserAuthenticationParameters(
                    0,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setUserAuthenticationValidityDurationSeconds(-1)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    builder.setIsStrongBoxBacked(true)
                    return generateWithSpec(generator, builder.build())
                }
                builder.setIsStrongBoxBacked(false)
            }
            return generateWithSpec(generator, builder.build())
        }

        private fun generateWithSpec(generator: KeyGenerator, spec: KeyGenParameterSpec): SecretKey {
            generator.init(spec)
            return generator.generateKey()
        }
    }

    @Volatile
    private var bridge: KeystoreBridge = defaultBridge

    internal fun setBridgeForTesting(custom: KeystoreBridge?) {
        bridge = custom ?: defaultBridge
    }

    /**
     * Computes a deterministic SHA-256 document identifier hash from canonical file path
     * or URI fallback so raw filesystem paths are not stored as SharedPreferences keys.
     */
    fun computeDocKeyHash(filePathOrUri: String): String {
        val normalized = runCatching {
            val f = File(filePathOrUri)
            if (filePathOrUri.startsWith("/")) f.canonicalPath else filePathOrUri.trim()
        }.getOrDefault(filePathOrUri.trim())
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun probeHardwareSecurity(): HardwareSecurityLevel {
        return runCatching {
            bridge.getHardwareSecurityLevel(bridge.getOrCreateSecretKey())
        }.getOrDefault(HardwareSecurityLevel.SOFTWARE_OR_UNKNOWN)
    }

    /**
     * Initializes an encryption Cipher bound to user authentication.
     * Throws [KeyPermanentlyInvalidatedException] if biometrics changed; caller can recreate key.
     */
    fun createEncryptCipher(context: Context): Result<Cipher> {
        return try {
            val key = bridge.getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            Result.success(cipher)
        } catch (_: KeyPermanentlyInvalidatedException) {
            clearAllCredentials(context)
            runCatching {
                val freshKey = bridge.recreateSecretKey()
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, freshKey)
                cipher
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Initializes a decryption Cipher for a saved credential using its stored IV.
     * If the Keystore key was permanently invalidated (e.g., new fingerprint added),
     * clears the invalidated credentials and returns failure with [KeyPermanentlyInvalidatedException].
     */
    fun createDecryptCipher(context: Context, docKeyHash: String): Result<Cipher> {
        val json = readCredentialJson(context, docKeyHash)
            ?: return Result.failure(IllegalStateException("No saved biometric unlock found for this PDF."))
        val ivBase64 = json.optString("iv", "")
        if (ivBase64.isBlank()) {
            removeCredentialByHash(context, docKeyHash)
            return Result.failure(IllegalStateException("Saved biometric unlock entry was incomplete and removed."))
        }
        return try {
            val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
            val key = bridge.getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            Result.success(cipher)
        } catch (invalid: KeyPermanentlyInvalidatedException) {
            // Key can never decrypt any existing ciphertext again; clear unusable entries safely.
            clearAllCredentials(context)
            runCatching { bridge.recreateSecretKey() }
            Result.failure(invalid)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Encrypts [exactPassword] with an already-authenticated [authenticatedCipher] and stores
     * only the IV + ciphertext + non-sensitive metadata.
     */
    fun saveCredential(
        context: Context,
        docKeyHash: String,
        displayLabel: String,
        exactPassword: String,
        authenticatedCipher: Cipher
    ): Result<SavedCredentialMeta> {
        return try {
            authenticatedCipher.updateAAD(docKeyHash.toByteArray(Charsets.UTF_8))
            val pwBytes = exactPassword.toByteArray(Charsets.UTF_8)
            val ciphertext = try {
                authenticatedCipher.doFinal(pwBytes)
            } finally {
                pwBytes.fill(0)
            }
            val iv = authenticatedCipher.iv ?: error("Missing GCM IV")
            val now = System.currentTimeMillis()
            val isHw = runCatching {
                bridge.getHardwareSecurityLevel(bridge.getOrCreateSecretKey()) != HardwareSecurityLevel.SOFTWARE_OR_UNKNOWN
            }.getOrDefault(false)

            val payload = JSONObject().apply {
                put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                put("ct", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                put("label", displayLabel.take(120))
                put("createdAt", now)
                put("lastUsedAt", now)
                put("hw", isHw)
            }
            prefs(context).edit().putString("$KEY_PREFIX$docKeyHash", payload.toString()).apply()
            Result.success(
                SavedCredentialMeta(
                    docKeyHash = docKeyHash,
                    displayLabel = displayLabel.take(120),
                    createdAtMs = now,
                    lastUsedAtMs = now,
                    isHardwareBacked = isHw
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Decrypts a saved credential with an already-authenticated [authenticatedCipher].
     * Caller MUST use the returned string immediately and never persist or log it.
     */
    fun decryptCredential(
        context: Context,
        docKeyHash: String,
        authenticatedCipher: Cipher
    ): Result<String> {
        val json = readCredentialJson(context, docKeyHash)
            ?: return Result.failure(IllegalStateException("Saved unlock no longer exists."))
        return try {
            val ctBytes = Base64.decode(json.getString("ct"), Base64.NO_WRAP)
            authenticatedCipher.updateAAD(docKeyHash.toByteArray(Charsets.UTF_8))
            val plainBytes = authenticatedCipher.doFinal(ctBytes)
            val decoded = try {
                String(plainBytes, Charsets.UTF_8)
            } finally {
                plainBytes.fill(0)
            }
            recordLastUsed(context, docKeyHash)
            Result.success(decoded)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun hasCredential(context: Context, filePathOrUri: String): Boolean {
        val hash = computeDocKeyHash(filePathOrUri)
        return prefs(context).contains("$KEY_PREFIX$hash")
    }

    fun hasCredentialByHash(context: Context, docKeyHash: String): Boolean {
        return prefs(context).contains("$KEY_PREFIX$docKeyHash")
    }

    fun listCredentials(context: Context): List<SavedCredentialMeta> {
        val all = prefs(context).all
        val out = mutableListOf<SavedCredentialMeta>()
        for ((k, v) in all) {
            if (!k.startsWith(KEY_PREFIX)) continue
            val raw = v as? String ?: continue
            val hash = k.removePrefix(KEY_PREFIX)
            runCatching {
                val obj = JSONObject(raw)
                SavedCredentialMeta(
                    docKeyHash = hash,
                    displayLabel = obj.optString("label", "Protected PDF"),
                    createdAtMs = obj.optLong("createdAt", 0L),
                    lastUsedAtMs = obj.optLong("lastUsedAt", 0L),
                    isHardwareBacked = obj.optBoolean("hw", false)
                )
            }.getOrNull()?.let { out.add(it) }
        }
        return out.sortedByDescending { it.lastUsedAtMs }
    }

    fun recordLastUsed(context: Context, docKeyHash: String) {
        val obj = readCredentialJson(context, docKeyHash) ?: return
        obj.put("lastUsedAt", System.currentTimeMillis())
        prefs(context).edit().putString("$KEY_PREFIX$docKeyHash", obj.toString()).apply()
    }

    fun removeCredential(context: Context, filePathOrUri: String) {
        removeCredentialByHash(context, computeDocKeyHash(filePathOrUri))
    }

    fun removeCredentialByHash(context: Context, docKeyHash: String) {
        prefs(context).edit().remove("$KEY_PREFIX$docKeyHash").apply()
    }

    fun clearAllCredentials(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun readCredentialJson(context: Context, docKeyHash: String): JSONObject? {
        val raw = prefs(context).getString("$KEY_PREFIX$docKeyHash", null) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
