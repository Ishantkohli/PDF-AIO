package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.community.CommunityFeedResult
import com.example.data.community.CommunityPostSource
import com.example.data.community.CommunityRepository
import com.example.data.community.CommunityTopicCategory
import com.example.ui.components.FeedbackFormCard
import com.example.ui.theme.AcrobatTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommunityHubTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("community_local_topics", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun `parseIssuesJson skips pull requests and insecure links`() {
        val raw = """
            [
              {
                "id": 101,
                "number": 12,
                "title": "Add dark PDF invert shortcut",
                "body": "Would love a quick toggle in the reader bar.",
                "html_url": "https://github.com/ishantkohli/PDF-AIO/issues/12",
                "comments": 4,
                "updated_at": "2026-12-20T10:30:00Z",
                "user": { "login": "alex_dev" },
                "labels": [{ "name": "enhancement" }, { "name": "ui" }]
              },
              {
                "id": 102,
                "number": 13,
                "title": "Fix typo PR",
                "html_url": "https://github.com/ishantkohli/PDF-AIO/pull/13",
                "pull_request": { "url": "https://api.github.com/repos/ishantkohli/PDF-AIO/pulls/13" }
              },
              {
                "id": 103,
                "number": 14,
                "title": "Insecure link issue",
                "html_url": "http://insecure.example.com/14"
              }
            ]
        """.trimIndent()

        val posts = CommunityRepository.parseIssuesJson(raw)
        assertEquals(1, posts.size)
        val p = posts.first()
        assertEquals(12, p.number)
        assertEquals(CommunityPostSource.ISSUE, p.source)
        assertEquals("Add dark PDF invert shortcut", p.title)
        assertEquals("alex_dev", p.authorLogin)
        assertEquals(4, p.commentCount)
        assertEquals(listOf("enhancement", "ui"), p.labels)
        assertTrue(p.htmlUrl.startsWith("https://"))
    }

    @Test
    fun `parseDiscussionsAtom parses entries strips html and rejects insecure links`() {
        val atom = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Recent Discussions</title>
              <entry>
                <id>tag:github.com,2008:Discussion/42</id>
                <title>Ideas for v5.6 Reader &amp; Toolbar</title>
                <link rel="alternate" type="text/html" href="https://github.com/ishantkohli/PDF-AIO/discussions/42" />
                <author><name>maya_reader</name></author>
                <updated>2026-12-22T15:00:00Z</updated>
                <content type="html">&lt;p&gt;Would love &lt;strong&gt;two-page&lt;/strong&gt; tablet view!&lt;/p&gt;</content>
              </entry>
              <entry>
                <id>tag:github.com,2008:Discussion/99</id>
                <title>Insecure Entry</title>
                <link rel="alternate" href="http://evil.example/99" />
              </entry>
            </feed>
        """.trimIndent()

        val posts = CommunityRepository.parseDiscussionsAtom(atom)
        assertEquals(1, posts.size)
        val d = posts.first()
        assertEquals(CommunityPostSource.DISCUSSION, d.source)
        assertEquals(42, d.number)
        assertEquals("Ideas for v5.6 Reader & Toolbar", d.title)
        assertEquals("maya_reader", d.authorLogin)
        assertEquals("Would love two-page tablet view!", d.bodyPreview)
        assertTrue(d.updatedAtMillis > 0L)
    }

    @Test
    fun `fetchOpenTopics merges discussions and issues newest first and survives single 404`() = runBlocking {
        val atom = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Discussion/7</id>
                <title>Newest Discussion</title>
                <link rel="alternate" href="https://github.com/ishantkohli/PDF-AIO/discussions/7" />
                <author><name>user_d</name></author>
                <updated>2026-12-23T09:00:00Z</updated>
                <content>Hello community!</content>
              </entry>
            </feed>
        """.trimIndent()

        val issuesJson = """
            [
              {
                "id": 1,
                "number": 3,
                "title": "Older Issue",
                "html_url": "https://github.com/ishantkohli/PDF-AIO/issues/3",
                "comments": 2,
                "updated_at": "2026-12-20T09:00:00Z",
                "user": { "login": "user_i" }
              }
            ]
        """.trimIndent()

        val merged = CommunityRepository.fetchOpenTopics(
            context = context,
            networkChecker = { true },
            rawFetcher = { url ->
                if (url.endsWith(".atom")) 200 to atom else 200 to issuesJson
            }
        )
        assertTrue(merged is CommunityFeedResult.Success)
        val posts = (merged as CommunityFeedResult.Success).posts
        assertEquals(2, posts.size)
        assertEquals("Newest Discussion", posts[0].title)
        assertEquals(CommunityPostSource.DISCUSSION, posts[0].source)
        assertEquals("Older Issue", posts[1].title)
        assertEquals(CommunityPostSource.ISSUE, posts[1].source)

        // If discussions.atom returns 404, issues still load cleanly
        val fallback = CommunityRepository.fetchOpenTopics(
            context = context,
            networkChecker = { true },
            rawFetcher = { url ->
                if (url.endsWith(".atom")) 404 to "" else 200 to issuesJson
            }
        )
        assertTrue(fallback is CommunityFeedResult.Success)
        assertEquals(1, (fallback as CommunityFeedResult.Success).posts.size)
    }

    @Test
    fun `pending topics reconcile automatically once matching live discussion appears`() {
        val pending = CommunityRepository.savePendingTopic(
            context = context,
            title = "Ideas for v5.6 Reader",
            details = "Add split view",
            category = CommunityTopicCategory.UPGRADE_IDEA,
            targetUrl = "https://github.com/ishantkohli/PDF-AIO/discussions/new",
            source = CommunityPostSource.DISCUSSION
        )
        assertEquals(1, CommunityRepository.loadPendingTopics(context).size)

        val livePosts = CommunityRepository.parseDiscussionsAtom(
            """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <title>[Upgrade Idea] Ideas for v5.6 Reader</title>
                <link rel="alternate" href="https://github.com/ishantkohli/PDF-AIO/discussions/88" />
                <updated>2026-12-23T10:00:00Z</updated>
              </entry>
            </feed>
            """.trimIndent()
        )
        val remaining = CommunityRepository.reconcilePendingTopics(listOf(pending), livePosts)
        assertTrue(remaining.isEmpty())
    }

    @Test
    fun `buildNewIssueUrl and buildNewDiscussionUrl encode safely over https`() {
        val issueUrl = CommunityRepository.buildNewIssueUrl(
            category = CommunityTopicCategory.UPGRADE_IDEA,
            title = "Batch PDF merge & sort",
            details = "Support sorting by date before merging."
        )
        assertTrue(issueUrl.startsWith("https://github.com/ishantkohli/PDF-AIO/issues/new?"))
        assertTrue(issueUrl.contains("labels=enhancement"))

        val discUrl = CommunityRepository.buildNewDiscussionUrl(
            title = "Reader UX chat",
            details = "What layout do you prefer?",
            category = CommunityTopicCategory.GENERAL
        )
        assertTrue(discUrl.startsWith("https://github.com/ishantkohli/PDF-AIO/discussions/new?"))
        assertTrue(discUrl.contains("Reader+UX+chat"))
    }

    @Test
    fun `feedback form anonymous switch hides name field`() {
        composeRule.setContent {
            AcrobatTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    FeedbackFormCard()
                }
            }
        }

        composeRule.onNodeWithTag("feedback_anonymous_switch").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("feedback_input_name").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("feedback_anonymous_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("feedback_anonymous_switch").assertIsOn()
        composeRule.onNodeWithTag("feedback_input_name").assertDoesNotExist()
        composeRule.onNodeWithTag("feedback_input_problems").performScrollTo().assertIsDisplayed()
    }
}
