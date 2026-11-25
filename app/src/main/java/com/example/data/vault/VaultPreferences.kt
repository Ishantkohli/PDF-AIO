package com.example.data.vault

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists Private Document Vault session & auto-lock preferences locally.
 */
object VaultPreferences {
    private const val PREFS_NAME = "private_vault_prefs"
    private const val KEY_AUTO_LOCK_SECONDS = "vault_auto_lock_seconds"
    private const val KEY_HIDE_PREVIEWS = "vault_hide_previews"

    const val AUTO_LOCK_IMMEDIATE = 0
    const val AUTO_LOCK_ONE_MINUTE = 60
    const val AUTO_LOCK_FIVE_MINUTES = 300

    private val _autoLockSeconds = MutableStateFlow(AUTO_LOCK_ONE_MINUTE)
    val autoLockSeconds: StateFlow<Int> = _autoLockSeconds.asStateFlow()

    fun initialize(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _autoLockSeconds.value = prefs.getInt(KEY_AUTO_LOCK_SECONDS, AUTO_LOCK_ONE_MINUTE)
    }

    fun getAutoLockSeconds(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val value = prefs.getInt(KEY_AUTO_LOCK_SECONDS, AUTO_LOCK_ONE_MINUTE)
        _autoLockSeconds.value = value
        return value
    }

    fun setAutoLockSeconds(context: Context, seconds: Int) {
        val clamped = when (seconds) {
            AUTO_LOCK_IMMEDIATE, AUTO_LOCK_ONE_MINUTE, AUTO_LOCK_FIVE_MINUTES -> seconds
            else -> seconds.coerceIn(0, 900)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_AUTO_LOCK_SECONDS, clamped)
            .apply()
        _autoLockSeconds.value = clamped
    }

    fun shouldHidePreviews(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_PREVIEWS, true)
}
