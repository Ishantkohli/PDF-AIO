package com.example.data

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Represents a user-authored feedback draft saved locally on-device.
 */
data class FeedbackDraft(
    val id: String,
    val name: String,
    val problemsFaced: String,
    val updateSuggestion: String,
    val appSuggestion: String,
    val updatedAtMillis: Long,
    val appVersion: String = BuildConfig.VERSION_NAME,
    val deliveryStatus: String = STATUS_LOCAL_DRAFT
) {
    fun hasFeedbackBody(): Boolean {
        return problemsFaced.isNotBlank() || updateSuggestion.isNotBlank() || appSuggestion.isNotBlank()
    }

    companion object {
        const val STATUS_LOCAL_DRAFT = "LOCAL_DRAFT"
        const val STATUS_SENT = "SENT"
        const val STATUS_SEND_FAILED = "SEND_FAILED"
    }
}

/**
 * Structured feedback dispatch result so UI never reports false remote success
 * when offline or when HTTP submission fails.
 */
data class FeedbackDispatchResult(
    val remoteDelivered: Boolean,
    val savedLocally: Boolean,
    val draft: FeedbackDraft?,
    val statusCode: Int = 0,
    val errorMessage: String? = null,
    val isOffline: Boolean = false
)

/**
 * Feedback submission & local draft manager for PDF (AIO).
 *
 * Saves every submission locally as a structured draft in SharedPreferences (`user_feedback_records`)
 * before attempting HTTPS delivery to the developer feedback form endpoints (`shipmyform.com` with
 * automatic `formsubmit.co/ajax` fallback if blocked by HTTP 403/4xx), and reports true HTTP
 * status + offline state back to the UI so failed or offline submissions never masquerade as sent.
 */
object FeedbackDispatcher {
    private const val TAG = "FeedbackDispatcher"
    private const val PREFS_NAME = "user_feedback_records"
    private const val KEY_DRAFTS_JSON = "feedback_drafts_v2"
    const val DEVELOPER_EMAIL = "ishantkohlikohli@gmail.com"
    const val DEVELOPER_ORIGIN = "https://ishantkohli.github.io"
    const val DEVELOPER_REFERER = "https://ishantkohli.github.io/Web/"
    const val SHIPMYFORM_ENDPOINT = "https://shipmyform.com/to/ishantkohlikohli@gmail.com"
    const val FORMSUBMIT_AJAX_ENDPOINT = "https://formsubmit.co/ajax/ishantkohlikohli@gmail.com"
    private const val MOBILE_BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    const val OFFLINE_ERROR_MESSAGE =
        "Your Wi-Fi or net is offline. Please enable Wi-Fi or mobile internet to send feedback."

    /**
     * Checks whether the device currently has an active Wi-Fi, cellular, Ethernet, or VPN
     * transport with internet capability.
     */
    fun isNetworkAvailable(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val hasTransport = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            hasInternet && hasTransport
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query ConnectivityManager state", e)
            false
        }
    }

    /**
     * Submits feedback remotely and saves local backup draft. Returns `true` ONLY if
     * HTTP delivery actually succeeded (2xx).
     */
    suspend fun dispatchFeedback(
        context: Context,
        name: String,
        problemsFaced: String,
        updateSuggestion: String,
        appSuggestion: String
    ): Boolean {
        return dispatchFeedbackWithResult(
            context = context,
            name = name,
            problemsFaced = problemsFaced,
            updateSuggestion = updateSuggestion,
            appSuggestion = appSuggestion
        ).remoteDelivered
    }

    /**
     * Dispatches feedback with complete delivery telemetry and local draft persistence.
     * [httpPoster] allows deterministic testing in JVM/Robolectric without hitting external hosts.
     * [networkChecker] allows deterministic offline/online testing.
     */
    suspend fun dispatchFeedbackWithResult(
        context: Context,
        name: String,
        problemsFaced: String,
        updateSuggestion: String,
        appSuggestion: String,
        existingDraftId: String? = null,
        httpPoster: (suspend (endpoint: String, payload: Map<String, String>) -> Pair<Int, String?>)? = null,
        networkChecker: (Context) -> Boolean = ::isNetworkAvailable
    ): FeedbackDispatchResult = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        val cleanProblems = problemsFaced.trim()
        val cleanUpdate = updateSuggestion.trim()
        val cleanApp = appSuggestion.trim()

        if (cleanProblems.isEmpty() && cleanUpdate.isEmpty() && cleanApp.isEmpty()) {
            return@withContext FeedbackDispatchResult(
                remoteDelivered = false,
                savedLocally = false,
                draft = null,
                errorMessage = "Please enter a problem report, update idea, or app feedback before submitting."
            )
        }

        val initialSave = saveDraft(
            context = context,
            name = cleanName,
            problemsFaced = cleanProblems,
            updateSuggestion = cleanUpdate,
            appSuggestion = cleanApp,
            existingDraftId = existingDraftId,
            deliveryStatus = FeedbackDraft.STATUS_LOCAL_DRAFT
        )
        val savedDraft = initialSave.getOrNull()

        if (!networkChecker(context)) {
            return@withContext FeedbackDispatchResult(
                remoteDelivered = false,
                savedLocally = savedDraft != null,
                draft = savedDraft,
                statusCode = 0,
                errorMessage = OFFLINE_ERROR_MESSAGE,
                isOffline = true
            )
        }

        val senderName = cleanName.ifBlank { "PDF (AIO) User" }
        val problemsText = cleanProblems.ifBlank { "None reported" }
        val updateText = cleanUpdate.ifBlank { "None reported" }
        val appText = cleanApp.ifBlank { "None reported" }
        val subjectText = "PDF (AIO) v${BuildConfig.VERSION_NAME} Feedback"
        val combinedMessage = buildString {
            appendLine("Sender: $senderName")
            appendLine("App Version: v${BuildConfig.VERSION_NAME}")
            appendLine()
            appendLine("Problems Faced:")
            appendLine(problemsText)
            appendLine()
            appendLine("Suggestions for Next Update:")
            appendLine(updateText)
            appendLine()
            appendLine("General App Feedback:")
            appendLine(appText)
        }

        val payload = linkedMapOf(
            "subject" to subjectText,
            "_subject" to subjectText,
            "name" to senderName,
            "problems_faced" to problemsText,
            "update_suggestion" to updateText,
            "app_suggestion" to appText,
            "app_version" to BuildConfig.VERSION_NAME,
            "message" to combinedMessage,
            "_gotcha" to ""
        )

        var detectedOffline = false
        val (statusCode, failureReason) = if (httpPoster != null) {
            try {
                val primaryResult = httpPoster.invoke(SHIPMYFORM_ENDPOINT, payload)
                if (primaryResult.first in 200..299) {
                    primaryResult
                } else {
                    val fallbackResult = httpPoster.invoke(FORMSUBMIT_AJAX_ENDPOINT, payload)
                    if (fallbackResult.first in 200..299) fallbackResult else fallbackResult
                }
            } catch (e: Exception) {
                detectedOffline = isOfflineException(e)
                0 to (e.localizedMessage ?: OFFLINE_ERROR_MESSAGE)
            }
        } else {
            val primaryAttempt = postShipMyFormHttps(payload)
            if (primaryAttempt.statusCode in 200..299) {
                primaryAttempt.statusCode to null
            } else {
                if (primaryAttempt.isOffline) detectedOffline = true
                Log.w(TAG, "Primary feedback relay returned HTTP ${primaryAttempt.statusCode}; trying fallback endpoint.")
                val fallbackAttempt = postFormSubmitAjaxHttps(payload)
                if (fallbackAttempt.statusCode in 200..299) {
                    fallbackAttempt.statusCode to null
                } else {
                    if (fallbackAttempt.isOffline && primaryAttempt.isOffline) {
                        detectedOffline = true
                    } else if (fallbackAttempt.isOffline && primaryAttempt.statusCode == 0) {
                        detectedOffline = true
                    }
                    fallbackAttempt.statusCode to (fallbackAttempt.errorMessage ?: primaryAttempt.errorMessage)
                }
            }
        }

        val delivered = statusCode in 200..299
        val finalStatus = when {
            delivered -> FeedbackDraft.STATUS_SENT
            detectedOffline -> FeedbackDraft.STATUS_LOCAL_DRAFT
            else -> FeedbackDraft.STATUS_SEND_FAILED
        }
        val finalDraft = if (savedDraft != null) {
            saveDraft(
                context = context,
                name = savedDraft.name,
                problemsFaced = savedDraft.problemsFaced,
                updateSuggestion = savedDraft.updateSuggestion,
                appSuggestion = savedDraft.appSuggestion,
                existingDraftId = savedDraft.id,
                deliveryStatus = finalStatus
            ).getOrDefault(savedDraft.copy(deliveryStatus = finalStatus))
        } else {
            null
        }

        FeedbackDispatchResult(
            remoteDelivered = delivered,
            savedLocally = finalDraft != null,
            draft = finalDraft,
            statusCode = statusCode,
            errorMessage = if (delivered) null else (failureReason ?: "Server returned HTTP $statusCode"),
            isOffline = !delivered && detectedOffline
        )
    }

    private data class HttpAttemptResult(
        val statusCode: Int,
        val errorMessage: String?,
        val isOffline: Boolean = false
    )

    private fun postShipMyFormHttps(payload: Map<String, String>): HttpAttemptResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(SHIPMYFORM_ENDPOINT)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000
                readTimeout = 12000
                doOutput = true
                instanceFollowRedirects = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                setRequestProperty("Accept", "application/json, text/html, application/xhtml+xml, */*;q=0.8")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Origin", DEVELOPER_ORIGIN)
                setRequestProperty("Referer", DEVELOPER_REFERER)
                setRequestProperty("User-Agent", MOBILE_BROWSER_UA)
            }

            val encodedBody = payload.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }

            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(encodedBody)
                writer.flush()
            }

            val code = connection.responseCode
            val responseText = readConnectionBody(connection, isError = code >= 400)
            when {
                code in 200..299 && !looksLikeBotChallenge(responseText) -> {
                    HttpAttemptResult(statusCode = code, errorMessage = null)
                }
                code in listOf(301, 302, 303, 307, 308) -> {
                    val location = connection.getHeaderField("Location").orEmpty()
                    if (location.isNotBlank() &&
                        !location.contains("error", ignoreCase = true) &&
                        !location.contains("403", ignoreCase = true)
                    ) {
                        HttpAttemptResult(statusCode = 200, errorMessage = null)
                    } else {
                        HttpAttemptResult(
                            statusCode = code,
                            errorMessage = "Remote delivery failed (HTTP $code: ${connection.responseMessage ?: "Redirect"})"
                        )
                    }
                }
                else -> {
                    HttpAttemptResult(
                        statusCode = code,
                        errorMessage = "Remote delivery failed (HTTP $code: ${connection.responseMessage ?: "Error"})"
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "ShipMyForm HTTPS submission failed: ${e.javaClass.simpleName}")
            val offline = isOfflineException(e)
            HttpAttemptResult(
                statusCode = 0,
                errorMessage = if (offline) OFFLINE_ERROR_MESSAGE else (e.localizedMessage ?: "Unable to reach feedback server"),
                isOffline = offline
            )
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Exception) {}
        }
    }

    private fun postFormSubmitAjaxHttps(payload: Map<String, String>): HttpAttemptResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(FORMSUBMIT_AJAX_ENDPOINT)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 15000
                doOutput = true
                instanceFollowRedirects = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Origin", DEVELOPER_ORIGIN)
                setRequestProperty("Referer", DEVELOPER_REFERER)
                setRequestProperty("User-Agent", MOBILE_BROWSER_UA)
            }

            val jsonBody = JSONObject().apply {
                put("name", payload["name"].orEmpty())
                put("_subject", payload["_subject"].orEmpty())
                put("_template", "table")
                put("_captcha", "false")
                put("_url", DEVELOPER_REFERER)
                put("app_version", payload["app_version"].orEmpty())
                put("problems_faced", payload["problems_faced"].orEmpty())
                put("update_suggestion", payload["update_suggestion"].orEmpty())
                put("app_suggestion", payload["app_suggestion"].orEmpty())
                put("message", payload["message"].orEmpty())
            }.toString()

            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(jsonBody)
                writer.flush()
            }

            val code = connection.responseCode
            val responseText = readConnectionBody(connection, isError = code >= 400)

            if (code in 200..299) {
                val parsedSuccess = parseFormSubmitSuccess(responseText)
                if (parsedSuccess.first) {
                    HttpAttemptResult(statusCode = code, errorMessage = null)
                } else {
                    HttpAttemptResult(
                        statusCode = 403,
                        errorMessage = parsedSuccess.second ?: "Feedback email relay declined submission."
                    )
                }
            } else {
                HttpAttemptResult(
                    statusCode = code,
                    errorMessage = "Remote delivery failed (HTTP $code: ${connection.responseMessage ?: "Error"})"
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "FormSubmit AJAX HTTPS submission failed: ${e.javaClass.simpleName}")
            val offline = isOfflineException(e)
            HttpAttemptResult(
                statusCode = 0,
                errorMessage = if (offline) OFFLINE_ERROR_MESSAGE else (e.localizedMessage ?: "Unable to reach feedback server"),
                isOffline = offline
            )
        } finally {
            try {
                connection?.disconnect()
            } catch (_: Exception) {}
        }
    }

    private fun parseFormSubmitSuccess(responseText: String): Pair<Boolean, String?> {
        if (responseText.isBlank()) return true to null
        return try {
            val json = JSONObject(responseText)
            val rawSuccess = json.opt("success")?.toString()?.trim()?.lowercase(Locale.US)
            val message = json.optString("message").takeIf { it.isNotBlank() }
            when (rawSuccess) {
                "false" -> false to (message ?: "Email activation required for $DEVELOPER_EMAIL.")
                "true" -> true to message
                else -> !looksLikeBotChallenge(responseText) to message
            }
        } catch (_: Exception) {
            !looksLikeBotChallenge(responseText) to null
        }
    }

    private fun looksLikeBotChallenge(body: String): Boolean {
        if (body.isBlank()) return false
        val lower = body.lowercase(Locale.US)
        return lower.contains("cf-browser-verification") ||
            lower.contains("just a moment...") ||
            lower.contains("attention required! | cloudflare")
    }

    private fun readConnectionBody(connection: HttpURLConnection, isError: Boolean): String {
        return try {
            val stream = if (isError) connection.errorStream else connection.inputStream
            stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { reader ->
                    reader.readText()
                }
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isOfflineException(e: Exception): Boolean {
        if (e is UnknownHostException || e is ConnectException || e is NoRouteToHostException) {
            return true
        }
        val msg = e.message.orEmpty().lowercase(Locale.US)
        if (e is SocketTimeoutException && msg.contains("unreachable")) {
            return true
        }
        return msg.contains("unable to resolve host") ||
            msg.contains("network is unreachable") ||
            msg.contains("no address associated with hostname") ||
            msg.contains("enetunreach")
    }

    suspend fun saveDraft(
        context: Context,
        name: String,
        problemsFaced: String,
        updateSuggestion: String,
        appSuggestion: String,
        existingDraftId: String? = null,
        deliveryStatus: String = FeedbackDraft.STATUS_LOCAL_DRAFT
    ): Result<FeedbackDraft> = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        val cleanProblems = problemsFaced.trim()
        val cleanUpdate = updateSuggestion.trim()
        val cleanApp = appSuggestion.trim()

        if (cleanProblems.isEmpty() && cleanUpdate.isEmpty() && cleanApp.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Please enter at least one problem, update idea, or app suggestion before saving.")
            )
        }

        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = loadDraftsSync(context).toMutableList()
            val draft = FeedbackDraft(
                id = existingDraftId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                name = cleanName.ifBlank { "PDF (AIO) User" },
                problemsFaced = cleanProblems,
                updateSuggestion = cleanUpdate,
                appSuggestion = cleanApp,
                updatedAtMillis = System.currentTimeMillis(),
                appVersion = BuildConfig.VERSION_NAME,
                deliveryStatus = deliveryStatus
            )

            existing.removeAll { it.id == draft.id }
            existing.add(0, draft)

            val committed = prefs.edit()
                .putString(KEY_DRAFTS_JSON, serializeDrafts(existing))
                .commit()

            if (!committed) {
                return@withContext Result.failure(IllegalStateException("Could not write feedback draft to device storage."))
            }
            Result.success(draft)
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving feedback draft locally", e)
            Result.failure(e)
        }
    }

    suspend fun loadDrafts(context: Context): List<FeedbackDraft> = withContext(Dispatchers.IO) {
        loadDraftsSync(context)
    }

    fun loadDraftsSync(context: Context): List<FeedbackDraft> {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_DRAFTS_JSON, null)
            val drafts = if (!raw.isNullOrBlank()) {
                parseDrafts(raw)
            } else {
                emptyList()
            }

            // Migrate any legacy feedback_<timestamp> entries read-only if present
            val legacyEntries = prefs.all
                .filterKeys { it.startsWith("feedback_") && it != KEY_DRAFTS_JSON }
                .mapNotNull { (key, value) ->
                    val text = value as? String ?: return@mapNotNull null
                    val ts = key.removePrefix("feedback_").toLongOrNull() ?: 0L
                    FeedbackDraft(
                        id = key,
                        name = "Saved Feedback",
                        problemsFaced = text,
                        updateSuggestion = "",
                        appSuggestion = "",
                        updatedAtMillis = ts,
                        appVersion = BuildConfig.VERSION_NAME,
                        deliveryStatus = FeedbackDraft.STATUS_LOCAL_DRAFT
                    )
                }

            (drafts + legacyEntries.filter { legacy -> drafts.none { it.id == legacy.id } })
                .sortedByDescending { it.updatedAtMillis }
        } catch (e: Exception) {
            Log.e(TAG, "Failed loading local feedback drafts", e)
            emptyList()
        }
    }

    suspend fun deleteDraft(context: Context, draftId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val updated = loadDraftsSync(context).filterNot { it.id == draftId }
            val editor = prefs.edit().putString(KEY_DRAFTS_JSON, serializeDrafts(updated))
            if (draftId.startsWith("feedback_")) {
                editor.remove(draftId)
            }
            editor.commit()
        } catch (e: Exception) {
            Log.e(TAG, "Failed deleting local feedback draft", e)
            false
        }
    }

    fun formatDraftText(draft: FeedbackDraft): String {
        val dateText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            .format(Date(draft.updatedAtMillis))
        return buildString {
            appendLine("PDF (AIO) Feedback")
            appendLine("App Version: v${draft.appVersion}")
            appendLine("Saved: $dateText")
            appendLine("Status: ${draft.deliveryStatus}")
            appendLine("Sender Name: ${draft.name.ifBlank { "PDF (AIO) User" }}")
            appendLine()
            appendLine("Problems Faced:")
            appendLine(draft.problemsFaced.ifBlank { "None reported" })
            appendLine()
            appendLine("Suggestions for Next Update:")
            appendLine(draft.updateSuggestion.ifBlank { "None reported" })
            appendLine()
            appendLine("General App Feedback:")
            appendLine(draft.appSuggestion.ifBlank { "None reported" })
            appendLine()
            appendLine("Note: No PDF documents or private files are attached.")
        }
    }

    /**
     * Builds an explicit user-initiated mailto intent to the developer.
     */
    fun buildEmailIntent(draft: FeedbackDraft): Intent {
        val subject = "PDF (AIO) v${draft.appVersion} Feedback — ${draft.name.ifBlank { "User" }}"
        val body = formatDraftText(draft)
        val uri = Uri.parse(
            "mailto:$DEVELOPER_EMAIL" +
                "?subject=${Uri.encode(subject)}" +
                "&body=${Uri.encode(body)}"
        )
        return Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(DEVELOPER_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
    }

    /**
     * Builds an explicit user-initiated plain-text share intent.
     */
    fun buildShareIntent(draft: FeedbackDraft): Intent {
        val subject = "PDF (AIO) v${draft.appVersion} Feedback"
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, formatDraftText(draft))
        }
    }

    private fun serializeDrafts(drafts: List<FeedbackDraft>): String {
        val array = JSONArray()
        drafts.forEach { d ->
            array.put(
                JSONObject().apply {
                    put("id", d.id)
                    put("name", d.name)
                    put("problemsFaced", d.problemsFaced)
                    put("updateSuggestion", d.updateSuggestion)
                    put("appSuggestion", d.appSuggestion)
                    put("updatedAtMillis", d.updatedAtMillis)
                    put("appVersion", d.appVersion)
                    put("deliveryStatus", d.deliveryStatus)
                }
            )
        }
        return array.toString()
    }

    private fun parseDrafts(raw: String): List<FeedbackDraft> {
        val array = JSONArray(raw)
        val result = ArrayList<FeedbackDraft>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            result.add(
                FeedbackDraft(
                    id = obj.optString("id", UUID.randomUUID().toString()),
                    name = obj.optString("name", "PDF (AIO) User"),
                    problemsFaced = obj.optString("problemsFaced", ""),
                    updateSuggestion = obj.optString("updateSuggestion", ""),
                    appSuggestion = obj.optString("appSuggestion", ""),
                    updatedAtMillis = obj.optLong("updatedAtMillis", System.currentTimeMillis()),
                    appVersion = obj.optString("appVersion", BuildConfig.VERSION_NAME),
                    deliveryStatus = obj.optString("deliveryStatus", FeedbackDraft.STATUS_LOCAL_DRAFT)
                )
            )
        }
        return result
    }
}
