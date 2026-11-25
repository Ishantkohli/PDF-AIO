package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.ConversionQualityMode
import com.example.ui.theme.*
import kotlinx.coroutines.delay

/**
 * Interactive Preview Animation Gallery shown when tapping any Conversion Hub card.
 * Allows users to scrub/play the 3-step conversion animation, see the visual impact of
 * Fast vs High-Quality mode, and launch the pre-configured conversion tool.
 */
@Composable
fun ConversionPreviewGallery(
    action: ConversionAction,
    qualityMode: ConversionQualityMode,
    onLaunch: () -> Unit,
    modifier: Modifier = Modifier
) {
    var activeStage by remember(action.id) { mutableIntStateOf(0) }
    var isPlaying by remember(action.id) { mutableStateOf(true) }

    val stageIntervalMs = if (qualityMode == ConversionQualityMode.FAST) 1150L else 1750L

    LaunchedEffect(isPlaying, stageIntervalMs, action.id) {
        while (isPlaying) {
            delay(stageIntervalMs)
            activeStage = (activeStage + 1) % 3
        }
    }

    val stageLabels = remember(action.iconKind) { stageDescriptionsFor(action.iconKind) }
    val currentStageInfo = stageLabels[activeStage]

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = AdfMidnightBackground,
        border = BorderStroke(1.dp, action.accentColor.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("conversion_gallery_${action.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Gallery Top Header + Mode Metric + Playback Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Interactive Process Preview",
                        color = AdfTextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${qualityMode.label} Pipeline • ${qualityMode.detailSummary}",
                        color = action.accentColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { isPlaying = !isPlaying },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .testTag("gallery_play_pause_${action.id}")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause preview animation" else "Play preview animation",
                            tint = action.accentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            isPlaying = false
                            activeStage = (activeStage + 1) % 3
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(48.dp)
                            .testTag("gallery_next_stage_${action.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next preview step",
                            tint = AdfTextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Stage Selector Pills (1. Input / 2. Engine / 3. Output)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                stageLabels.forEachIndexed { idx, stage ->
                    val isSelected = activeStage == idx
                    Surface(
                        onClick = {
                            isPlaying = false
                            activeStage = idx
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) action.accentColor.copy(alpha = 0.22f) else AdfSurfaceVariant,
                        border = BorderStroke(
                            width = if (isSelected) 1.5.dp else 1.dp,
                            color = if (isSelected) action.accentColor else AdfBorderSubtle
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics {
                                selected = isSelected
                                contentDescription = "Step ${idx + 1}: ${stage.shortTitle}"
                            }
                            .testTag("gallery_stage_${action.id}_$idx")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "${idx + 1}. ${stage.shortTitle}",
                                color = if (isSelected) AdfTextPrimary else AdfTextSecondary,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Live Jetpack Compose Canvas Animation Viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(AdfObsidianSurface, AdfSurfaceVariant)
                        )
                    )
                    .border(1.dp, AdfBorderGlow, RoundedCornerShape(10.dp))
                    .padding(10.dp)
            ) {
                ConversionWorkflowCanvas(
                    iconKind = action.iconKind,
                    accentColor = action.accentColor,
                    activeStage = activeStage,
                    qualityMode = qualityMode,
                    isPlaying = isPlaying,
                    accessibilityLabel = "${action.title} preview step ${activeStage + 1}: ${currentStageInfo.title}. ${currentStageInfo.caption}",
                    modifier = Modifier.fillMaxSize()
                )

                // Top-right Mode Badge Overlay inside gallery canvas
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xD9070A10),
                    border = BorderStroke(1.dp, action.accentColor.copy(alpha = 0.6f)),
                    modifier = Modifier.align(Alignment.TopEnd)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Icon(
                            imageVector = if (qualityMode == ConversionQualityMode.FAST) Icons.Default.Speed else Icons.Default.Verified,
                            contentDescription = null,
                            tint = if (qualityMode == ConversionQualityMode.FAST) AdfAmber else AdfEmerald,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = qualityMode.badgeText,
                            color = AdfTextPrimary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }

            // Stage Explanation Banner (Live Region for TalkBack when scrubbing)
            AnimatedContent(
                targetState = currentStageInfo,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                label = "StageCaptionTransition"
            ) { info ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(AdfObsidianSurface)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        }
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(action.accentColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = info.title,
                            color = AdfTextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = info.caption,
                            color = AdfTextSecondary,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }

            // Primary Launch CTA
            Button(
                onClick = onLaunch,
                colors = ButtonDefaults.buttonColors(
                    containerColor = action.accentColor,
                    contentColor = AdfMidnightBackground
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("conversion_launch_${action.id}")
            ) {
                Text(
                    text = "Open ${action.title} (${qualityMode.label})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private data class GalleryStageInfo(
    val shortTitle: String,
    val title: String,
    val caption: String
)

private fun stageDescriptionsFor(kind: ConversionIconKind): List<GalleryStageInfo> = when (kind) {
    ConversionIconKind.IMAGES_TO_PDF -> listOf(
        GalleryStageInfo("Input", "Collect Photos & Bitmaps", "Imports PNG, JPG, WebP, or HEIF sheets on-device."),
        GalleryStageInfo("Compile", "Page Fit & Margin Layout", "Auto-scales and arranges photos onto crisp A4/Letter PDF frames."),
        GalleryStageInfo("PDF Out", "Multi-Page PDF Ready", "Saves directly to your local library with zero cloud upload.")
    )
    ConversionIconKind.PDF_TO_IMAGES -> listOf(
        GalleryStageInfo("Input", "Select Local PDF Pages", "Parses PDF pages via native hardware PdfRenderer."),
        GalleryStageInfo("Rasterize", "Render Frames", "Rasterizes at 72 DPI (Fast) or 216 DPI UHD (High-Quality)."),
        GalleryStageInfo("Gallery", "Export Images or ZIP", "Outputs ready-to-share PNG/JPEG frames and ZIP archive.")
    )
    ConversionIconKind.WORD_TO_PDF -> listOf(
        GalleryStageInfo("DOCX", "Parse Word Structure", "Reads OpenXML paragraphs, headings, and inline lists locally."),
        GalleryStageInfo("Typeset", "Paginate & Flow", "Wraps typography accurately across paginated PDF sheets."),
        GalleryStageInfo("PDF Out", "Standardized PDF", "Produces portable print-ready PDF pages on-device.")
    )
    ConversionIconKind.PDF_TO_WORD -> listOf(
        GalleryStageInfo("PDF In", "Extract Text Streams", "Scans document pages locally for readable text blocks."),
        GalleryStageInfo("Rebuild", "Construct OpenXML", "Maps extracted lines and sections into editable Word XML."),
        GalleryStageInfo("DOCX Out", "Editable Word Document", "Exports a clean .docx document compatible with Word & Docs.")
    )
    ConversionIconKind.WATERMARK -> listOf(
        GalleryStageInfo("Page", "Load Target Document", "Prepares every page canvas for deterministic vector overlay."),
        GalleryStageInfo("Stamp", "Angle & Opacity Pass", "Applies tiled diagonal watermarks at your chosen opacity & angle."),
        GalleryStageInfo("Protected", "Flattened Watermark PDF", "Locks watermark layer cleanly into the exported PDF.")
    )
    ConversionIconKind.MERGE -> listOf(
        GalleryStageInfo("Queue", "Select 2+ PDFs", "Orders your PDF documents and optional section separator sheets."),
        GalleryStageInfo("Combine", "Append Page Streams", "Binds sequential pages into a unified master document index."),
        GalleryStageInfo("Master", "Merged PDF Saved", "Delivers a single combined PDF in your local document library.")
    )
    ConversionIconKind.ORGANIZE -> listOf(
        GalleryStageInfo("Grid", "Thumbnail Page Matrix", "Loads page previews so you can spot blank or rotated sheets."),
        GalleryStageInfo("Reorder", "Rotate & Rearrange", "Applies 90°/180°/270° rotation and drag-drop ordering."),
        GalleryStageInfo("Saved", "Rebuilt Page Sequence", "Writes the updated page structure into a clean PDF copy.")
    )
    ConversionIconKind.COMPRESS_PDF -> listOf(
        GalleryStageInfo("Analyze", "Inspect Page Bitmaps", "Measures embedded image payloads and redundant metadata bloat."),
        GalleryStageInfo("Optimize", "Resample & Strip", "Fast targets extreme shrink; High-Quality preserves crisp clarity."),
        GalleryStageInfo("Smaller", "Reduced PDF Size", "Reports exact byte savings and exports your compact PDF.")
    )
    ConversionIconKind.PDF_TO_TXT -> listOf(
        GalleryStageInfo("PDF In", "Scan Text Objects", "Traverses each PDF page locally without internet access."),
        GalleryStageInfo("Decode", "Clean UTF-8 Normalize", "Normalizes line breaks and page delimiters into clean text."),
        GalleryStageInfo("TXT Out", "Plain Text Saved", "Ready for instant reading or sharing in the built-in TXT Viewer.")
    )
    ConversionIconKind.TXT_TO_PDF -> listOf(
        GalleryStageInfo("TXT In", "Load Plain Text File", "Detects UTF-8 / UTF-16 encoding and wraps long lines."),
        GalleryStageInfo("Paginate", "Margins & Line Wrap", "Typesets monospace/clean paragraphs across A4 PDF sheets."),
        GalleryStageInfo("PDF Out", "Compiled Document", "Opens immediately in the PDF Reader for markup or sharing.")
    )
}

@Composable
private fun ConversionWorkflowCanvas(
    iconKind: ConversionIconKind,
    accentColor: Color,
    activeStage: Int,
    qualityMode: ConversionQualityMode,
    isPlaying: Boolean,
    accessibilityLabel: String,
    modifier: Modifier = Modifier
) {
    val stageProgress by animateFloatAsState(
        targetValue = activeStage / 2f,
        animationSpec = tween(
            durationMillis = if (qualityMode == ConversionQualityMode.FAST) 360 else 560,
            easing = FastOutSlowInEasing
        ),
        label = "GalleryStageProgress"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "GallerySweep")
    val sweepPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (qualityMode == ConversionQualityMode.FAST) 1100 else 1700,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "SweepPhase"
    )
    val effectiveSweep = if (isPlaying) sweepPhase else 0.5f

    Canvas(
        modifier = modifier.semantics {
            contentDescription = accessibilityLabel
        }
    ) {
        val w = size.width
        val h = size.height
        val centerY = h * 0.54f

        // Subtle connecting track between Input -> Engine -> Output
        val startX = w * 0.17f
        val midX = w * 0.50f
        val endX = w * 0.83f
        drawLine(
            color = AdfBorderGlow,
            start = Offset(startX, centerY),
            end = Offset(endX, centerY),
            strokeWidth = 3.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), phase = effectiveSweep * -22f)
        )

        // Animated progress beam
        val beamEndX = startX + (endX - startX) * (0.15f + stageProgress * 0.85f)
        drawLine(
            color = accentColor.copy(alpha = 0.85f),
            start = Offset(startX, centerY),
            end = Offset(beamEndX, centerY),
            strokeWidth = 3.5.dp.toPx(),
            cap = StrokeCap.Round
        )

        val cardW = (w * 0.16f).coerceIn(38.dp.toPx(), 66.dp.toPx())
        val cardH = (h * 0.56f).coerceIn(48.dp.toPx(), 78.dp.toPx())

        when (iconKind) {
            ConversionIconKind.IMAGES_TO_PDF, ConversionIconKind.PDF_TO_IMAGES -> {
                val stackShift = stageProgress * 10.dp.toPx()
                for (layer in 2 downTo 0) {
                    val ox = if (iconKind == ConversionIconKind.IMAGES_TO_PDF) {
                        startX - cardW * 0.5f + layer * (5.dp.toPx() - stackShift * 0.35f)
                    } else {
                        endX - cardW * 0.5f + (layer - 1) * stackShift
                    }
                    val oy = centerY - cardH * 0.5f - layer * 3.dp.toPx()
                    drawRoundRect(
                        color = if (layer == 0) accentColor.copy(alpha = 0.25f) else AdfSurfaceElevated,
                        topLeft = Offset(ox, oy),
                        size = Size(cardW, cardH),
                        cornerRadius = CornerRadius(6.dp.toPx())
                    )
                    drawRoundRect(
                        color = if (layer == 0) accentColor else AdfTextSecondary.copy(alpha = 0.6f),
                        topLeft = Offset(ox, oy),
                        size = Size(cardW, cardH),
                        cornerRadius = CornerRadius(6.dp.toPx()),
                        style = Stroke(width = 1.8.dp.toPx())
                    )
                }
                // Output page sheet on right or input sheet on left
                val singleX = if (iconKind == ConversionIconKind.IMAGES_TO_PDF) endX - cardW * 0.5f else startX - cardW * 0.5f
                drawDocSheet(singleX, centerY - cardH * 0.5f, cardW, cardH, accentColor, highlighted = activeStage >= 1)
            }

            ConversionIconKind.WATERMARK -> {
                drawDocSheet(startX - cardW * 0.5f, centerY - cardH * 0.5f, cardW, cardH, AdfTextSecondary, highlighted = activeStage == 0)
                drawDocSheet(endX - cardW * 0.5f, centerY - cardH * 0.5f, cardW, cardH, accentColor, highlighted = activeStage >= 1)
                // Diagonal rotating watermark stamp on output document
                val stampCenter = Offset(endX, centerY)
                rotate(degrees = -28f + effectiveSweep * 8f, pivot = stampCenter) {
                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.3f + stageProgress * 0.5f),
                        topLeft = Offset(stampCenter.x - cardW * 0.52f, stampCenter.y - 8.dp.toPx()),
                        size = Size(cardW * 1.04f, 16.dp.toPx()),
                        cornerRadius = CornerRadius(4.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }

            ConversionIconKind.MERGE -> {
                val mergePull = stageProgress * (w * 0.11f)
                drawDocSheet(startX - cardW * 0.5f + mergePull * 0.5f, centerY - cardH * 0.55f, cardW * 0.85f, cardH * 0.85f, AdfAmber, highlighted = true)
                drawDocSheet(startX - cardW * 0.35f + mergePull * 0.5f, centerY - cardH * 0.35f, cardW * 0.85f, cardH * 0.85f, accentColor, highlighted = true)
                drawDocSheet(endX - cardW * 0.5f, centerY - cardH * 0.5f, cardW, cardH * 1.05f, accentColor, highlighted = activeStage == 2)
            }

            ConversionIconKind.ORGANIZE -> {
                val boxS = cardW * 0.45f
                val gridOriginX = midX - boxS - 4.dp.toPx()
                val gridOriginY = centerY - boxS - 4.dp.toPx()
                val rotDeg = stageProgress * 90f
                for (i in 0 until 4) {
                    val col = i % 2
                    val row = i / 2
                    val bx = gridOriginX + col * (boxS + 8.dp.toPx())
                    val by = gridOriginY + row * (boxS + 8.dp.toPx())
                    val pivot = Offset(bx + boxS * 0.5f, by + boxS * 0.5f)
                    rotate(degrees = if (i == 1) rotDeg else 0f, pivot = pivot) {
                        drawRoundRect(
                            color = if (i == 1) accentColor.copy(alpha = 0.28f) else AdfSurfaceElevated,
                            topLeft = Offset(bx, by),
                            size = Size(boxS, boxS),
                            cornerRadius = CornerRadius(4.dp.toPx())
                        )
                        drawRoundRect(
                            color = if (i == 1) accentColor else AdfTextSecondary.copy(alpha = 0.7f),
                            topLeft = Offset(bx, by),
                            size = Size(boxS, boxS),
                            cornerRadius = CornerRadius(4.dp.toPx()),
                            style = Stroke(width = 1.6.dp.toPx())
                        )
                    }
                }
            }

            ConversionIconKind.COMPRESS_PDF -> {
                val shrinkFactor = if (qualityMode == ConversionQualityMode.FAST) {
                    1f - stageProgress * 0.44f
                } else {
                    1f - stageProgress * 0.24f
                }
                drawDocSheet(startX - cardW * 0.55f, centerY - cardH * 0.55f, cardW * 1.1f, cardH * 1.1f, AdfTextSecondary, highlighted = activeStage == 0)
                val outW = cardW * shrinkFactor
                val outH = cardH * shrinkFactor
                drawDocSheet(endX - outW * 0.5f, centerY - outH * 0.5f, outW, outH, AdfEmerald, highlighted = activeStage >= 1)
            }

            else -> {
                // Document Transformation (WORD_TO_PDF, PDF_TO_WORD, PDF_TO_TXT, TXT_TO_PDF)
                drawDocSheet(startX - cardW * 0.5f, centerY - cardH * 0.5f, cardW, cardH, AdfTextSecondary, highlighted = activeStage == 0)
                drawDocSheet(endX - cardW * 0.5f, centerY - cardH * 0.5f, cardW, cardH, accentColor, highlighted = activeStage >= 1)
            }
        }

        // Central Engine Core Node pulsing cleanly during Engine / Transform stage
        val coreScale = 1f + (if (activeStage == 1) 0.16f * kotlin.math.sin(effectiveSweep * Math.PI).toFloat() else 0f)
        val coreRadius = 15.dp.toPx() * coreScale
        drawCircle(
            color = accentColor.copy(alpha = if (activeStage == 1) 0.28f else 0.14f),
            radius = coreRadius * 1.35f,
            center = Offset(midX, centerY)
        )
        drawCircle(
            color = AdfObsidianSurface,
            radius = coreRadius,
            center = Offset(midX, centerY)
        )
        drawCircle(
            color = accentColor,
            radius = coreRadius,
            center = Offset(midX, centerY),
            style = Stroke(width = 2.2.dp.toPx())
        )
        // Animated packet dot moving across track
        val packetX = startX + (endX - startX) * ((effectiveSweep + stageProgress * 0.5f) % 1f)
        drawCircle(
            color = Color.White,
            radius = 3.5.dp.toPx(),
            center = Offset(packetX, centerY)
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDocSheet(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    strokeColor: Color,
    highlighted: Boolean
) {
    drawRoundRect(
        color = if (highlighted) strokeColor.copy(alpha = 0.2f) else AdfSurfaceElevated,
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = CornerRadius(6.dp.toPx())
    )
    drawRoundRect(
        color = if (highlighted) strokeColor else AdfTextSecondary.copy(alpha = 0.7f),
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = CornerRadius(6.dp.toPx()),
        style = Stroke(width = 1.8.dp.toPx())
    )
    // Interior text/content lines
    val pad = width * 0.2f
    val lineColor = if (highlighted) AdfTextPrimary else AdfTextMuted
    for (lineIdx in 0..2) {
        val ly = top + height * (0.28f + lineIdx * 0.22f)
        val lineEnd = left + width - pad - (if (lineIdx == 2) width * 0.2f else 0f)
        if (lineEnd > left + pad) {
            drawLine(
                color = lineColor.copy(alpha = 0.75f),
                start = Offset(left + pad, ly),
                end = Offset(lineEnd, ly),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}
