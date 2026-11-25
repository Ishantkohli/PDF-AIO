package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.pdf.PdfRedactionEngine
import com.example.ui.theme.*

@Composable
fun SearchAndRedactDialog(
    currentPage: Int,
    onDismiss: () -> Unit,
    onScan: (
        query: String,
        preset: PdfRedactionEngine.SensitivePatternPreset,
        currentPageOnly: Boolean,
        callback: (Result<List<PdfRedactionEngine.SearchRedactMatch>>) -> Unit
    ) -> Unit,
    onQueueSelected: (List<PdfRedactionEngine.SearchRedactMatch>) -> Unit
) {
    var selectedPreset by remember { mutableStateOf(PdfRedactionEngine.SensitivePatternPreset.CUSTOM_TEXT) }
    var query by remember { mutableStateOf("") }
    var currentPageOnly by remember { mutableStateOf(false) }
    var isScanning by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var matches by remember { mutableStateOf<List<PdfRedactionEngine.SearchRedactMatch>>(emptyList()) }
    val selectedIds = remember { mutableStateListOf<String>() }

    val needsQueryInput = selectedPreset == PdfRedactionEngine.SensitivePatternPreset.CUSTOM_TEXT ||
        selectedPreset == PdfRedactionEngine.SensitivePatternPreset.REGEX

    val dialogScroll = rememberScrollState()
    LaunchedEffect(matches.size) {
        if (matches.isNotEmpty()) {
            dialogScroll.animateScrollTo(dialogScroll.maxValue)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AcrobatDarkSurfaceElevated,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.FindReplace, contentDescription = null, tint = AdfAmber, modifier = Modifier.size(22.dp))
                Text("Search & Redact", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().verticalScroll(dialogScroll)
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(PdfRedactionEngine.SensitivePatternPreset.entries) { preset ->
                        FilterChip(
                            selected = selectedPreset == preset,
                            onClick = {
                                selectedPreset = preset
                                scanError = null
                            },
                            label = { Text(preset.label, fontSize = 11.sp) },
                            modifier = Modifier.testTag("redact_preset_${preset.name.lowercase()}")
                        )
                    }
                }

                if (needsQueryInput) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = {
                            Text(
                                if (selectedPreset == PdfRedactionEngine.SensitivePatternPreset.REGEX) {
                                    "Regex Pattern"
                                } else {
                                    "Exact Text to Redact"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("redact_search_input")
                    )
                } else {
                    Text(
                        text = "Preset: ${selectedPreset.patternDescription}",
                        color = AdfElectricCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Current page only (P${currentPage + 1})", color = AcrobatTextSecondary, fontSize = 12.sp)
                    Switch(
                        checked = currentPageOnly,
                        onCheckedChange = { currentPageOnly = it },
                        modifier = Modifier.testTag("redact_current_page_switch")
                    )
                }

                Button(
                    onClick = {
                        isScanning = true
                        scanError = null
                        onScan(query, selectedPreset, currentPageOnly) { res ->
                            isScanning = false
                            res.onSuccess { list ->
                                matches = list
                                selectedIds.clear()
                                selectedIds.addAll(list.map { it.id })
                                if (list.isEmpty()) {
                                    scanError = "No matching text found."
                                }
                            }.onFailure { err ->
                                matches = emptyList()
                                scanError = err.localizedMessage ?: "Scan failed."
                            }
                        }
                    },
                    enabled = !isScanning && (!needsQueryInput || query.isNotBlank()),
                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan, contentColor = AdfMidnightBackground),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("redact_scan_button")
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(color = AdfMidnightBackground, modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Scan Document", fontWeight = FontWeight.Bold)
                    }
                }

                scanError?.let { msg ->
                    Text(msg, color = AdfCoral, fontSize = 11.5.sp)
                }

                if (matches.isNotEmpty()) {
                    Text(
                        text = "${matches.size} match(es) found • ${selectedIds.size} selected",
                        color = Color(0xFF10B981),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        matches.forEach { m ->
                            val isChecked = selectedIds.contains(m.id)
                            Surface(
                                onClick = {
                                    if (isChecked) selectedIds.remove(m.id) else selectedIds.add(m.id)
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = AcrobatDarkSurface,
                                border = BorderStroke(1.dp, if (isChecked) AdfAmber else AcrobatDarkBorder),
                                modifier = Modifier.fillMaxWidth().testTag("redact_match_${m.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            if (checked && !isChecked) selectedIds.add(m.id)
                                            else if (!checked) selectedIds.remove(m.id)
                                        }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "P${m.pageIndex + 1}: ${m.matchedText}",
                                            color = AcrobatTextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = m.snippet,
                                            color = AcrobatTextSecondary,
                                            fontSize = 10.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val picked = matches.filter { selectedIds.contains(it.id) }
                    onQueueSelected(picked)
                },
                enabled = selectedIds.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626), contentColor = Color.White),
                modifier = Modifier.testTag("redact_queue_selected_button")
            ) {
                Text("Mark ${selectedIds.size} for Redaction", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = AcrobatTextSecondary)
            }
        }
    )
}
