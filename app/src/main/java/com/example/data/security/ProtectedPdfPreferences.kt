package com.example.data.security

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Local security preferences for Password-Protected PDFs.
 * Stored in SharedPreferences under `allowBackup="false"`. Never stores passwords.
 */
object ProtectedPdfPreferences {

    private const val PREFS_NAME = "protected_pdf_security_prefs"
    private const val KEY_AUTO_LOCK_SECONDS = "auto_lock_seconds"
    private const val KEY_BIOMETRIC_MASTER_ENABLED = "biometric_master_enabled"
    private const val KEY_SCREENSHOT_PROTECTION = "screenshot_protection_enabled"
    private const val KEY_HIDE_RECENTS_PREVIEW = "hide_recents_preview_enabled"
    private const val KEY_HIDE_PROTECTED_THUMBNAILS = "hide_protected_thumbnails_enabled"

    const val DEFAULT_AUTO_LOCK_SECONDS = 60
    const val MIN_CUSTOM_AUTO_LOCK_SECONDS = 5
    const val MAX_CUSTOM_AUTO_LOCK_SECONDS = 1800

    val PRESET_TIMEOUTS_SECONDS = listOf(0, 15, 30, 60, 300)

    data class SettingsState(
        val autoLockSeconds: Int = DEFAULT_AUTO_LOCK_SECONDS,
        val biometricMasterEnabled: Boolean = true,
        val screenshotProtectionEnabled: Boolean = true,
        val hideRecentsPreviewEnabled: Boolean = true,
        val hideProtectedThumbnailsEnabled: Boolean = true
    ) {
        val autoLockLabel: String
            get() = formatTimeoutLabel(autoLockSeconds)
    }

    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureLoaded(context: Context): SettingsState {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    _state.value = SettingsState(
                        autoLockSeconds = prefs.getInt(KEY_AUTO_LOCK_SECONDS, DEFAULT_AUTO_LOCK_SECONDS).coerceIn(0, MAX_CUSTOM_AUTO_LOCK_SECONDS),
                        biometricMasterEnabled = prefs.getBoolean(KEY_BIOMETRIC_MASTER_ENABLED, true),
                        screenshotProtectionEnabled = prefs.getBoolean(KEY_SCREENSHOT_PROTECTION, true),
                        hideRecentsPreviewEnabled = prefs.getBoolean(KEY_HIDE_RECENTS_PREVIEW, true),
                        hideProtectedThumbnailsEnabled = prefs.getBoolean(KEY_HIDE_PROTECTED_THUMBNAILS, true)
                    )
                    initialized = true
                }
            }
        }
        return _state.value
    }

    fun setAutoLockSeconds(context: Context, seconds: Int) {
        val clamped = if (seconds <= 0) 0 else seconds.coerceIn(MIN_CUSTOM_AUTO_LOCK_SECONDS, MAX_CUSTOM_AUTO_LOCK_SECONDS)
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AUTO_LOCK_SECONDS, clamped).apply()
        _state.value = _state.value.copy(autoLockSeconds = clamped)
    }

    fun setBiometricMasterEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BIOMETRIC_MASTER_ENABLED, enabled).apply()
        _state.value = _state.value.copy(biometricMasterEnabled = enabled)
    }

    fun setScreenshotProtectionEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SCREENSHOT_PROTECTION, enabled).apply()
        _state.value = _state.value.copy(screenshotProtectionEnabled = enabled)
    }

    fun setHideRecentsPreviewEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_HIDE_RECENTS_PREVIEW, enabled).apply()
        _state.value = _state.value.copy(hideRecentsPreviewEnabled = enabled)
    }

    fun setHideProtectedThumbnailsEnabled(context: Context, enabled: Boolean) {
        ensureLoaded(context)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_HIDE_PROTECTED_THUMBNAILS, enabled).apply()
        _state.value = _state.value.copy(hideProtectedThumbnailsEnabled = enabled)
    }

    fun formatTimeoutLabel(seconds: Int): String = when {
        seconds <= 0 -> "Immediately"
        seconds < 60 -> "$seconds sec"
        seconds == 60 -> "1 minute"
        seconds % 60 == 0 -> "${seconds / 60} min"
        else -> "${seconds / 60}m ${seconds % 60}s"
    }

    internal fun resetForTesting() {
        initialized = false
        _state.value = SettingsState()
    }
}
