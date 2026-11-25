package com.example.update

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates FCM release push topic subscriptions (`app_updates`), release-tag
 * notification deduplication, and throttled active-foreground fallback update checks.
 */
object UpdatePushCoordinator {

    private const val TAG = "UpdatePushCoordinator"
    private const val PREFS_NAME = "pdf_aio_updater_prefs"
    private const val KEY_TOPIC_SUBSCRIBED = "fcm_topic_subscribed"
    private const val KEY_SUBSCRIBED_VERSION_CODE = "fcm_topic_subscribed_version_code"
    private const val KEY_LAST_NOTIFIED_TAG = "last_notified_release_tag"
    private const val KEY_LAST_FOREGROUND_CHECK_MS = "last_foreground_fallback_ms"

    const val TOPIC_APP_UPDATES = "app_updates"
    private const val DEFAULT_FALLBACK_INTERVAL_MS = 3 * 60 * 60 * 1000L // 3 hours

    enum class SubscriptionStatus {
        UNCONFIGURED_FIREBASE,
        PENDING,
        SUBSCRIBED,
        FAILED
    }

    private val _subscriptionStatus = MutableStateFlow(SubscriptionStatus.PENDING)
    val subscriptionStatus: StateFlow<SubscriptionStatus> = _subscriptionStatus.asStateFlow()

    /**
     * Returns true when FirebaseApp has valid google-services configuration bundled.
     */
    fun isFirebaseConfigured(context: Context): Boolean {
        return try {
            FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Deterministically subscribes BOTH fresh installs and existing app installations
     * (whenever versionCode changes or subscription wasn't previously confirmed) to the
     * `app_updates` FCM topic. Safe no-op if google-services.json is absent.
     */
    fun ensureTopicSubscribed(
        context: Context,
        forceRetry: Boolean = false,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val alreadySubscribed = prefs.getBoolean(KEY_TOPIC_SUBSCRIBED, false)
        val subscribedCode = prefs.getInt(KEY_SUBSCRIBED_VERSION_CODE, -1)

        if (!isFirebaseConfigured(context)) {
            _subscriptionStatus.value = SubscriptionStatus.UNCONFIGURED_FIREBASE
            Log.i(TAG, "FCM skipped: google-services.json not bundled yet. Using GitHub fallback checks.")
            return
        }

        if (!forceRetry && alreadySubscribed && subscribedCode == currentVersionCode) {
            _subscriptionStatus.value = SubscriptionStatus.SUBSCRIBED
            return
        }

        try {
            FirebaseMessaging.getInstance()
                .subscribeToTopic(TOPIC_APP_UPDATES)
                .addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        markTopicSubscribed(context, currentVersionCode)
                        _subscriptionStatus.value = SubscriptionStatus.SUBSCRIBED
                        Log.i(TAG, "Subscribed to FCM topic '$TOPIC_APP_UPDATES' (vCode=$currentVersionCode)")
                    } else {
                        _subscriptionStatus.value = SubscriptionStatus.FAILED
                        Log.w(TAG, "Failed subscribing to FCM topic '$TOPIC_APP_UPDATES'", task.exception)
                    }
                }
        } catch (t: Throwable) {
            _subscriptionStatus.value = SubscriptionStatus.FAILED
            Log.w(TAG, "Unable to invoke FirebaseMessaging.subscribeToTopic", t)
        }
    }

    internal fun markTopicSubscribed(
        context: Context,
        versionCode: Int = BuildConfig.VERSION_CODE
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TOPIC_SUBSCRIBED, true)
            .putInt(KEY_SUBSCRIBED_VERSION_CODE, versionCode)
            .apply()
    }

    internal fun needsSubscriptionSync(
        context: Context,
        currentVersionCode: Int = BuildConfig.VERSION_CODE
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val subscribed = prefs.getBoolean(KEY_TOPIC_SUBSCRIBED, false)
        val code = prefs.getInt(KEY_SUBSCRIBED_VERSION_CODE, -1)
        return !subscribed || code != currentVersionCode
    }

    /**
     * Prevents duplicate notifications for the same release tag/version across
     * FCM push messages, alarms, and periodic checks.
     */
    fun shouldNotifyRelease(
        context: Context,
        remoteVersion: String,
        currentVersion: String = BuildConfig.VERSION_NAME,
        remoteCode: Int = 0,
        currentCode: Int = BuildConfig.VERSION_CODE
    ): Boolean {
        val isNewer = VersionComparator.isNewer(
            remoteVersion = remoteVersion,
            currentVersion = currentVersion,
            remoteCode = remoteCode,
            currentCode = currentCode
        )
        if (!isNewer) return false

        val normalizedTag = normalizeTag(remoteVersion)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastNotified = prefs.getString(KEY_LAST_NOTIFIED_TAG, "") ?: ""
        return normalizedTag.isNotEmpty() && !lastNotified.equals(normalizedTag, ignoreCase = true)
    }

    fun recordReleaseNotified(context: Context, remoteVersion: String) {
        val normalizedTag = normalizeTag(remoteVersion)
        if (normalizedTag.isEmpty()) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_NOTIFIED_TAG, normalizedTag)
            .apply()
    }

    fun shouldRunForegroundFallback(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        minIntervalMs: Long = DEFAULT_FALLBACK_INTERVAL_MS
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_LAST_FOREGROUND_CHECK_MS, 0L)
        if (nowMs - lastCheck < minIntervalMs) return false
        prefs.edit().putLong(KEY_LAST_FOREGROUND_CHECK_MS, nowMs).apply()
        return true
    }

    /**
     * Parses a release push data payload pushed by GitHub Actions HTTP v1 workflow.
     */
    fun parseReleaseFromPayload(data: Map<String, String>): AppReleaseInfo? {
        val versionName = (data["version_name"] ?: data["tag_name"] ?: "")
            .trim()
            .removePrefix("v")
            .removePrefix("V")
        if (versionName.isBlank()) return null

        val downloadUrl = (data["download_url"] ?: "").trim()
        if (!downloadUrl.startsWith("https://", ignoreCase = true)) return null

        val versionCode = data["version_code"]?.toIntOrNull() ?: 0
        val releaseTitle = data["release_title"]?.takeIf { it.isNotBlank() } ?: "PDF (AIO) v$versionName"
        val releaseNotes = data["release_notes"]?.takeIf { it.isNotBlank() }
            ?: "New update ready to download from GitHub Releases."
        val apkFileName = data["apk_file_name"]?.takeIf { it.isNotBlank() }
            ?: "pdf_aio_v$versionName.apk"
        val apkSize = data["apk_size"]?.toLongOrNull() ?: 0L
        val publishedAt = data["published_at"] ?: ""
        val htmlUrl = data["html_url"] ?: ""

        return AppReleaseInfo(
            versionName = versionName,
            versionCode = versionCode,
            releaseTitle = releaseTitle,
            releaseNotes = releaseNotes,
            downloadUrl = downloadUrl,
            apkFileName = apkFileName,
            apkSize = apkSize,
            publishedAt = publishedAt,
            htmlUrl = htmlUrl
        )
    }

    private fun normalizeTag(version: String): String {
        return version.trim().removePrefix("v").removePrefix("V")
    }
}
