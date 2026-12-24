package com.example.data.pdf

import android.content.Context
import android.util.Log
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Genuine PDF AcroForm inspection, interactive editing, reset, editable saving,
 * XFA read-only detection, and optional archival flattening powered by PDFBox.
 */
object PdfAcroFormEngine {

    private const val TAG = "PdfAcroFormEngine"

    enum class FieldKind {
        TEXT,
        MULTILINE_TEXT,
        CHECKBOX,
        RADIO,
        CHOICE
    }

    data class AcroFormFieldItem(
        val qualifiedName: String,
        val displayLabel: String,
        val kind: FieldKind,
        val pageIndex: Int,
        val normLeft: Float,
        val normTop: Float,
        val normWidth: Float,
        val normHeight: Float,
        val currentValue: String,
        val defaultValue: String,
        val options: List<String> = emptyList(),
        val isReadOnly: Boolean = false,
        val isRequired: Boolean = false,
        val maxLength: Int = 0
    )

    data class AcroFormDocumentState(
        val hasAcroForm: Boolean = false,
        val hasXfaForm: Boolean = false,
        val fields: List<AcroFormFieldItem> = emptyList(),
        val errorNotice: String? = null
    ) {
        val xfaBannerMessage: String?
            get() = if (hasXfaForm) {
                "Dynamic XFA form detected: XFA fields are shown read-only/limited to prevent data corruption."
            } else null
    }

    suspend fun inspectAcroForm(
        context: Context,
        pdfFile: File,
        password: String = ""
    ): AcroFormDocumentState = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pdfFile.length() == 0L) {
            return@withContext AcroFormDocumentState()
        }
        PdfBoxInitializer.ensureInitialized(context)

        try {
            PDDocument.load(pdfFile, password).use { doc ->
                if (doc.isEncrypted && doc.currentAccessPermission?.canFillInForm() == false) {
                    return@withContext AcroFormDocumentState(
                        errorNotice = "Form filling is restricted by this PDF's permissions."
                    )
                }
                val acroForm = doc.documentCatalog?.acroForm ?: return@withContext AcroFormDocumentState()
                val hasXfa = runCatching { acroForm.hasXFA() }.getOrDefault(false)
                val pageMap = HashMap<PDPage, Int>(doc.numberOfPages)
                for (i in 0 until doc.numberOfPages) {
                    pageMap[doc.getPage(i)] = i
                }

                val parsedFields = mutableListOf<AcroFormFieldItem>()
                for (field in acroForm.fieldTree) {
                    if (field.widgets.isNullOrEmpty()) continue
                    val kind = classifyField(field) ?: continue
                    val widget = field.widgets.firstOrNull { it.rectangle != null } ?: continue
                    val widgetPage = widget.page ?: findWidgetPage(doc, widget)
                    val pageIdx = widgetPage?.let { pageMap[it] } ?: 0
                    val cropBox = widgetPage?.let { it.cropBox ?: it.mediaBox }
                    val rot = widgetPage?.rotation ?: 0

                    val normRect = if (cropBox != null && widget.rectangle != null) {
                        PdfBoxVectorEngine.pdfRectToNormalizedRect(widget.rectangle, cropBox, rot)
                    } else {
                        PdfBoxVectorEngine.NormalizedRect(0.1f, 0.1f, 0.4f, 0.16f)
                    }

                    val (curVal, defVal, opts, maxLen) = extractFieldMetadata(field, kind)
                    val qName = field.fullyQualifiedName ?: "field_${parsedFields.size + 1}"
                    val label = field.alternateFieldName?.takeIf { it.isNotBlank() }
                        ?: field.partialName?.takeIf { it.isNotBlank() }
                        ?: qName

                    parsedFields.add(
                        AcroFormFieldItem(
                            qualifiedName = qName,
                            displayLabel = label,
                            kind = kind,
                            pageIndex = pageIdx,
                            normLeft = normRect.left,
                            normTop = normRect.top,
                            normWidth = normRect.width.coerceAtLeast(0.04f),
                            normHeight = normRect.height.coerceAtLeast(0.025f),
                            currentValue = curVal,
                            defaultValue = defVal,
                            options = opts,
                            isReadOnly = field.isReadOnly || hasXfa,
                            isRequired = field.isRequired,
                            maxLength = maxLen
                        )
                    )
                }

                AcroFormDocumentState(
                    hasAcroForm = true,
                    hasXfaForm = hasXfa,
                    fields = parsedFields
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "AcroForm inspection failed", t)
            AcroFormDocumentState()
        }
    }

    suspend fun saveAcroFormValues(
        context: Context,
        sourceFile: File,
        outputFile: File,
        fieldValues: Map<String, String>,
        flatten: Boolean = false,
        password: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return@withContext false
        PdfBoxInitializer.ensureInitialized(context)

        val tempFile = File(outputFile.parentFile ?: context.cacheDir, ".form_save_${System.currentTimeMillis()}.pdf")
        try {
            PDDocument.load(sourceFile, password).use { doc ->
                if (doc.isEncrypted && doc.currentAccessPermission?.canFillInForm() == false) return@withContext false
                val acroForm = doc.documentCatalog?.acroForm ?: return@withContext false
                if (runCatching { acroForm.hasXFA() }.getOrDefault(false)) {
                    return@withContext false
                }

                for ((name, rawValue) in fieldValues) {
                    val field = acroForm.getField(name) ?: continue
                    if (field.isReadOnly) continue
                    applyFieldValue(field, rawValue)
                }

                acroForm.needAppearances = true
                runCatching { acroForm.refreshAppearances() }
                if (flatten) {
                    acroForm.flatten()
                }
                doc.save(tempFile)
            }
            PdfBoxVectorEngine.commitTempFileAtomically(tempFile, outputFile)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "AcroForm save failed", t)
            tempFile.delete()
            false
        }
    }

    suspend fun resetAcroFormValues(
        context: Context,
        sourceFile: File,
        outputFile: File,
        password: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return@withContext false
        PdfBoxInitializer.ensureInitialized(context)

        val tempFile = File(outputFile.parentFile ?: context.cacheDir, ".form_reset_${System.currentTimeMillis()}.pdf")
        try {
            PDDocument.load(sourceFile, password).use { doc ->
                if (doc.isEncrypted && doc.currentAccessPermission?.canFillInForm() == false) return@withContext false
                val acroForm = doc.documentCatalog?.acroForm ?: return@withContext false
                if (runCatching { acroForm.hasXFA() }.getOrDefault(false)) {
                    return@withContext false
                }

                for (field in acroForm.fieldTree) {
                    if (field.isReadOnly) continue
                    when (field) {
                        is PDTextField -> field.value = field.defaultValue ?: ""
                        is PDCheckBox -> {
                            val def = field.defaultValue
                            if (!def.isNullOrBlank() && !def.equals("Off", ignoreCase = true)) {
                                runCatching { field.check() }
                            } else {
                                runCatching { field.unCheck() }
                            }
                        }
                        is PDRadioButton -> {
                            val def = field.defaultValue
                            if (!def.isNullOrBlank()) {
                                runCatching { field.value = def }
                            } else {
                                runCatching { field.value = "Off" }
                            }
                        }
                        is PDChoice -> {
                            val def = field.defaultValue
                            if (def.isNotEmpty()) {
                                runCatching { field.setValue(def) }
                            } else {
                                runCatching { field.setValue(emptyList()) }
                            }
                        }
                    }
                }
                acroForm.needAppearances = true
                runCatching { acroForm.refreshAppearances() }
                doc.save(tempFile)
            }
            PdfBoxVectorEngine.commitTempFileAtomically(tempFile, outputFile)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "AcroForm reset failed", t)
            tempFile.delete()
            false
        }
    }

    private fun classifyField(field: PDField): FieldKind? = when (field) {
        is PDTextField -> if (field.isMultiline) FieldKind.MULTILINE_TEXT else FieldKind.TEXT
        is PDCheckBox -> FieldKind.CHECKBOX
        is PDRadioButton -> FieldKind.RADIO
        is PDChoice -> FieldKind.CHOICE
        else -> null
    }

    private data class FieldMetaTuple(
        val value: String,
        val defaultValue: String,
        val options: List<String>,
        val maxLen: Int
    )

    private fun extractFieldMetadata(field: PDField, kind: FieldKind): FieldMetaTuple {
        return when (field) {
            is PDTextField -> {
                val maxLen = runCatching { field.maxLen }.getOrDefault(0).coerceAtLeast(0)
                FieldMetaTuple(
                    value = field.value ?: "",
                    defaultValue = field.defaultValue ?: "",
                    options = emptyList(),
                    maxLen = maxLen
                )
            }
            is PDCheckBox -> {
                val checked = runCatching { field.isChecked }.getOrDefault(false)
                val defChecked = field.defaultValue?.let { it.isNotBlank() && !it.equals("Off", ignoreCase = true) } ?: false
                FieldMetaTuple(
                    value = if (checked) "true" else "false",
                    defaultValue = if (defChecked) "true" else "false",
                    options = listOf("true", "false"),
                    maxLen = 0
                )
            }
            is PDRadioButton -> {
                val opts = runCatching { field.onValues.toList() }.getOrDefault(emptyList())
                val cur = runCatching { field.value ?: "" }.getOrDefault("")
                val def = runCatching { field.defaultValue ?: "" }.getOrDefault("")
                FieldMetaTuple(
                    value = if (cur.equals("Off", ignoreCase = true)) "" else cur,
                    defaultValue = def,
                    options = opts,
                    maxLen = 0
                )
            }
            is PDChoice -> {
                val opts = runCatching {
                    val display = field.optionsDisplayValues
                    if (!display.isNullOrEmpty()) display else field.options ?: emptyList()
                }.getOrDefault(emptyList())
                val selected = runCatching { field.value?.firstOrNull() ?: "" }.getOrDefault("")
                val def = runCatching { field.defaultValue?.firstOrNull() ?: "" }.getOrDefault("")
                FieldMetaTuple(
                    value = selected,
                    defaultValue = def,
                    options = opts,
                    maxLen = 0
                )
            }
            else -> FieldMetaTuple("", "", emptyList(), 0)
        }
    }

    private fun applyFieldValue(field: PDField, rawValue: String) {
        when (field) {
            is PDTextField -> {
                val maxLen = runCatching { field.maxLen }.getOrDefault(0)
                val trimmed = if (maxLen > 0 && rawValue.length > maxLen) rawValue.take(maxLen) else rawValue
                runCatching { field.value = trimmed }
            }
            is PDCheckBox -> {
                val checked = rawValue.equals("true", ignoreCase = true) ||
                    rawValue == "✓" ||
                    rawValue.equals("Yes", ignoreCase = true) ||
                    rawValue.equals("On", ignoreCase = true)
                if (checked) {
                    runCatching { field.check() }
                } else {
                    runCatching { field.unCheck() }
                }
            }
            is PDRadioButton -> {
                val target = rawValue.trim()
                if (target.isBlank() || target.equals("Off", ignoreCase = true)) {
                    runCatching { field.value = "Off" }
                } else {
                    runCatching { field.value = target }
                }
            }
            is PDChoice -> {
                if (rawValue.isBlank()) {
                    runCatching { field.setValue(emptyList()) }
                } else {
                    runCatching { field.setValue(rawValue) }
                }
            }
        }
    }

    private fun findWidgetPage(doc: PDDocument, widget: com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget): PDPage? {
        for (i in 0 until doc.numberOfPages) {
            val page = doc.getPage(i)
            if (page.annotations.any { it.cosObject == widget.cosObject }) {
                return page
            }
        }
        return null
    }
}
