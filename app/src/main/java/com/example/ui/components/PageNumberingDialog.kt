package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.pdf.PdfPageNumberingEngine
import com.example.data.pdf.PdfPageRangeParser
import com.example.ui.theme.*
import kotlin.math.roundToInt

/**
 * Interactive Vector Page Numbering Studio (Feature 26).
 * Configures Header/Footer zone, Left/Center/Right alignment, 1 / I / i / A / a numbering style,
 * start offset, prefix/suffix, range spec, skip cover page toggle, font size, and color,
 * with a live sheet preview and Save Copy vs Overwrite Original actions.
 */
@Composable
fun PageNumberingDialog(
    totalPages: Int,
    onDismiss: () -> Unit,
    onApply: (options: PdfPageNumberingEngine.PageNumberingOptions, overwriteOriginal: Boolean) -> Unit
) {
    var zone by remember { mutableStateOf(PdfPageNumberingEngine.Zone.FOOTER) }
    var alignment by remember { mutableStateOf(PdfPageNumberingEngine.HorizontalAlign.CENTER) }
    var format by remember { mutableStateOf(PdfPageNumberingEngine.NumberFormat.ARABIC) }
    var startNumberText by remember { mutableStateOf("1") }
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var pageRangeSpec by remember { mutableStateOf("") }
    var skipFirstPage by remember { mutableStateOf(false) }
    var fontSizePt by remember { mutableFloatStateOf(11f) }
    var colorHex by remember { mutableLongStateOf(0xFF334155L) }
    var overwriteOriginal by remember { mutableStateOf(false) }

    val startNumber = (startNumberText.toIntOrNull() ?: 1).coerceAtLeast(1)
    val isRangeValid = pageRangeSpec.isBlank() || PdfPageRangeParser.isValidSpec(pageRangeSpec, totalPages.coerceAtLeast(1))
    val formattedPreview = remember(startNumber, format, prefix, suffix) {
        PdfPageNumberingEngine.formatPageNumber(startNumber, format, prefix, suffix)
    }

    val colors = listOf(
        0xFF334155L to "Slate",
        0xFF0F172AL to "Obsidian",
        0xFFDC2626L to "Crimson",
        0xFF2563EBL to "Blue",
        0xFF059669L to "Green"
    )

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurfaceElevated),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .padding(vertical = 12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(AdfElectricCyan.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.FormatListNumbered,
                                contentDescription = null,
                                tint = AdfElectricCyan,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Add Page Numbers",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = AcrobatTextPrimary
                            )
                            Text(
                                text = "Lossless vector text ($totalPages pages)",
                                style = MaterialTheme.typography.labelSmall,
                                color = AcrobatTextSecondary
                            )
                        }
                    }

                    IconButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = AcrobatTextSecondary)
                    }
                }

                // Live Sheet Preview Card
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = PaperWhite),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(116.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = 18.dp),
                            verticalArrangement = Arrangement.SpaceEvenly
                        ) {
                            repeat(4) { idx ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(if (idx == 0) 0.55f else 0.92f)
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(2.5.dp))
                                        .background(Color(0xFFE2E8F0))
                                )
                            }
                        }

                        val align = when (zone to alignment) {
                            PdfPageNumberingEngine.Zone.HEADER to PdfPageNumberingEngine.HorizontalAlign.LEFT -> Alignment.TopStart
                            PdfPageNumberingEngine.Zone.HEADER to PdfPageNumberingEngine.HorizontalAlign.CENTER -> Alignment.TopCenter
                            PdfPageNumberingEngine.Zone.HEADER to PdfPageNumberingEngine.HorizontalAlign.RIGHT -> Alignment.TopEnd
                            PdfPageNumberingEngine.Zone.FOOTER to PdfPageNumberingEngine.HorizontalAlign.LEFT -> Alignment.BottomStart
                            PdfPageNumberingEngine.Zone.FOOTER to PdfPageNumberingEngine.HorizontalAlign.CENTER -> Alignment.BottomCenter
                            else -> Alignment.BottomEnd
                        }
                        Text(
                            text = formattedPreview,
                            color = Color(colorHex),
                            fontSize = fontSizePt.coerceIn(9f, 16f).sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .align(align)
                                .testTag("page_number_preview_badge")
                        )
                    }
                }

                // Zone & Horizontal Alignment
                Text("Placement", style = MaterialTheme.typography.labelSmall, color = AcrobatTextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PdfPageNumberingEngine.Zone.entries.forEach { z ->
                        FilterChip(
                            selected = zone == z,
                            onClick = { zone = z },
                            label = { Text(z.name.lowercase().replaceFirstChar { it.uppercase() }, fontSize = 11.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("page_number_zone_${z.name.lowercase()}")
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PdfPageNumberingEngine.HorizontalAlign.entries.forEach { a ->
                        FilterChip(
                            selected = alignment == a,
                            onClick = { alignment = a },
                            label = { Text(a.name.lowercase().replaceFirstChar { it.uppercase() }, fontSize = 11.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("page_number_align_${a.name.lowercase()}")
                        )
                    }
                }

                // Number Style
                Text("Number Format", style = MaterialTheme.typography.labelSmall, color = AcrobatTextSecondary)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PdfPageNumberingEngine.NumberFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = format == fmt,
                            onClick = { format = fmt },
                            label = { Text(fmt.sample, fontSize = 11.sp) },
                            modifier = Modifier.testTag("page_number_format_${fmt.name.lowercase()}")
                        )
                    }
                }

                // Start Number, Prefix & Suffix
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = startNumberText,
                        onValueChange = { startNumberText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Start #") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(0.8f)
                            .testTag("page_number_start_input")
                    )
                    OutlinedTextField(
                        value = prefix,
                        onValueChange = { prefix = it },
                        label = { Text("Prefix") },
                        placeholder = { Text("Page ") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = suffix,
                        onValueChange = { suffix = it },
                        label = { Text("Suffix") },
                        placeholder = { Text(" / $totalPages") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Range Spec & Skip First Page
                OutlinedTextField(
                    value = pageRangeSpec,
                    onValueChange = { pageRangeSpec = it },
                    label = { Text("Page Range (blank = all pages)") },
                    placeholder = { Text("e.g. 2-5, 7-end") },
                    isError = !isRangeValid,
                    supportingText = if (!isRangeValid) {
                        { Text("Enter valid 1-based ranges like 1-3, 5, 7-end", color = Color(0xFFEF4444)) }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("page_number_range_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Skip First / Cover Page", style = MaterialTheme.typography.bodySmall, color = AcrobatTextPrimary, fontWeight = FontWeight.SemiBold)
                        Text("Do not stamp page 1", style = MaterialTheme.typography.labelSmall, color = AcrobatTextMuted)
                    }
                    Switch(
                        checked = skipFirstPage,
                        onCheckedChange = { skipFirstPage = it },
                        modifier = Modifier.testTag("page_number_skip_first_switch"),
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = CrimsonPrimary)
                    )
                }

                // Font size & color
                Column {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Font Size", style = MaterialTheme.typography.labelSmall, color = AcrobatTextSecondary)
                        Text("${fontSizePt.roundToInt()} pt", style = MaterialTheme.typography.labelSmall, color = AdfElectricCyan, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = fontSizePt,
                        onValueChange = { fontSizePt = it },
                        valueRange = 8f..20f,
                        colors = SliderDefaults.colors(thumbColor = AdfElectricCyan, activeTrackColor = AdfElectricCyan)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    colors.forEach { (hex, _) ->
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(hex))
                                .border(
                                    width = if (colorHex == hex) 2.5.dp else 1.dp,
                                    color = if (colorHex == hex) Color.White else AcrobatDarkBorder,
                                    shape = CircleShape
                                )
                                .clickable { colorHex = hex }
                        )
                    }
                }

                // Save target toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Overwrite Original PDF", style = MaterialTheme.typography.bodySmall, color = AcrobatTextPrimary, fontWeight = FontWeight.SemiBold)
                        Text(if (overwriteOriginal) "Updates this PDF directly in place" else "Saves as a new numbered PDF copy", style = MaterialTheme.typography.labelSmall, color = AcrobatTextMuted)
                    }
                    Switch(
                        checked = overwriteOriginal,
                        onCheckedChange = { overwriteOriginal = it },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFFF59E0B))
                    )
                }

                // Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            onApply(
                                PdfPageNumberingEngine.PageNumberingOptions(
                                    zone = zone,
                                    alignment = alignment,
                                    format = format,
                                    startNumber = startNumber,
                                    prefix = prefix,
                                    suffix = suffix,
                                    pageRangeSpec = pageRangeSpec.trim(),
                                    skipFirstPage = skipFirstPage,
                                    fontSizePt = fontSizePt,
                                    colorHex = colorHex
                                ),
                                overwriteOriginal
                            )
                            onDismiss()
                        },
                        enabled = isRangeValid,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary),
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("apply_page_numbering_button")
                    ) {
                        Text(if (overwriteOriginal) "Apply in Place" else "Save Numbered PDF", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
