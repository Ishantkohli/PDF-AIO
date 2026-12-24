package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.community.CommunityFeedResult
import com.example.data.community.CommunityPost
import com.example.data.community.CommunityPostSource
import com.example.data.community.CommunityRepository
import com.example.data.community.CommunityTopicCategory
import com.example.data.community.PendingCommunityTopic
import com.example.ui.theme.*
import kotlinx.coroutines.launch

/**
 * Public Community Discussion tab backed by the real PDF (AIO) GitHub Discussions Atom feed
 * and GitHub Issues API.
 * - Auto-refreshes whenever the user returns to the app from the browser (`ON_RESUME`).
 * - Tracks topics started in-app immediately as "Pending on GitHub" until confirmed live,
 *   then reconciles them automatically so there are zero duplicates.
 */
@Composable
fun CommunityHubTab(
    onSwitchToPrivateForm: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val activeThemeStyle by ThemeManager.currentTheme.collectAsStateWithLifecycle()
    val isLiquidTheme = activeThemeStyle == AppThemeStyle.LIQUID_GLASS ||
        activeThemeStyle == AppThemeStyle.FROSTED_CRYSTAL

    var isLoading by remember { mutableStateOf(true) }
    var feedResult by remember { mutableStateOf<CommunityFeedResult?>(null) }
    var pendingTopics by remember { mutableStateOf<List<PendingCommunityTopic>>(emptyList()) }
    var showComposerDialog by remember { mutableStateOf(false) }

    fun refreshFeed() {
        scope.launch {
            isLoading = true
            val result = CommunityRepository.fetchOpenTopics(context)
            feedResult = result
            val storedPending = CommunityRepository.loadPendingTopics(context)
            pendingTopics = if (result is CommunityFeedResult.Success) {
                val stillPending = CommunityRepository.reconcilePendingTopics(storedPending, result.posts)
                // Remove confirmed topics from local storage so they won't reappear later.
                val stillIds = stillPending.map { it.id }.toSet()
                storedPending.filterNot { it.id in stillIds }.forEach {
                    CommunityRepository.removePendingTopic(context, it.id)
                }
                stillPending
            } else {
                storedPending
            }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        pendingTopics = CommunityRepository.loadPendingTopics(context)
        refreshFeed()
    }

    // Automatically refresh when the user returns from starting/replying on GitHub in their browser.
    DisposableEffect(lifecycleOwner) {
        var sawPause = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> sawPause = true
                Lifecycle.Event.ON_RESUME -> {
                    if (sawPause) {
                        sawPause = false
                        refreshFeed()
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showComposerDialog) {
        NewCommunityTopicDialog(
            isLiquidTheme = isLiquidTheme,
            onDismiss = { showComposerDialog = false },
            onStartTopic = { source, category, title, details ->
                val url = if (source == CommunityPostSource.DISCUSSION) {
                    CommunityRepository.buildNewDiscussionUrl(title, details, category)
                } else {
                    CommunityRepository.buildNewIssueUrl(category, title, details)
                }
                if (title.isNotBlank() || details.isNotBlank()) {
                    CommunityRepository.savePendingTopic(
                        context = context,
                        title = title,
                        details = details,
                        category = category,
                        targetUrl = url,
                        source = source
                    )
                    pendingTopics = CommunityRepository.loadPendingTopics(context)
                }
                showComposerDialog = false
                CommunityRepository.openExternalUrl(context, url)
            },
            onSwitchAnonymous = {
                showComposerDialog = false
                onSwitchToPrivateForm()
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("community_hub_tab"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Intro & Action Card
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
            border = CardDefaults.outlinedCardBorder().copy(
                brush = if (isLiquidTheme) LiquidGlassBorderGradient else Brush.horizontalGradient(
                    listOf(AdfElectricCyan.copy(alpha = 0.5f), AdfVibrantBlue.copy(alpha = 0.5f))
                )
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(AdfVibrantBlue.copy(alpha = 0.18f))
                                .border(1.dp, AdfElectricCyan.copy(alpha = 0.4f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Forum,
                                contentDescription = "Community Discussions",
                                tint = AdfElectricCyan,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Community & Q&A",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                                color = Color.White
                            )
                            Text(
                                text = "Discussions & upgrade ideas shown live",
                                fontSize = 11.sp,
                                color = AdfTextSecondary
                            )
                        }
                    }

                    IconButton(
                        onClick = { refreshFeed() },
                        enabled = !isLoading,
                        modifier = Modifier.testTag("community_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh community topics",
                            tint = if (isLoading) AdfTextMuted else AdfElectricCyan
                        )
                    }
                }

                Text(
                    text = "Every public GitHub Discussion and Issue appears right here automatically—including when you return after starting a new topic in your browser. Want to hide your name? Use the Private Form tab.",
                    fontSize = 12.sp,
                    color = AdfTextSecondary,
                    lineHeight = 17.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { showComposerDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("community_new_topic_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddComment,
                            contentDescription = null,
                            tint = AdfMidnightBackground,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Start Topic",
                            color = AdfMidnightBackground,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.sp,
                            maxLines = 1
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            CommunityRepository.openExternalUrl(context, CommunityRepository.DISCUSSIONS_URL)
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = CardDefaults.outlinedCardBorder().copy(
                            brush = Brush.horizontalGradient(listOf(AdfElectricCyan, AdfVibrantBlue))
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("community_open_discussions_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = AdfElectricCyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Discussions",
                            color = AdfElectricCyan,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1
                        )
                    }
                }

                // Anonymous option shortcut
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AdfMidnightSurface.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSwitchToPrivateForm() }
                        .testTag("community_switch_anonymous_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Hide your name",
                            tint = AdfEmeraldGreen,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Want to hide your name? Submit privately in the Form tab →",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AdfEmeraldGreen,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Locally initiated topics awaiting confirmation on GitHub
        if (pendingTopics.isNotEmpty()) {
            Text(
                text = "Started by You (Waiting on GitHub)",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = AdfAmber,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            pendingTopics.forEach { item ->
                PendingTopicCard(
                    item = item,
                    isLiquidTheme = isLiquidTheme,
                    onOpen = { CommunityRepository.openExternalUrl(context, item.targetUrl) },
                    onRemove = {
                        CommunityRepository.removePendingTopic(context, item.id)
                        pendingTopics = CommunityRepository.loadPendingTopics(context)
                    }
                )
            }
        }

        // Live Public Discussions & Issues List
        Text(
            text = "Live Public Discussions & Ideas",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = AdfElectricCyan,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        when {
            isLoading -> {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("community_loading_state")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = AdfElectricCyan,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Loading discussions & ideas...", color = AdfTextSecondary, fontSize = 13.sp)
                    }
                }
            }

            feedResult is CommunityFeedResult.Offline -> {
                CommunityStatusCard(
                    isLiquidTheme = isLiquidTheme,
                    icon = {
                        Icon(
                            imageVector = Icons.Default.WifiOff,
                            contentDescription = "Offline",
                            tint = AdfAmber,
                            modifier = Modifier.size(28.dp)
                        )
                    },
                    title = "You're Offline",
                    message = "Connect to Wi-Fi or mobile data to view public discussions and upgrade ideas, or save an anonymous suggestion in the Private Form tab.",
                    accentColor = AdfAmber,
                    primaryLabel = "Retry",
                    onPrimary = { refreshFeed() },
                    testTag = "community_offline_state"
                )
            }

            feedResult is CommunityFeedResult.Error -> {
                val msg = (feedResult as CommunityFeedResult.Error).message
                CommunityStatusCard(
                    isLiquidTheme = isLiquidTheme,
                    icon = {
                        Icon(
                            imageVector = Icons.Default.Forum,
                            contentDescription = "Unable to load",
                            tint = AdfCoral,
                            modifier = Modifier.size(28.dp)
                        )
                    },
                    title = "Feed Unavailable",
                    message = msg,
                    accentColor = AdfCoral,
                    primaryLabel = "Open in Browser",
                    onPrimary = {
                        CommunityRepository.openExternalUrl(context, CommunityRepository.DISCUSSIONS_URL)
                    },
                    secondaryLabel = "Retry",
                    onSecondary = { refreshFeed() },
                    testTag = "community_error_state"
                )
            }

            feedResult is CommunityFeedResult.Success -> {
                val posts = (feedResult as CommunityFeedResult.Success).posts
                if (posts.isEmpty()) {
                    CommunityStatusCard(
                        isLiquidTheme = isLiquidTheme,
                        icon = {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = "No posts yet",
                                tint = AdfElectricCyan,
                                modifier = Modifier.size(28.dp)
                            )
                        },
                        title = "No Public Topics Yet",
                        message = "Be the first to start a discussion, ask a question, or share an idea about the next PDF (AIO) upgrade.",
                        accentColor = AdfElectricCyan,
                        primaryLabel = "Start First Topic",
                        onPrimary = { showComposerDialog = true },
                        secondaryLabel = "Open Discussions",
                        onSecondary = {
                            CommunityRepository.openExternalUrl(context, CommunityRepository.DISCUSSIONS_URL)
                        },
                        testTag = "community_empty_state"
                    )
                } else {
                    posts.forEach { post ->
                        CommunityPostCard(
                            post = post,
                            isLiquidTheme = isLiquidTheme,
                            onClick = { CommunityRepository.openExternalUrl(context, post.htmlUrl) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingTopicCard(
    item: PendingCommunityTopic,
    isLiquidTheme: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
        border = CardDefaults.outlinedCardBorder().copy(
            brush = Brush.horizontalGradient(listOf(AdfAmber.copy(alpha = 0.65f), AdfBorderSubtle))
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("community_pending_card_${item.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = "Pending confirmation",
                    tint = AdfAmber,
                    modifier = Modifier.size(14.dp)
                )
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = AdfAmber.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "PENDING • ${item.source.badgeLabel}",
                        color = AdfAmber,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = item.categoryLabel,
                    color = AdfTextMuted,
                    fontSize = 10.sp
                )
            }

            Text(
                text = item.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (item.details.isNotBlank()) {
                Text(
                    text = item.details,
                    fontSize = 12.sp,
                    color = AdfTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Text(
                text = "Tap Post / Open once published on GitHub—this moves into the live list automatically on refresh.",
                fontSize = 10.5.sp,
                color = AdfTextMuted,
                lineHeight = 14.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove pending topic",
                        tint = AdfCoral,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Remove", color = AdfCoral, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(6.dp))
                Button(
                    onClick = onOpen,
                    colors = ButtonDefaults.buttonColors(containerColor = AdfAmber),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = AdfMidnightBackground,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Post / Open", color = AdfMidnightBackground, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun CommunityPostCard(
    post: CommunityPost,
    isLiquidTheme: Boolean,
    onClick: () -> Unit
) {
    val isDiscussion = post.source == CommunityPostSource.DISCUSSION
    val badgeColor = if (isDiscussion) AdfEmeraldGreen else AdfElectricCyan

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
        border = CardDefaults.outlinedCardBorder().copy(
            brush = Brush.horizontalGradient(listOf(AdfBorderSubtle, badgeColor.copy(alpha = 0.35f)))
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("community_post_card_${post.source.name.lowercase()}_${post.number}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = post.source.badgeLabel,
                        color = badgeColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open thread",
                    tint = badgeColor,
                    modifier = Modifier.size(16.dp)
                )
            }

            Text(
                text = post.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (post.bodyPreview.isNotBlank()) {
                Text(
                    text = post.bodyPreview,
                    fontSize = 12.sp,
                    color = AdfTextSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 16.sp
                )
            }

            if (post.labels.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    post.labels.take(4).forEach { label ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AdfElectricCyan.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = label,
                                color = AdfElectricCyan,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "@${post.authorLogin}" +
                        if (post.updatedAtDisplay.isNotBlank()) " • ${post.updatedAtDisplay}" else "",
                    fontSize = 11.sp,
                    color = AdfTextMuted
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.ChatBubbleOutline,
                        contentDescription = "Replies",
                        tint = AdfTextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isDiscussion && post.commentCount == 0) "View replies" else "${post.commentCount}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AdfTextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun CommunityStatusCard(
    isLiquidTheme: Boolean,
    icon: @Composable () -> Unit,
    title: String,
    message: String,
    accentColor: Color,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
        border = CardDefaults.outlinedCardBorder().copy(
            brush = Brush.horizontalGradient(listOf(accentColor.copy(alpha = 0.45f), AdfBorderSubtle))
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Text(text = title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(
                text = message,
                color = AdfTextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (secondaryLabel != null && onSecondary != null) {
                    OutlinedButton(
                        onClick = onSecondary,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(secondaryLabel, color = AdfElectricCyan, fontSize = 12.sp)
                    }
                }
                Button(
                    onClick = onPrimary,
                    colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        primaryLabel,
                        color = AdfMidnightBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun NewCommunityTopicDialog(
    isLiquidTheme: Boolean,
    onDismiss: () -> Unit,
    onStartTopic: (CommunityPostSource, CommunityTopicCategory, String, String) -> Unit,
    onSwitchAnonymous: () -> Unit
) {
    var selectedSource by remember { mutableStateOf(CommunityPostSource.DISCUSSION) }
    var selectedCategory by remember { mutableStateOf(CommunityTopicCategory.UPGRADE_IDEA) }
    var title by remember { mutableStateOf("") }
    var details by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
        title = {
            Text(
                text = "Start Public Topic",
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Publish on GitHub so other users can reply. It will appear automatically in the app once posted and refreshed.",
                    fontSize = 12.sp,
                    color = AdfTextSecondary,
                    lineHeight = 16.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedSource == CommunityPostSource.DISCUSSION,
                        onClick = { selectedSource = CommunityPostSource.DISCUSSION },
                        label = { Text("Discussion", fontSize = 12.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("community_source_discussion")
                    )
                    FilterChip(
                        selected = selectedSource == CommunityPostSource.ISSUE,
                        onClick = { selectedSource = CommunityPostSource.ISSUE },
                        label = { Text("Issue / Idea", fontSize = 12.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("community_source_issue")
                    )
                }
                TextButton(
                    onClick = onSwitchAnonymous,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = AdfEmeraldGreen,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Hide my name (Private Form)", color = AdfEmeraldGreen, fontSize = 12.sp)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CommunityTopicCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat.label, fontSize = 11.sp) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Topic Title", fontSize = 12.sp) },
                    placeholder = { Text("Short summary of your idea or question", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("community_composer_title")
                )
                OutlinedTextField(
                    value = details,
                    onValueChange = { details = it },
                    label = { Text("Details", fontSize = 12.sp) },
                    placeholder = { Text("Describe your suggestion or question...", fontSize = 12.sp) },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp)
                        .testTag("community_composer_details")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onStartTopic(selectedSource, selectedCategory, title, details) },
                colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("community_composer_open_button")
            ) {
                Text("Continue in Browser", color = AdfMidnightBackground, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Cancel", color = AdfTextSecondary)
            }
        }
    )
}
