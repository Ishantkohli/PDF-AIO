package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AnnotationEntity
import com.example.data.pdf.DocumentConverterEngine
import com.example.data.pdf.PdfAcroFormEngine
import com.example.data.pdf.PdfBoxInitializer
import com.example.data.pdf.PdfBoxVectorEngine
import com.example.data.pdf.PdfExportEngine
import com.example.data.pdf.PdfPageNumberingEngine
import com.example.data.pdf.PdfPageRangeParser
import com.example.ui.components.FormFillOverlay
import com.example.ui.components.PageNumberingDialog
import com.example.ui.theme.AcrobatTheme
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1FeaturesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PdfBoxInitializer.ensureInitialized(context)
        tempDir = File(context.cacheDir, "phase1_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun createTextPdf(file: File, pageTexts: List<String>, pageRotation: Int = 0): File {
        PDDocument().use { doc ->
            pageTexts.forEach { line ->
                val page = PDPage(PDRectangle.A4).apply {
                    rotation = pageRotation
                }
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText(line)
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun extractPageText(file: File, pageOneBased: Int): String {
        PDDocument.load(file).use { doc ->
            val stripper = PDFTextStripper().apply {
                startPage = pageOneBased
                endPage = pageOneBased
            }
            return stripper.getText(doc)
        }
    }

    private fun createAcroFormPdf(file: File): File {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)

            val acroForm = PDAcroForm(doc)
            val resources = PDResources()
            resources.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
            acroForm.defaultResources = resources
            doc.documentCatalog.acroForm = acroForm

            val textField = PDTextField(acroForm).apply {
                partialName = "applicant_name"
                alternateFieldName = "Applicant Name"
                defaultAppearance = "/Helv 12 Tf 0 g"
                maxLen = 20
                isRequired = true
                defaultValue = "Jane"
                value = "Jane"
            }
            textField.widgets.first().apply {
                rectangle = PDRectangle(72f, 720f, 220f, 24f)
                setPage(page)
            }
            page.annotations.add(textField.widgets.first())
            acroForm.fields.add(textField)

            val checkField = PDCheckBox(acroForm).apply {
                partialName = "agree_terms"
                alternateFieldName = "Agree Terms"
                defaultValue = "Off"
            }
            checkField.widgets.first().apply {
                rectangle = PDRectangle(72f, 670f, 20f, 20f)
                setPage(page)
            }
            page.annotations.add(checkField.widgets.first())
            acroForm.fields.add(checkField)
            checkField.unCheck()

            val choiceField = PDComboBox(acroForm).apply {
                partialName = "department"
                alternateFieldName = "Department"
                defaultAppearance = "/Helv 11 Tf 0 g"
                options = listOf("Engineering", "Design", "Legal")
            }
            choiceField.widgets.first().apply {
                rectangle = PDRectangle(72f, 620f, 180f, 24f)
                setPage(page)
            }
            page.annotations.add(choiceField.widgets.first())
            acroForm.fields.add(choiceField)
            choiceField.setValue("Engineering")

            val readOnlyField = PDTextField(acroForm).apply {
                partialName = "locked_id"
                alternateFieldName = "Locked ID"
                defaultAppearance = "/Helv 11 Tf 0 g"
                isReadOnly = true
                value = "READONLY-001"
            }
            readOnlyField.widgets.first().apply {
                rectangle = PDRectangle(72f, 570f, 160f, 22f)
                setPage(page)
            }
            page.annotations.add(readOnlyField.widgets.first())
            acroForm.fields.add(readOnlyField)

            doc.save(file)
        }
        return file
    }

    @Test
    fun pageRangeParser_parsesRangesReverseEndAndGroupsCorrectly() {
        val parsed = PdfPageRangeParser.parseIndices("1-3, 5, 7-end", totalPages = 8)
        assertEquals(setOf(0, 1, 2, 4, 6, 7), parsed)

        val ordered = PdfPageRangeParser.parseOrderedIndices("5-3, 1, 1", totalPages = 6)
        assertEquals(listOf(4, 3, 2, 0, 0), ordered)

        val groups = PdfPageRangeParser.parseGroups("1-2, 4-end", totalPages = 5)
        assertEquals(listOf(listOf(0, 1), listOf(3, 4)), groups)

        assertTrue(PdfPageRangeParser.isValidSpec("1-3, 4", totalPages = 4))
        assertFalse(PdfPageRangeParser.isValidSpec("abc", totalPages = 4))
        assertFalse(PdfPageRangeParser.isValidSpec("1-10", totalPages = 4))
    }

    @Test
    fun vectorEngine_coordinateTransformsRespectRotationAndCropBox() {
        val cropBox = PDRectangle(20f, 40f, 400f, 800f)
        for (rot in listOf(0, 90, 180, 270)) {
            val (px, py) = PdfBoxVectorEngine.normalizedToPdfPoint(0.25f, 0.75f, cropBox, rot)
            val (nx, ny) = PdfBoxVectorEngine.pdfPointToNormalized(px, py, cropBox, rot)
            assertEquals(0.25f, nx, 0.01f)
            assertEquals(0.75f, ny, 0.01f)

            val pdfRect = PdfBoxVectorEngine.normalizedRectToPdfRect(0.2f, 0.3f, 0.6f, 0.7f, cropBox, rot)
            val normRect = PdfBoxVectorEngine.pdfRectToNormalizedRect(pdfRect, cropBox, rot)
            assertEquals(0.2f, normRect.left, 0.01f)
            assertEquals(0.3f, normRect.top, 0.01f)
            assertEquals(0.6f, normRect.right, 0.01f)
            assertEquals(0.7f, normRect.bottom, 0.01f)
        }
    }

    @Test
    fun vectorOrganize_preservesTextLayerRotatesAndImportsExternalPdfPageIndex() = runBlocking {
        val mainPdf = createTextPdf(File(tempDir, "main.pdf"), listOf("Main One", "Main Two", "Main Three"))
        val extPdf = createTextPdf(File(tempDir, "ext.pdf"), listOf("External Alpha", "External Beta Special"))
        val outPdf = File(tempDir, "organized.pdf")

        val slots = listOf(
            PdfExportEngine.PageSlotSpec(originalIndex = 2, rotationDegrees = 270), // Main Three rotated CCW (-90)
            PdfExportEngine.PageSlotSpec(originalIndex = -1),                      // Blank page
            PdfExportEngine.PageSlotSpec(originalIndex = -2),                      // Notes page
            PdfExportEngine.PageSlotSpec(                                          // External page #2 (index 1)
                originalIndex = -3,
                replacementPdfUri = Uri.fromFile(extPdf).toString(),
                replacementPdfPageIndex = 1
            )
        )

        val ok = PdfBoxVectorEngine.organizeSlotsVector(context, mainPdf, slots, outPdf)
        assertTrue(ok)
        assertEquals(4, PdfBoxVectorEngine.getPageCount(context, outPdf))

        PDDocument.load(outPdf).use { doc ->
            assertEquals(270, doc.getPage(0).rotation)
        }
        val p1Text = extractPageText(outPdf, 1)
        assertTrue("Expected 'Main Three' on page 1, got: '$p1Text'", p1Text.replace(Regex("\\s+"), "").contains("MainThree"))
        val p3Text = extractPageText(outPdf, 3)
        assertTrue("Expected 'NOTES / MEMORANDUM' on page 3, got: '$p3Text'", p3Text.contains("NOTES / MEMORANDUM"))
        val extPageText = extractPageText(outPdf, 4)
        assertTrue("Expected 'External Beta Special' on page 4, got: '$extPageText'", extPageText.contains("External Beta Special"))
        assertFalse(extPageText.contains("External Alpha"))
    }

    @Test
    fun vectorExportAnnotations_writesEditableAnnotationsShapesAndSignatureMetadata() = runBlocking {
        val src = createTextPdf(File(tempDir, "ann_src.pdf"), listOf("Contract Clause A"))
        val outEditable = File(tempDir, "ann_editable.pdf")
        val outFlattened = File(tempDir, "ann_flat.pdf")

        val sigMeta = PdfBoxVectorEngine.encodeSignatureMetadata(
            PdfBoxVectorEngine.SignatureMetadata(
                rotationDegrees = 15f,
                printedName = "Alex Mercer",
                dateStamp = "2026-11-19"
            )
        )

        val anns = listOf(
            AnnotationEntity(
                documentId = 1L,
                pageIndex = 0,
                type = "RECTANGLE",
                posX = 0.1f,
                posY = 0.2f,
                width = 0.4f,
                height = 0.15f,
                colorHex = 0xFFDC2626L,
                strokeWidth = 4f
            ),
            AnnotationEntity(
                documentId = 1L,
                pageIndex = 0,
                type = "CIRCLE",
                posX = 0.55f,
                posY = 0.2f,
                width = 0.2f,
                height = 0.2f,
                colorHex = 0xFF2563EBL,
                strokeWidth = 3f
            ),
            AnnotationEntity(
                documentId = 1L,
                pageIndex = 0,
                type = "ARROW",
                posX = 0.15f,
                posY = 0.5f,
                width = 0.35f,
                height = -0.1f,
                colorHex = 0xFF059669L,
                strokeWidth = 4f
            ),
            AnnotationEntity(
                documentId = 1L,
                pageIndex = 0,
                type = "TYPED_SIGNATURE",
                textContent = "Alex Mercer",
                posX = 0.2f,
                posY = 0.78f,
                colorHex = 0xFF1E3A8AL,
                strokeWidth = 24f,
                extraData = sigMeta
            )
        )

        val editableOk = PdfBoxVectorEngine.exportAnnotatedPdfVector(
            context = context,
            sourceFile = src,
            annotations = anns,
            outputFile = outEditable,
            bakeAsVisualContentOnly = false
        )
        assertTrue(editableOk)
        PDDocument.load(outEditable).use { doc ->
            // Rectangle, Circle, and Arrow saved as real PDF annotations
            assertEquals(3, doc.getPage(0).annotations.size)
        }
        val editableText = extractPageText(outEditable, 1)
        assertTrue(editableText.contains("Contract Clause A"))
        assertTrue(editableText.contains("Alex Mercer"))

        val flatOk = PdfBoxVectorEngine.exportAnnotatedPdfVector(
            context = context,
            sourceFile = src,
            annotations = anns,
            outputFile = outFlattened,
            bakeAsVisualContentOnly = true
        )
        assertTrue(flatOk)
        PDDocument.load(outFlattened).use { doc ->
            // Baked into content stream; 0 interactive annotation objects left
            assertEquals(0, doc.getPage(0).annotations.size)
        }
    }

    @Test
    fun acroFormEngine_inspectSaveResetFlattenAndDetectXfa() = runBlocking {
        val formPdf = createAcroFormPdf(File(tempDir, "form.pdf"))
        val savedEditable = File(tempDir, "form_saved.pdf")
        val resetPdf = File(tempDir, "form_reset.pdf")
        val flattenedPdf = File(tempDir, "form_flat.pdf")

        val inspected = PdfAcroFormEngine.inspectAcroForm(context, formPdf)
        assertTrue(inspected.hasAcroForm)
        assertFalse(inspected.hasXfaForm)
        assertEquals(4, inspected.fields.size)

        val textMeta = inspected.fields.first { it.qualifiedName == "applicant_name" }
        assertEquals(20, textMeta.maxLength)
        assertTrue(textMeta.isRequired)

        val okSave = PdfAcroFormEngine.saveAcroFormValues(
            context = context,
            sourceFile = formPdf,
            outputFile = savedEditable,
            fieldValues = mapOf(
                "applicant_name" to "Rohan Verma",
                "agree_terms" to "true",
                "department" to "Legal",
                "locked_id" to "TAMPERED"
            ),
            flatten = false
        )
        assertTrue(okSave)

        val afterSave = PdfAcroFormEngine.inspectAcroForm(context, savedEditable)
        assertTrue(afterSave.hasAcroForm)
        assertEquals("Rohan Verma", afterSave.fields.first { it.qualifiedName == "applicant_name" }.currentValue)
        assertEquals("true", afterSave.fields.first { it.qualifiedName == "agree_terms" }.currentValue)
        assertEquals("Legal", afterSave.fields.first { it.qualifiedName == "department" }.currentValue)
        assertEquals("READONLY-001", afterSave.fields.first { it.qualifiedName == "locked_id" }.currentValue)

        // Reset restores defaults cleanly
        assertTrue(PdfAcroFormEngine.resetAcroFormValues(context, savedEditable, resetPdf))
        val afterReset = PdfAcroFormEngine.inspectAcroForm(context, resetPdf)
        assertEquals("Jane", afterReset.fields.first { it.qualifiedName == "applicant_name" }.currentValue)
        assertEquals("false", afterReset.fields.first { it.qualifiedName == "agree_terms" }.currentValue)

        // Flatten removes interactive AcroForm fields while baking values into PDF
        assertTrue(
            PdfAcroFormEngine.saveAcroFormValues(
                context = context,
                sourceFile = formPdf,
                outputFile = flattenedPdf,
                fieldValues = mapOf("applicant_name" to "Flattened User"),
                flatten = true
            )
        )
        val afterFlatten = PdfAcroFormEngine.inspectAcroForm(context, flattenedPdf)
        assertTrue(afterFlatten.fields.isEmpty())

        // XFA detection makes fields read-only and exposes banner message
        val xfaPdf = File(tempDir, "xfa.pdf")
        PDDocument.load(formPdf).use { doc ->
            doc.documentCatalog.acroForm.cosObject.setItem(COSName.XFA, COSArray().apply { add(COSString("template")) })
            doc.save(xfaPdf)
        }
        val xfaState = PdfAcroFormEngine.inspectAcroForm(context, xfaPdf)
        assertTrue(xfaState.hasXfaForm)
        assertNotNull(xfaState.xfaBannerMessage)
        assertTrue(xfaState.fields.all { it.isReadOnly })
    }

    @Test
    fun watermarkAndPageNumberingEngines_stampTargetedPagesVectorially() = runBlocking {
        val src = createTextPdf(File(tempDir, "pages.pdf"), listOf("Body Page One", "Body Page Two", "Body Page Three"))
        val watermarked = File(tempDir, "watermarked.pdf")
        val numbered = File(tempDir, "numbered.pdf")

        val wmOk = PdfBoxVectorEngine.stampWatermarkVector(
            context = context,
            sourcePdf = src,
            outputPdf = watermarked,
            options = DocumentConverterEngine.WatermarkOptions(
                text = "CONFIDENTIAL",
                fontSizeSp = 24f,
                pageRangeSpec = "1, 3",
                positionPreset = "BOTTOM_RIGHT"
            )
        )
        assertTrue(wmOk)
        val wmPage1 = extractPageText(watermarked, 1)
        val wmPage2 = extractPageText(watermarked, 2)
        val wmPage3 = extractPageText(watermarked, 3)
        assertTrue("Expected 'CONFIDENTIAL' on page 1, got: '$wmPage1'", wmPage1.replace(Regex("\\s+"), "").contains("CONFIDENTIAL"))
        assertFalse("Did not expect 'CONFIDENTIAL' on page 2, got: '$wmPage2'", wmPage2.replace(Regex("\\s+"), "").contains("CONFIDENTIAL"))
        assertTrue("Expected 'CONFIDENTIAL' on page 3, got: '$wmPage3'", wmPage3.replace(Regex("\\s+"), "").contains("CONFIDENTIAL"))
        assertTrue(wmPage2.contains("Body Page Two"))

        assertEquals("IV", PdfPageNumberingEngine.formatPageNumber(4, PdfPageNumberingEngine.NumberFormat.ROMAN_UPPER, "", ""))
        assertEquals("Page b.", PdfPageNumberingEngine.formatPageNumber(2, PdfPageNumberingEngine.NumberFormat.ALPHA_LOWER, "Page ", "."))

        val numOk = PdfPageNumberingEngine.stampPageNumbers(
            context = context,
            sourceFile = src,
            outputFile = numbered,
            options = PdfPageNumberingEngine.PageNumberingOptions(
                zone = PdfPageNumberingEngine.Zone.HEADER,
                alignment = PdfPageNumberingEngine.HorizontalAlign.RIGHT,
                format = PdfPageNumberingEngine.NumberFormat.ROMAN_UPPER,
                startNumber = 2,
                prefix = "Sec-",
                skipFirstPage = true
            )
        )
        assertTrue(numOk)
        assertFalse(extractPageText(numbered, 1).contains("Sec-"))
        assertTrue(extractPageText(numbered, 2).contains("Sec-II"))
        assertTrue(extractPageText(numbered, 3).contains("Sec-III"))
    }

    @Test
    fun phase1UiComponents_pageNumberingAndAcroFormOverlayBehaveCorrectly() {
        var appliedOptions: PdfPageNumberingEngine.PageNumberingOptions? = null
        composeRule.setContent {
            AcrobatTheme {
                PageNumberingDialog(
                    totalPages = 5,
                    onDismiss = {},
                    onApply = { opts, _ -> appliedOptions = opts }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("page_number_preview_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("page_number_range_input").performTextReplacement("99-105")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("apply_page_numbering_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("page_number_range_input").performScrollTo().performTextReplacement("2-5")
        composeRule.onNodeWithTag("page_number_format_roman_upper").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("page_number_preview_badge").performScrollTo().assertIsDisplayed().assertTextEquals("I")
        composeRule.onNodeWithTag("apply_page_numbering_button").performScrollTo().performClick()
        assertEquals(PdfPageNumberingEngine.NumberFormat.ROMAN_UPPER, appliedOptions?.format)
    }

    @Test
    fun formFillOverlay_rendersAcroFormControlsAndXfaWarning() {
        var savedFlattened: Boolean? = null
        val xfaAcroState = PdfAcroFormEngine.AcroFormDocumentState(
            hasAcroForm = true,
            hasXfaForm = true,
            fields = listOf(
                PdfAcroFormEngine.AcroFormFieldItem(
                    qualifiedName = "sample_text",
                    displayLabel = "Sample",
                    kind = PdfAcroFormEngine.FieldKind.TEXT,
                    pageIndex = 0,
                    normLeft = 0.1f,
                    normTop = 0.1f,
                    normWidth = 0.3f,
                    normHeight = 0.08f,
                    currentValue = "Initial",
                    defaultValue = "Initial",
                    isReadOnly = true
                )
            )
        )
        composeRule.setContent {
            AcrobatTheme {
                FormFillOverlay(
                    isEditing = true,
                    onClose = {},
                    acroFormState = xfaAcroState,
                    acroFormDraftValues = mapOf("sample_text" to "Initial"),
                    onSaveAcroForm = { savedFlattened = it }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("xfa_warning_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("acro_save_editable_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("acro_flatten_export_button").assertIsNotEnabled()
    }

    @Test
    fun formFillOverlay_saveEditableAndFlattenCallbacksFireForStandardAcroForm() {
        var savedFlattened: Boolean? = null
        val standardAcroState = PdfAcroFormEngine.AcroFormDocumentState(
            hasAcroForm = true,
            hasXfaForm = false,
            fields = listOf(
                PdfAcroFormEngine.AcroFormFieldItem(
                    qualifiedName = "sample_text",
                    displayLabel = "Sample",
                    kind = PdfAcroFormEngine.FieldKind.TEXT,
                    pageIndex = 0,
                    normLeft = 0.1f,
                    normTop = 0.1f,
                    normWidth = 0.3f,
                    normHeight = 0.08f,
                    currentValue = "Initial",
                    defaultValue = "Initial",
                    isReadOnly = false
                )
            )
        )
        composeRule.setContent {
            AcrobatTheme {
                FormFillOverlay(
                    isEditing = true,
                    onClose = {},
                    acroFormState = standardAcroState,
                    acroFormDraftValues = mapOf("sample_text" to "Updated"),
                    onSaveAcroForm = { savedFlattened = it }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("acro_save_editable_button").performClick()
        assertEquals(false, savedFlattened)
        composeRule.onNodeWithTag("acro_flatten_export_button").performClick()
        assertEquals(true, savedFlattened)
    }
}
