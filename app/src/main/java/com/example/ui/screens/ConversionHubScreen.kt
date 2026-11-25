package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.ConversionQualityMode
import com.example.ui.PdfViewModel
import com.example.ui.components.AdfIcon
import com.example.ui.theme.*

enum class ConversionIconKind {
    IMAGES_TO_PDF,
    PDF_TO_IMAGES,
    WORD_TO_PDF,
    PDF_TO_WORD,
    WATERMARK,
    MERGE,
    ORGANIZE,
    COMPRESS_PDF,
    PDF_TO_TXT,
    TXT_TO_PDF
}

data class ConversionAction(
    val id: Int,
    val title: String,
    val subtitle: String,
    val tag: String,
    val iconKind: ConversionIconKind,
    val iconBgColor: Color,
    val accentColor: Color,
    val supportedFormats: String,
    val targetTab: Int // Tab index in ToolsScreen
)

/**
 * PDF (AIO) Unified Conversion Hub Screen
 * Displays all 10 on-device document conversion engines with per-card Fast/High-Quality
 * mode toggles and expandable interactive workflow preview galleries.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversionHubScreen(
    viewModel: PdfViewModel,
    onSelectConversion: (Int) -> Unit,
    onBack: () -> Unit
) {
    val activeThemeStyle by ThemeManager.currentTheme.collectAsStateWithLifecycle()
    val qualityModes by viewModel.conversionQualityModes.collectAsStateWithLifecycle()
    val isLiquidTheme = activeThemeStyle == AppThemeStyle.LIQUID_GLASS || activeThemeStyle == AppThemeStyle.FROSTED_CRYSTAL

    var expandedCardId by remember { mutableStateOf<Int?>(null) }

    BackHandler {
        if (expandedCardId != null) {
            expandedCardId = null
        } else {
            onBack()
        }
    }

    val conversions = remember {
        listOf(
            ConversionAction(
                id = 0,
                title = "Images to PDF",
                subtitle = "Compile camera photos & graphic files into formatted PDF sheets",
                tag = "MOST POPULAR",
                iconKind = ConversionIconKind.IMAGES_TO_PDF,
                iconBgColor = AdfCoral.copy(alpha = 0.15f),
                accentColor = AdfCoral,
                supportedFormats = "PNG, JPG, JPEG, WebP, GIF, BMP, HEIF",
                targetTab = 0
            ),
            ConversionAction(
                id = 1,
                title = "PDF to Images",
                subtitle = "Render and export PDF pages as high-resolution image files or ZIP archive",
                tag = "ULTRA HD (216 DPI)",
                iconKind = ConversionIconKind.PDF_TO_IMAGES,
                iconBgColor = AdfElectricCyan.copy(alpha = 0.15f),
                accentColor = AdfElectricCyan,
                supportedFormats = "Lossless PNG, JPEG (72, 144, 216 DPI)",
                targetTab = 1
            ),
            ConversionAction(
                id = 2,
                title = "Word to PDF",
                subtitle = "Convert Microsoft Word documents into standardized PDF pages",
                tag = "OPENXML PARSER",
                iconKind = ConversionIconKind.WORD_TO_PDF,
                iconBgColor = AdfVibrantBlue.copy(alpha = 0.15f),
                accentColor = Color(0xFF60A5FA),
                supportedFormats = ".docx, .doc, OpenDocument Text",
                targetTab = 2
            ),
            ConversionAction(
                id = 3,
                title = "PDF to Word (.docx)",
                subtitle = "Extract document content, structure, and text into editable Microsoft Word",
                tag = "EDITABLE DOCX",
                iconKind = ConversionIconKind.PDF_TO_WORD,
                iconBgColor = AdfEmerald.copy(alpha = 0.15f),
                accentColor = AdfEmerald,
                supportedFormats = "Microsoft Word (.docx), Google Docs ready",
                targetTab = 3
            ),
            ConversionAction(
                id = 4,
                title = "Watermark Studio",
                subtitle = "Apply custom watermark text, rotation angle (0°-90°), opacity, and tiled patterns",
                tag = "CUSTOM BRANDING",
                iconKind = ConversionIconKind.WATERMARK,
                iconBgColor = AdfCyberViolet.copy(alpha = 0.15f),
                accentColor = AdfCyberViolet,
                supportedFormats = "Any PDF (Presets: CONFIDENTIAL, DRAFT, APPROVED, etc.)",
                targetTab = 4
            ),
            ConversionAction(
                id = 5,
                title = "Merge Multiple PDFs",
                subtitle = "Combine 2 or more PDF documents into a single master document",
                tag = "BATCH COMBINE",
                iconKind = ConversionIconKind.MERGE,
                iconBgColor = AdfAmber.copy(alpha = 0.15f),
                accentColor = AdfAmber,
                supportedFormats = "Multiple PDF files in custom sequence",
                targetTab = 5
            ),
            ConversionAction(
                id = 6,
                title = "Organize & Rotate Pages",
                subtitle = "Reorder pages, rotate 90°/180°/270°, and remove unwanted sheets",
                tag = "PAGE MANAGER",
                iconKind = ConversionIconKind.ORGANIZE,
                iconBgColor = Color(0xFFEC4899).copy(alpha = 0.15f),
                accentColor = Color(0xFFF472B6),
                supportedFormats = "Visual thumbnail page grid",
                targetTab = 6
            ),
            ConversionAction(
                id = 7,
                title = "Compress PDF File",
                subtitle = "Shrink PDF file size by downsampling images & stripping redundant metadata",
                tag = "FILE OPTIMIZER",
                iconKind = ConversionIconKind.COMPRESS_PDF,
                iconBgColor = AdfElectricCyan.copy(alpha = 0.15f),
                accentColor = AdfElectricCyan,
                supportedFormats = "Low / Medium / Extreme compression profiles",
                targetTab = 7
            ),
            ConversionAction(
                id = 8,
                title = "PDF to TXT",
                subtitle = "Extract clean UTF-8 readable text from PDF streams & view in TXT Viewer",
                tag = "PLAIN TEXT",
                iconKind = ConversionIconKind.PDF_TO_TXT,
                iconBgColor = Color(0xFF8B5CF6).copy(alpha = 0.15f),
                accentColor = Color(0xFFA78BFA),
                supportedFormats = "UTF-8 Plain Text (.txt)",
                targetTab = 8
            ),
            ConversionAction(
                id = 9,
                title = "TXT to PDF",
                subtitle = "Convert plain text files into cleanly formatted multi-page PDF documents",
                tag = "TEXT COMPILER",
                iconKind = ConversionIconKind.TXT_TO_PDF,
                iconBgColor = Color(0xFF06B6D4).copy(alpha = 0.15f),
                accentColor = Color(0xFF22D3EE),
                supportedFormats = ".txt (UTF-8 / UTF-16)",
                targetTab = 9
            )
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Conversion Hub",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp
                                ),
                                color = AdfTextPrimary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = AdfElectricCyan.copy(alpha = 0.18f)
                            ) {
                                Text(
                                    text = "10 ENGINES",
                                    color = AdfElectricCyan,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = "Tap any card to preview workflow • Toggle Fast / High-Quality",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = AdfElectricCyan
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        AdfIcon.ChevronLeft(size = 22.dp, color = AdfElectricCyan)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isLiquidTheme) Color.Transparent else AdfMidnightBackground
                )
            )
        },
        containerColor = if (isLiquidTheme) Color.Transparent else AdfMidnightBackground
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 48.dp)
        ) {
            // Futuristic Header Banner
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AdfObsidianSurface,
                    border = BorderStroke(
                        1.dp,
                        Brush.linearGradient(listOf(AdfElectricCyan.copy(alpha = 0.45f), AdfVibrantBlue.copy(alpha = 0.45f)))
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(AdfElectricCyan.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            AdfIcon.Conversion(size = 26.dp, isAnimated = true)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Zero-Cloud Local Conversions",
                                color = AdfTextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "100% on-device processing. Tap any engine card for an interactive preview gallery.",
                                color = AdfTextSecondary,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                        }
                    }
                }
            }

            items(conversions, key = { it.id }) { action ->
                val qualityMode = qualityModes[action.id] ?: ConversionQualityMode.HIGH_QUALITY
                val isExpanded = expandedCardId == action.id

                ConversionEngineCard(
                    action = action,
                    qualityMode = qualityMode,
                    isExpanded = isExpanded,
                    onToggleExpand = {
                        expandedCardId = if (isExpanded) null else action.id
                    },
                    onToggleQualityMode = { checked ->
                        viewModel.setConversionQualityMode(
                            engineId = action.id,
                            mode = if (checked) ConversionQualityMode.HIGH_QUALITY else ConversionQualityMode.FAST
                        )
                    },
                    onLaunchTool = { onSelectConversion(action.targetTab) }
                )
            }
        }
    }
}

@Composable
private fun ConversionEngineCard(
    action: ConversionAction,
    qualityMode: ConversionQualityMode,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleQualityMode: (Boolean) -> Unit,
    onLaunchTool: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "CardPressScale"
    )

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = AdfObsidianSurface),
        border = BorderStroke(
            width = if (isExpanded) 1.5.dp else 1.dp,
            brush = Brush.linearGradient(
                listOf(
                    if (isExpanded || isPressed) action.accentColor else AdfBorderGlow,
                    action.accentColor.copy(alpha = if (isExpanded) 0.7f else 0.3f)
                )
            )
        ),
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = interactionSource,
                        indication = ripple(color = action.accentColor),
                        onClickLabel = if (isExpanded) "Collapse preview gallery" else "Expand preview gallery",
                        onClick = onToggleExpand
                    )
                    .padding(2.dp)
                    .semantics {
                        stateDescription = if (isExpanded) "Preview gallery expanded" else "Preview gallery collapsed"
                    }
                    .testTag("conversion_action_${action.id}"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(action.iconBgColor),
                    contentAlignment = Alignment.Center
                ) {
                    ConversionActionLeadingIcon(action)
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = action.title,
                            color = AdfTextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = action.accentColor.copy(alpha = 0.18f)
                        ) {
                            Text(
                                text = action.tag,
                                color = action.accentColor,
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(3.dp))

                    Text(
                        text = action.subtitle,
                        color = AdfTextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "Formats: ${action.supportedFormats}",
                        color = AdfTextMuted,
                        fontSize = 10.5.sp
                    )
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (isExpanded) "Collapse preview gallery" else "Expand preview gallery",
                    tint = action.accentColor,
                    modifier = Modifier.size(24.dp)
                )
            }

            // Dedicated Fast vs High-Quality Conversion Mode Toggle Row
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = AdfSurfaceVariant,
                border = BorderStroke(1.dp, AdfBorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Conversion Mode:",
                                color = AdfTextSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = if (qualityMode == ConversionQualityMode.FAST) {
                                    AdfAmber.copy(alpha = 0.22f)
                                } else {
                                    AdfEmerald.copy(alpha = 0.22f)
                                }
                            ) {
                                Text(
                                    text = qualityMode.label,
                                    color = if (qualityMode == ConversionQualityMode.FAST) Color(0xFFFCD34D) else Color(0xFF6EE7B7),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = "${qualityMode.speedSummary} • ${qualityMode.detailSummary}",
                            color = AdfTextMuted,
                            fontSize = 10.sp
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (qualityMode == ConversionQualityMode.FAST) "Fast" else "HQ",
                            color = AdfTextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Switch(
                            checked = qualityMode == ConversionQualityMode.HIGH_QUALITY,
                            onCheckedChange = onToggleQualityMode,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = AdfMidnightBackground,
                                checkedTrackColor = action.accentColor,
                                uncheckedThumbColor = AdfAmber,
                                uncheckedTrackColor = AdfObsidianSurface,
                                uncheckedBorderColor = AdfAmber.copy(alpha = 0.7f)
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .semantics {
                                    contentDescription = "${action.title} conversion mode switch, fast or high-quality"
                                    stateDescription = qualityMode.label
                                }
                                .testTag("conversion_mode_switch_${action.id}")
                        )
                    }
                }
            }

            // Expandable Interactive Workflow Preview Animation Gallery
            AnimatedVisibility(
                visible = isExpanded,
                enter = fadeIn(tween(220)) + expandVertically(tween(240)),
                exit = fadeOut(tween(160)) + shrinkVertically(tween(200))
            ) {
                ConversionPreviewGallery(
                    action = action,
                    qualityMode = qualityMode,
                    onLaunch = onLaunchTool
                )
            }
        }
    }
}

@Composable
private fun ConversionActionLeadingIcon(action: ConversionAction) {
    when (action.iconKind) {
        ConversionIconKind.IMAGES_TO_PDF -> AdfIcon.Camera(size = 26.dp, primaryColor = action.accentColor)
        ConversionIconKind.PDF_TO_IMAGES -> AdfIcon.Conversion(size = 26.dp, primaryColor = action.accentColor, isAnimated = false)
        ConversionIconKind.WORD_TO_PDF -> AdfIcon.WordDoc(size = 26.dp, primaryColor = action.accentColor)
        ConversionIconKind.PDF_TO_WORD -> AdfIcon.WordDoc(size = 26.dp, primaryColor = action.accentColor)
        ConversionIconKind.WATERMARK -> AdfIcon.Watermark(size = 26.dp, primaryColor = action.accentColor)
        ConversionIconKind.MERGE -> AdfIcon.Merge(size = 26.dp, primaryColor = action.accentColor)
        ConversionIconKind.ORGANIZE -> AdfIcon.Layers(size = 26.dp, primaryColor = action.accentColor)
        ConversionIconKind.COMPRESS_PDF -> AdfIcon.Conversion(size = 26.dp, primaryColor = action.accentColor, isAnimated = true)
        ConversionIconKind.PDF_TO_TXT, ConversionIconKind.TXT_TO_PDF ->
            AdfIcon.FileOpen(size = 26.dp, primaryColor = action.accentColor, accentColor = Color.White)
    }
}
