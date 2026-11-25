package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.AnnotationEntity
import com.example.data.pdf.PdfAcroFormEngine
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FormFieldType(val title: String) {
    TEXT_INPUT("Text Field"),
    CHECKBOX("Checkbox"),
    DATE_PICKER("Date Stamp"),
    SIGNATURE("Signature")
}

data class PlacedFormField(
    val id: Long = System.currentTimeMillis(),
    val type: FormFieldType,
    var xRatio: Float,
    var yRatio: Float,
    var value: String = ""
)

/**
 * Unified Interactive PDF Form Overlay (Feature 4):
 * - Supports genuine native PDF AcroForm fields (`PDTextField`, `PDCheckBox`, `PDRadioButton`, `PDChoice`),
 *   honoring read-only/required/maxLength, XFA read-only warning, Reset with confirmation,
 *   Save Editable (`flatten = false`, default), and optional Flatten PDF export (`flatten = true`).
 * - Also preserves Room-backed / local freeform field placement for flat/non-form PDFs or hybrid pages.
 */
@Composable
fun FormFillOverlay(
    isEditing: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    persistedFields: List<AnnotationEntity> = emptyList(),
    onAddPersistedField: ((type: FormFieldType, xRatio: Float, yRatio: Float, value: String) -> Unit)? = null,
    onUpdatePersistedField: ((AnnotationEntity) -> Unit)? = null,
    onDeletePersistedField: ((Long) -> Unit)? = null,
    acroFormState: PdfAcroFormEngine.AcroFormDocumentState = PdfAcroFormEngine.AcroFormDocumentState(),
    acroFormDraftValues: Map<String, String> = emptyMap(),
    currentPageIndex: Int = 0,
    fittedPageRect: Rect? = null,
    onAcroValueChanged: ((qualifiedName: String, value: String) -> Unit)? = null,
    onResetAcroForm: (() -> Unit)? = null,
    onSaveAcroForm: ((flatten: Boolean) -> Unit)? = null
) {
    val density = LocalDensity.current
    var overlaySizePx by remember { mutableStateOf(IntSize.Zero) }
    var activeTool by remember { mutableStateOf(FormFieldType.TEXT_INPUT) }
    val localFields = remember { mutableStateListOf<PlacedFormField>() }
    var selectedLocalField by remember { mutableStateOf<PlacedFormField?>(null) }
    var selectedEntityField by remember { mutableStateOf<AnnotationEntity?>(null) }
    var inputText by remember { mutableStateOf("") }

    // Native AcroForm UI states
    val hasNativeAcroForm = acroFormState.hasAcroForm && acroFormState.fields.isNotEmpty()
    var showNativeTab by remember(hasNativeAcroForm) { mutableStateOf(hasNativeAcroForm) }
    var editingAcroField by remember { mutableStateOf<PdfAcroFormEngine.AcroFormFieldItem?>(null) }
    var acroInputText by remember { mutableStateOf("") }
    var showResetConfirm by remember { mutableStateOf(false) }

    if (!isEditing) return

    val usePersistence = onAddPersistedField != null
    val activeOriginX = fittedPageRect?.left ?: 0f
    val activeOriginY = fittedPageRect?.top ?: 0f
    val activePageW = fittedPageRect?.width?.takeIf { it > 1f } ?: overlaySizePx.width.toFloat().coerceAtLeast(1f)
    val activePageH = fittedPageRect?.height?.takeIf { it > 1f } ?: overlaySizePx.height.toFloat().coerceAtLeast(1f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { overlaySizePx = it }
            .then(
                if (!showNativeTab) {
                    Modifier.pointerInput(activeTool, usePersistence) {
                        detectTapGestures { offset ->
                            val w = size.width.coerceAtLeast(1)
                            val h = size.height.coerceAtLeast(1)
                            val xRatio = (offset.x / w).coerceIn(0f, 0.92f)
                            val yRatio = (offset.y / h).coerceIn(0f, 0.92f)

                            val defaultValue = when (activeTool) {
                                FormFieldType.TEXT_INPUT -> "Tap to edit"
                                FormFieldType.CHECKBOX -> "✓"
                                FormFieldType.DATE_PICKER -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date())
                                FormFieldType.SIGNATURE -> "[ Signature ]"
                            }

                            if (usePersistence) {
                                onAddPersistedField?.invoke(activeTool, xRatio, yRatio, defaultValue)
                            } else {
                                val newField = PlacedFormField(
                                    type = activeTool,
                                    xRatio = xRatio,
                                    yRatio = yRatio,
                                    value = defaultValue
                                )
                                localFields.add(newField)
                                if (activeTool == FormFieldType.TEXT_INPUT) {
                                    selectedLocalField = newField
                                    inputText = ""
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                }
            )
    ) {
        // XFA Read-Only Warning Banner
        val banner = acroFormState.xfaBannerMessage ?: acroFormState.errorNotice
        if (!banner.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xEE7C2D12),
                border = BorderStroke(1.dp, Color(0xFFF59E0B)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp, start = 14.dp, end = 14.dp)
                    .testTag("xfa_warning_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = banner,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Native AcroForm Interactive Fields Layer
        if (hasNativeAcroForm && showNativeTab && overlaySizePx.width > 0 && overlaySizePx.height > 0) {
            val pageFields = acroFormState.fields.filter { it.pageIndex == currentPageIndex }
            pageFields.forEach { field ->
                val curValue = acroFormDraftValues[field.qualifiedName] ?: field.currentValue
                val leftDp = with(density) { (activeOriginX + field.normLeft * activePageW).toDp() }
                val topDp = with(density) { (activeOriginY + field.normTop * activePageH).toDp() }
                val widthDp = with(density) { (field.normWidth * activePageW).toDp() }.coerceAtLeast(32.dp)
                val heightDp = with(density) { (field.normHeight * activePageH).toDp() }.coerceAtLeast(24.dp)

                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = if (field.isReadOnly) {
                        Color(0xD9334155)
                    } else {
                        AdfMidnightSurface.copy(alpha = 0.88f)
                    },
                    border = BorderStroke(
                        width = 1.5.dp,
                        color = if (field.isReadOnly) Color(0xFF94A3B8) else AdfElectricCyan
                    ),
                    modifier = Modifier
                        .offset(x = leftDp, y = topDp)
                        .defaultMinSize(minWidth = widthDp, minHeight = heightDp)
                        .testTag("acro_field_${field.qualifiedName}")
                        .clickable(enabled = !field.isReadOnly) {
                            when (field.kind) {
                                PdfAcroFormEngine.FieldKind.CHECKBOX -> {
                                    val nextVal = if (curValue.equals("true", true)) "false" else "true"
                                    onAcroValueChanged?.invoke(field.qualifiedName, nextVal)
                                }
                                PdfAcroFormEngine.FieldKind.TEXT,
                                PdfAcroFormEngine.FieldKind.MULTILINE_TEXT,
                                PdfAcroFormEngine.FieldKind.RADIO,
                                PdfAcroFormEngine.FieldKind.CHOICE -> {
                                    acroInputText = curValue
                                    editingAcroField = field
                                }
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when (field.kind) {
                            PdfAcroFormEngine.FieldKind.CHECKBOX -> {
                                val checked = curValue.equals("true", ignoreCase = true)
                                Icon(
                                    imageVector = if (checked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                    contentDescription = field.displayLabel,
                                    tint = if (checked) Color(0xFF10B981) else AdfElectricCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            else -> {
                                if (field.isReadOnly) {
                                    Icon(Icons.Default.Lock, contentDescription = "Read Only", tint = Color(0xFFCBD5E1), modifier = Modifier.size(12.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                val displayTxt = curValue.ifBlank {
                                    if (field.isRequired) "${field.displayLabel} *" else field.displayLabel
                                }
                                Text(
                                    text = displayTxt,
                                    color = if (curValue.isBlank()) Color(0xFF94A3B8) else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = if (field.kind == PdfAcroFormEngine.FieldKind.MULTILINE_TEXT) 3 else 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Freeform Persisted / Local Fields Layer (visible in Freeform tab or when no AcroForm)
        if (!showNativeTab) {
            if (usePersistence) {
                persistedFields.forEach { entity ->
                    val isCheckbox = entity.extraData.contains("CHECKBOX")
                    val offsetX = if (overlaySizePx.width > 0) with(density) { (entity.posX * overlaySizePx.width).toDp() } else 0.dp
                    val offsetY = if (overlaySizePx.height > 0) with(density) { (entity.posY * overlaySizePx.height).toDp() } else 0.dp
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = AdfMidnightSurface.copy(alpha = 0.92f),
                        border = CardDefaults.outlinedCardBorder().copy(
                            brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(AdfElectricCyan, AdfVibrantBlue))
                        ),
                        modifier = Modifier
                            .offset(x = offsetX, y = offsetY)
                            .clickable {
                                if (isCheckbox) {
                                    val nextVal = if (entity.textContent == "✓" || entity.textContent == "true") "☐" else "✓"
                                    onUpdatePersistedField?.invoke(entity.copy(textContent = nextVal))
                                } else {
                                    selectedEntityField = entity
                                    inputText = if (entity.textContent == "Tap to edit") "" else entity.textContent
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = entity.textContent.ifBlank { "Tap to edit" },
                                color = AdfElectricCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Delete Field",
                                tint = Color(0xFFEF4444),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { onDeletePersistedField?.invoke(entity.id) }
                            )
                        }
                    }
                }
            } else {
                localFields.forEach { field ->
                    val offsetX = if (overlaySizePx.width > 0) with(density) { (field.xRatio * overlaySizePx.width).toDp() } else 0.dp
                    val offsetY = if (overlaySizePx.height > 0) with(density) { (field.yRatio * overlaySizePx.height).toDp() } else 0.dp
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = AdfMidnightSurface.copy(alpha = 0.9f),
                        border = CardDefaults.outlinedCardBorder().copy(
                            brush = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(AdfElectricCyan, AdfVibrantBlue))
                        ),
                        modifier = Modifier
                            .offset(x = offsetX, y = offsetY)
                            .clickable {
                                if (field.type == FormFieldType.CHECKBOX) {
                                    field.value = if (field.value == "☑" || field.value == "✓") "☐" else "✓"
                                } else {
                                    selectedLocalField = field
                                    inputText = field.value
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = field.value,
                                color = AdfElectricCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Delete Field",
                                tint = Color.Red.copy(alpha = 0.8f),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { localFields.remove(field) }
                            )
                        }
                    }
                }
            }
        }

        // Bottom Form Fill Control Toolbar
        Surface(
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = AdfObsidianSurface,
            tonalElevation = 12.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .testTag("form_fill_toolbar")
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Edit, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (showNativeTab) {
                                "Interactive Form (${acroFormState.fields.size} PDF fields)"
                            } else {
                                "Form Fill Assistant (Tap page to place)"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = AdfTextPrimary
                        )
                    }

                    TextButton(onClick = onClose, modifier = Modifier.testTag("close_form_fill_button")) {
                        Text("Done", color = AdfElectricCyan, fontWeight = FontWeight.Bold)
                    }
                }

                // Mode Switcher if PDF has native AcroForm fields
                if (hasNativeAcroForm) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = showNativeTab,
                            onClick = { showNativeTab = true },
                            label = { Text("PDF Form Fields (${acroFormState.fields.size})", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = !showNativeTab,
                            onClick = { showNativeTab = false },
                            label = { Text("Add Freeform Field", fontSize = 11.sp) }
                        )
                    }
                }

                if (showNativeTab && hasNativeAcroForm) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showResetConfirm = true },
                            enabled = !acroFormState.hasXfaForm && onResetAcroForm != null,
                            modifier = Modifier.testTag("acro_reset_form_button")
                        ) {
                            Text("Reset", color = Color(0xFFF59E0B), fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onSaveAcroForm?.invoke(false) },
                            enabled = !acroFormState.hasXfaForm && onSaveAcroForm != null,
                            colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary),
                            modifier = Modifier.testTag("acro_save_editable_button")
                        ) {
                            Text("Save Editable", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { onSaveAcroForm?.invoke(true) },
                            enabled = !acroFormState.hasXfaForm && onSaveAcroForm != null,
                            modifier = Modifier.testTag("acro_flatten_export_button")
                        ) {
                            Text("Flatten PDF", color = AdfElectricCyan, fontSize = 12.sp)
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FormFieldType.entries.forEach { type ->
                            val isSelected = activeTool == type
                            FilterChip(
                                selected = isSelected,
                                onClick = { activeTool = type },
                                label = { Text(type.title, fontSize = 11.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CrimsonPrimary,
                                    selectedLabelColor = Color.White
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    // Native AcroForm Field Value / Option Picker Dialog
    editingAcroField?.let { targetField ->
        AlertDialog(
            onDismissRequest = { editingAcroField = null },
            containerColor = AcrobatDarkSurfaceElevated,
            title = {
                Column {
                    Text(targetField.displayLabel, color = AcrobatTextPrimary, fontWeight = FontWeight.Bold)
                    if (targetField.isRequired) {
                        Text("Required field", color = Color(0xFFF59E0B), fontSize = 11.sp)
                    }
                }
            },
            text = {
                when (targetField.kind) {
                    PdfAcroFormEngine.FieldKind.RADIO,
                    PdfAcroFormEngine.FieldKind.CHOICE -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (targetField.options.isEmpty()) {
                                OutlinedTextField(
                                    value = acroInputText,
                                    onValueChange = { acroInputText = it },
                                    label = { Text("Selected Option") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                targetField.options.forEach { opt ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                onAcroValueChanged?.invoke(targetField.qualifiedName, opt)
                                                editingAcroField = null
                                            }
                                            .padding(vertical = 6.dp)
                                    ) {
                                        RadioButton(
                                            selected = acroInputText == opt,
                                            onClick = {
                                                onAcroValueChanged?.invoke(targetField.qualifiedName, opt)
                                                editingAcroField = null
                                            }
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(opt, color = AcrobatTextPrimary)
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val isMultiline = targetField.kind == PdfAcroFormEngine.FieldKind.MULTILINE_TEXT
                        val maxLen = targetField.maxLength
                        OutlinedTextField(
                            value = acroInputText,
                            onValueChange = { raw ->
                                acroInputText = if (maxLen > 0) raw.take(maxLen) else raw
                            },
                            label = {
                                Text(if (maxLen > 0) "Value (${acroInputText.length}/$maxLen)" else "Value")
                            },
                            singleLine = !isMultiline,
                            minLines = if (isMultiline) 3 else 1,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = AcrobatTextPrimary,
                                unfocusedTextColor = AcrobatTextPrimary,
                                focusedBorderColor = CrimsonPrimary,
                                unfocusedBorderColor = AcrobatDarkBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("acro_value_input")
                        )
                    }
                }
            },
            confirmButton = {
                if (targetField.kind != PdfAcroFormEngine.FieldKind.RADIO &&
                    targetField.kind != PdfAcroFormEngine.FieldKind.CHOICE ||
                    targetField.options.isEmpty()
                ) {
                    Button(
                        onClick = {
                            onAcroValueChanged?.invoke(targetField.qualifiedName, acroInputText)
                            editingAcroField = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary)
                    ) {
                        Text("Apply")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { editingAcroField = null }) {
                    Text("Cancel", color = AcrobatTextSecondary)
                }
            }
        )
    }

    // Confirm Reset AcroForm Dialog
    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = AcrobatDarkSurfaceElevated,
            title = { Text("Reset Form Fields?", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "All filled values on interactive PDF form fields will be restored to the document's default values.",
                    color = AcrobatTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirm = false
                        onResetAcroForm?.invoke()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) {
                    Text("Reset All Fields")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Cancel", color = AcrobatTextSecondary)
                }
            }
        )
    }

    // Input Dialog for editing persisted or local freeform field text
    if (selectedLocalField != null || selectedEntityField != null) {
        AlertDialog(
            onDismissRequest = {
                selectedLocalField = null
                selectedEntityField = null
            },
            containerColor = AcrobatDarkSurfaceElevated,
            title = { Text("Edit Form Value", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    label = { Text("Value") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = AcrobatTextPrimary,
                        unfocusedTextColor = AcrobatTextPrimary,
                        focusedBorderColor = CrimsonPrimary,
                        unfocusedBorderColor = AcrobatDarkBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        selectedLocalField?.let { it.value = inputText.ifBlank { "Tap to edit" } }
                        selectedEntityField?.let { entity ->
                            onUpdatePersistedField?.invoke(entity.copy(textContent = inputText.ifBlank { "Tap to edit" }))
                        }
                        selectedLocalField = null
                        selectedEntityField = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        selectedLocalField = null
                        selectedEntityField = null
                    }
                ) {
                    Text("Cancel", color = AcrobatTextSecondary)
                }
            }
        )
    }
}
