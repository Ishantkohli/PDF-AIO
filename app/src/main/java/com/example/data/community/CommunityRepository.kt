package com.example.data.community

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.example.data.FeedbackDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

enum class CommunityTopicCategory(val label: String, val queryLabel: String) {
    SUGGESTION("Suggestion", "suggestion"),
    UPGRADE_IDEA("Upgrade Idea", "enhancement"),
    QUESTION("Question", "question"),
    GENERAL("General Chat", "discussion")
}

enum class CommunityPostSource(val badgeLabel: String) {
    DISCUSSION("DISCUSSION"),
    ISSUE("ISSUE")
}

data class CommunityPost(
    val id: Long,
    val number: Int,
    val title: String,
    val bodyPreview: String,
    val authorLogin: String,
    val commentCount: Int,
    val labels: List<String>,
    val htmlUrl: String,
    val updatedAtDisplay: String,
    val updatedAtMillis: Long = 0L,
    val source: CommunityPostSource = CommunityPostSource.ISSUE
)

data class PendingCommunityTopic(
    val id: String,
    val title: String,
    val details: String,
    val categoryLabel: String,
    val targetUrl: String,
    val source: CommunityPostSource,
    val createdAtMillis: Long
)

sealed interface CommunityFeedResult {
    data class Success(val posts: List<CommunityPost>) : CommunityFeedResult
    data object Offline : CommunityFeedResult
    data class Error(val message: String) : CommunityFeedResult
}

/**
 * Real HTTPS client for the official PDF (AIO) public GitHub community
 * (`ishantkohli/PDF-AIO`). Merges:
 * - Public GitHub Discussions via the unauthenticated Atom feed (`discussions.atom`)
 * - Public GitHub Issues via the REST API (`/issues`)
 *
 * Also tracks locally drafted topics initiated in-app until a matching live post
 * appears on GitHub (never pretending local drafts are other users' posts).
 */
object CommunityRepository {
    private const val TAG = "CommunityRepository"
    private const val PREFS_NAME = "community_local_topics"
    private const val KEY_PENDING_JSON = "pending_topics_v1"

    const val REPO_OWNER = "ishantkohli"
    const val REPO_NAME = "PDF-AIO"
    const val REPO_WEB_URL = "https://github.com/$REPO_OWNER/$REPO_NAME"
    const val DISCUSSIONS_URL = "$REPO_WEB_URL/discussions"
    const val DISCUSSIONS_ATOM_URL = "$REPO_WEB_URL/discussions.atom"
    const val NEW_DISCUSSION_URL = "$REPO_WEB_URL/discussions/new/choose"
    const val ISSUES_URL = "$REPO_WEB_URL/issues"
    const val ISSUES_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/issues?state=open&per_page=25&sort=updated"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    suspend fun fetchOpenTopics(
        context: Context,
        networkChecker: (Context) -> Boolean = FeedbackDispatcher::isNetworkAvailable,
        rawFetcher: (suspend (url: String) -> Pair<Int, String>)? = null
    ): CommunityFeedResult = withContext(Dispatchers.IO) {
        if (!networkChecker(context)) {
            return@withContext CommunityFeedResult.Offline
        }

        val fetcher: suspend (String) -> Pair<Int, String> = rawFetcher ?: { url -> performHttpsGet(url) }

        try {
            val (discussionsOutcome, issuesOutcome) = coroutineScope {
                val discDeferred = async {
                    try {
                        fetcher(DISCUSSIONS_ATOM_URL)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
                val issuesDeferred = async {
                    try {
                        fetcher(ISSUES_API_URL)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                }
                discDeferred.await() to issuesDeferred.await()
            }

            val merged = mutableListOf<CommunityPost>()
            var anySucceeded = false
            var lastErrorStatus = 0

            discussionsOutcome?.let { (code, body) ->
                if (code in 200..299) {
                    anySucceeded = true
                    merged.addAll(parseDiscussionsAtom(body))
                } else {
                    lastErrorStatus = code
                }
            }

            issuesOutcome?.let { (code, body) ->
                if (code in 200..299) {
                    anySucceeded = true
                    merged.addAll(parseIssuesJson(body))
                } else if (lastErrorStatus == 0 || code == 403 || code == 429) {
                    lastErrorStatus = code
                }
            }

            if (!anySucceeded) {
                return@withContext when {
                    !networkChecker(context) -> CommunityFeedResult.Offline
                    lastErrorStatus == 403 || lastErrorStatus == 429 -> CommunityFeedResult.Error(
                        "GitHub rate limit reached. Open Discussions in your browser or retry in a minute."
                    )
                    lastErrorStatus == 404 -> CommunityFeedResult.Error(
                        "Public discussions board is not enabled on GitHub yet. You can still submit privately in the Form tab."
                    )
                    lastErrorStatus > 0 -> CommunityFeedResult.Error(
                        "Unable to load community topics (HTTP $lastErrorStatus). Please retry."
                    )
                    else -> CommunityFeedResult.Error(
                        "Could not reach the community feed right now. Check your connection or open in browser."
                    )
                }
            }

            val deduplicated = merged
                .distinctBy { it.htmlUrl }
                .sortedByDescending { it.updatedAtMillis }

            CommunityFeedResult.Success(deduplicated)
        } catch (t: Throwable) {
            Log.w(TAG, "Community feed fetch failed: ${t.javaClass.simpleName}")
            if (!networkChecker(context)) {
                CommunityFeedResult.Offline
            } else {
                CommunityFeedResult.Error(
                    "Could not reach the community feed right now. Check your connection or open in browser."
                )
            }
        }
    }

    internal fun parseDiscussionsAtom(xml: String): List<CommunityPost> {
        if (xml.isBlank()) return emptyList()
        val result = mutableListOf<CommunityPost>()
        try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = false
            }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))

            var eventType = parser.eventType
            var inEntry = false
            var inAuthor = false
            var currentTag = ""

            var entryId = ""
            var title = ""
            var link = ""
            var author = ""
            var updated = ""
            var content = ""

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.orEmpty().lowercase(Locale.US)
                        currentTag = tag
                        when (tag) {
                            "entry" -> {
                                inEntry = true
                                entryId = ""
                                title = ""
                                link = ""
                                author = ""
                                updated = ""
                                content = ""
                            }
                            "author" -> if (inEntry) inAuthor = true
                            "link" -> if (inEntry) {
                                val rel = parser.getAttributeValue(null, "rel").orEmpty()
                                val href = parser.getAttributeValue(null, "href").orEmpty().trim()
                                if (href.startsWith("https://") && (rel.isBlank() || rel == "alternate")) {
                                    link = href
                                }
                            }
                        }
                    }

                    XmlPullParser.TEXT -> {
                        if (inEntry) {
                            val text = parser.text.orEmpty()
                            when {
                                inAuthor && currentTag == "name" -> author += text
                                currentTag == "id" -> entryId += text
                                currentTag == "title" -> title += text
                                currentTag == "updated" || currentTag == "published" -> {
                                    if (updated.isBlank()) updated = text.trim()
                                }
                                currentTag == "content" || currentTag == "summary" -> content += text
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        val tag = parser.name.orEmpty().lowercase(Locale.US)
                        if (tag == "author") {
                            inAuthor = false
                        } else if (tag == "entry" && inEntry) {
                            val cleanTitle = decodeHtmlEntities(title).trim()
                            val cleanLink = link.trim()
                            if (cleanTitle.isNotBlank() && cleanLink.startsWith("https://")) {
                                val discNumber = Regex("/discussions/(\\d+)").find(cleanLink)
                                    ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                                val millis = parseIsoMillis(updated)
                                val preview = stripHtmlToPreview(content)
                                val stableId = discNumber.takeIf { it > 0 }?.toLong()
                                    ?: entryId.hashCode().toLong()
                                result.add(
                                    CommunityPost(
                                        id = stableId,
                                        number = discNumber,
                                        title = cleanTitle,
                                        bodyPreview = preview,
                                        authorLogin = author.trim().ifBlank { "community" },
                                        commentCount = 0,
                                        labels = emptyList(),
                                        htmlUrl = cleanLink,
                                        updatedAtDisplay = formatDisplayDate(millis),
                                        updatedAtMillis = millis,
                                        source = CommunityPostSource.DISCUSSION
                                    )
                                )
                            }
                            inEntry = false
                        }
                        currentTag = ""
                    }
                }
                eventType = parser.next()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to parse discussions.atom: ${t.javaClass.simpleName}")
        }
        return result
    }

    internal fun parseIssuesJson(json: String): List<CommunityPost> {
        if (json.isBlank()) return emptyList()
        val array = JSONArray(json)
        val result = ArrayList<CommunityPost>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            // GitHub's /issues endpoint also returns pull requests; skip them here.
            if (obj.has("pull_request") && !obj.isNull("pull_request")) continue

            val htmlUrl = obj.optString("html_url", "").trim()
            if (!htmlUrl.startsWith("https://")) continue

            val title = obj.optString("title", "").trim()
            if (title.isBlank()) continue

            val rawBody = obj.optString("body", "")
                .replace(Regex("\\s+"), " ")
                .trim()
            val preview = if (rawBody.length > 160) rawBody.take(157).trimEnd() + "..." else rawBody

            val userObj = obj.optJSONObject("user")
            val author = userObj?.optString("login", "community")?.ifBlank { "community" } ?: "community"

            val labelsArray = obj.optJSONArray("labels")
            val labels = mutableListOf<String>()
            if (labelsArray != null) {
                for (j in 0 until labelsArray.length()) {
                    val name = labelsArray.optJSONObject(j)?.optString("name", "")?.trim().orEmpty()
                    if (name.isNotBlank()) labels.add(name)
                }
            }

            val updatedIso = obj.optString("updated_at", "")
            val updatedMillis = parseIsoMillis(updatedIso)

            result.add(
                CommunityPost(
                    id = obj.optLong("id", i.toLong()),
                    number = obj.optInt("number", 0),
                    title = title,
                    bodyPreview = preview,
                    authorLogin = author,
                    commentCount = obj.optInt("comments", 0).coerceAtLeast(0),
                    labels = labels,
                    htmlUrl = htmlUrl,
                    updatedAtDisplay = formatDisplayDate(updatedMillis),
                    updatedAtMillis = updatedMillis,
                    source = CommunityPostSource.ISSUE
                )
            )
        }
        return result
    }

    fun buildNewIssueUrl(
        category: CommunityTopicCategory,
        title: String,
        details: String
    ): String {
        val cleanTitle = title.trim().let {
            if (it.isBlank()) "[${category.label}] " else "[${category.label}] $it"
        }
        val cleanBody = buildString {
            appendLine("**Topic Type:** ${category.label}")
            appendLine()
            if (details.isNotBlank()) {
                appendLine(details.trim())
            } else {
                appendLine("Share your suggestion, question, or upgrade idea here:")
            }
        }
        val encodedTitle = URLEncoder.encode(cleanTitle, "UTF-8")
        val encodedBody = URLEncoder.encode(cleanBody, "UTF-8")
        val encodedLabel = URLEncoder.encode(category.queryLabel, "UTF-8")
        return "$ISSUES_URL/new?title=$encodedTitle&body=$encodedBody&labels=$encodedLabel"
    }

    fun buildNewDiscussionUrl(
        title: String = "",
        details: String = "",
        category: CommunityTopicCategory = CommunityTopicCategory.GENERAL
    ): String {
        if (title.isBlank() && details.isBlank()) return NEW_DISCUSSION_URL
        val encodedTitle = URLEncoder.encode(title.trim(), "UTF-8")
        val bodyText = buildString {
            appendLine("**Topic Type:** ${category.label}")
            appendLine()
            append(details.trim())
        }
        val encodedBody = URLEncoder.encode(bodyText, "UTF-8")
        return "$DISCUSSIONS_URL/new?category=${URLEncoder.encode(category.queryLabel, "UTF-8")}&title=$encodedTitle&body=$encodedBody"
    }

    fun savePendingTopic(
        context: Context,
        title: String,
        details: String,
        category: CommunityTopicCategory,
        targetUrl: String,
        source: CommunityPostSource
    ): PendingCommunityTopic {
        val cleanTitle = title.trim().ifBlank { "${category.label} topic" }
        val item = PendingCommunityTopic(
            id = UUID.randomUUID().toString(),
            title = cleanTitle,
            details = details.trim(),
            categoryLabel = category.label,
            targetUrl = targetUrl,
            source = source,
            createdAtMillis = System.currentTimeMillis()
        )
        val existing = loadPendingTopics(context).toMutableList()
        existing.add(0, item)
        persistPendingTopics(context, existing.take(20))
        return item
    }

    fun loadPendingTopics(context: Context): List<PendingCommunityTopic> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("targetUrl", "")
                    if (!url.startsWith("https://")) continue
                    val src = if (obj.optString("source") == CommunityPostSource.DISCUSSION.name) {
                        CommunityPostSource.DISCUSSION
                    } else {
                        CommunityPostSource.ISSUE
                    }
                    add(
                        PendingCommunityTopic(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            title = obj.optString("title", ""),
                            details = obj.optString("details", ""),
                            categoryLabel = obj.optString("categoryLabel", "Suggestion"),
                            targetUrl = url,
                            source = src,
                            createdAtMillis = obj.optLong("createdAtMillis", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun removePendingTopic(context: Context, id: String) {
        val remaining = loadPendingTopics(context).filterNot { it.id == id }
        persistPendingTopics(context, remaining)
    }

    /**
     * Filters out local pending entries once a matching title is visible in the live GitHub feed,
     * so users immediately see topics they started without duplicate cards after publishing.
     */
    fun reconcilePendingTopics(
        pending: List<PendingCommunityTopic>,
        livePosts: List<CommunityPost>
    ): List<PendingCommunityTopic> {
        if (pending.isEmpty() || livePosts.isEmpty()) return pending
        val liveNormalized = livePosts.map { normalizeTitle(it.title) }.toSet()
        return pending.filterNot { item ->
            val target = normalizeTitle(item.title)
            target.isNotBlank() && liveNormalized.any { live ->
                live == target || live.contains(target) || target.contains(live)
            }
        }
    }

    private fun normalizeTitle(raw: String): String =
        raw.replace(Regex("^\\[[^\\]]+\\]\\s*"), "")
            .replace(Regex("[^a-zA-Z0-9]+"), " ")
            .trim()
            .lowercase(Locale.US)

    private fun persistPendingTopics(context: Context, items: List<PendingCommunityTopic>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("details", item.details)
                    put("categoryLabel", item.categoryLabel)
                    put("targetUrl", item.targetUrl)
                    put("source", item.source.name)
                    put("createdAtMillis", item.createdAtMillis)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_JSON, arr.toString())
            .apply()
    }

    fun openExternalUrl(context: Context, url: String): Boolean {
        if (!url.startsWith("https://")) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun performHttpsGet(urlString: String): Pair<Int, String> {
        require(urlString.startsWith("https://")) { "Only HTTPS endpoints are permitted." }
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                val accept = if (urlString.endsWith(".atom")) {
                    "application/atom+xml, application/xml, text/xml"
                } else {
                    "application/vnd.github+json"
                }
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "PDF-AIO-Android")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            }.orEmpty()
            code to body
        } finally {
            conn?.disconnect()
        }
    }

    private fun stripHtmlToPreview(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        val plain = decodeHtmlEntities(
            rawHtml.replace(Regex("<[^>]*>"), " ")
        ).replace(Regex("\\s+"), " ").trim()
        return if (plain.length > 160) plain.take(157).trimEnd() + "..." else plain
    }

    private fun decodeHtmlEntities(input: String): String =
        input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")

    private fun parseIsoMillis(iso: String): Long {
        if (iso.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(iso)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    private fun formatDisplayDate(millis: Long): String {
        if (millis <= 0L) return ""
        return runCatching {
            SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(java.util.Date(millis))
        }.getOrDefault("")
    }
}
