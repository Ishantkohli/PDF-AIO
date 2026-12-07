package com.example.update

import android.util.Log
import com.example.BuildConfig
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Receives high-priority Firebase Cloud Messaging broadcasts on topic `app_updates`
 * triggered automatically when a new GitHub Release is published.
 * Works when the app is in foreground, backgrounded, or woken from terminated state via high-priority FCM.
 */
class UpdateFcmService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed; re-ensuring subscription to topic '${UpdatePushCoordinator.TOPIC_APP_UPDATES}'")
        UpdatePushCoordinator.ensureTopicSubscribed(applicationContext, forceRetry = true)
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val data = remoteMessage.data
        Log.i(TAG, "FCM update push received from=${remoteMessage.from}, keys=${data.keys}")

        val parsed = UpdatePushCoordinator.parseReleaseFromPayload(data)
        if (parsed != null) {
            if (UpdatePushCoordinator.shouldNotifyRelease(
                    context = applicationContext,
                    remoteVersion = parsed.versionName,
                    currentVersion = BuildConfig.VERSION_NAME,
                    remoteCode = parsed.versionCode,
                    currentCode = BuildConfig.VERSION_CODE
                )
            ) {
                UpdateNotificationHelper.showUpdateNotification(applicationContext, parsed)
                UpdatePushCoordinator.recordReleaseNotified(applicationContext, parsed.versionName)
            } else {
                Log.d(TAG, "Ignoring FCM release v${parsed.versionName}: already up-to-date or notified")
            }
            return
        }

        // Fallback if a minimal notification/data ping was sent without asset URL
        serviceScope.launch {
            UpdateManager.checkForUpdates(
                context = applicationContext,
                customOwner = UpdateManager.DEFAULT_GITHUB_OWNER,
                customRepo = UpdateManager.DEFAULT_GITHUB_REPO
            )
        }
    }

    companion object {
        private const val TAG = "UpdateFcmService"
    }
}
