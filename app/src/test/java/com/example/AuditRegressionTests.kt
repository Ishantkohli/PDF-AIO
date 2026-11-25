package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DeviceDocumentScanner
import com.example.data.local.DocumentSignatureValidator
import com.example.data.local.PdfDatabase
import com.example.data.local.StorageRenameCoordinator
import com.example.data.pdf.DocumentConverterEngine
import com.example.data.pdf.MyersDiff
import com.example.data.pdf.PdfBoxInitializer
import com.example.data.pdf.PdfCompressorEngine
import com.example.data.pdf.PdfExportEngine
import com.example.data.pdf.TtsManager
import com.example.data.scan.DocumentScanProcessor
import com.example.data.scan.ScannedPage
import com.example.ui.AppScreen
import com.example.ui.PdfViewModel
import com.example.ui.screens.LegalPrivacyCenterScreen
import com.example.ui.theme.AcrobatTheme
import com.example.update.UpdateManager
import com.example.update.UpdateSettingsDialog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditRegressionTests {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PdfBoxInitializer.ensureInitialized(context)
        tempDir = File(context.cacheDir, "audit_reg_${System.nanoTime()}").apply { mkdirs() }
        context.getSharedPreferences("pdf_aio_updater_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        File(context.cacheDir, "compressed_pdfs").deleteRecursively()
        File(context.filesDir, "txt_converted_pdfs").deleteRecursively()
    }

    @Test
    fun updateManager_validatesGithubSlugsAndRejectsInjectionCharacters() {
        assertTrue(UpdateManager.isValidGithubSlug("ishantkohli"))
        assertTrue(UpdateManager.isValidGithubSlug("PDF-AIO_2.0"))

        assertFalse(UpdateManager.isValidGithubSlug(""))
        assertFalse(UpdateManager.isValidGithubSlug("   "))
        assertFalse(UpdateManager.isValidGithubSlug("owner/repo"))
        assertFalse(UpdateManager.isValidGithubSlug("../escape"))
        assertFalse(UpdateManager.isValidGithubSlug("owner with spaces"))
        assertFalse(UpdateManager.isValidGithubSlug("owner?query=1"))
        assertFalse(UpdateManager.isValidGithubSlug("a".repeat(101)))

        assertFalse(UpdateManager.setGithubRepo(context, "bad/owner", "PDF-AIO"))
        assertFalse(UpdateManager.setGithubRepo(context, "ishantkohli", "bad repo!"))
        assertTrue(UpdateManager.setGithubRepo(context, "  ValidOwner-1 ", " Valid.Repo_2 "))
        assertEquals("ValidOwner-1", UpdateManager.getGithubOwner(context))
        assertEquals("Valid.Repo_2", UpdateManager.getGithubRepo(context))
    }

    @Test
    fun updateSettingsDialog_showsValidationErrorAndDisablesSaveOnInvalidSlug() {
        composeRule.setContent {
            AcrobatTheme {
                UpdateSettingsDialog(
                    currentOwner = "ishantkohli",
                    currentRepo = "PDF-AIO",
                    onSave = { _, _ -> },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("save_and_check_update_button").assertIsEnabled()

        composeRule.onNodeWithTag("github_owner_input").performTextReplacement("bad/owner")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Use only letters, numbers, '.', '_' or '-'.").assertIsDisplayed()
        composeRule.onNodeWithTag("save_and_check_update_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("github_owner_input").performTextReplacement("valid-owner")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_and_check_update_button").assertIsEnabled()
    }

    @Test
    fun deviceDocumentScanner_dedupKeyNormalizesCanonicalPathsAndEmptyPathUris() {
        val sampleFile = File(tempDir, "nested/../Report.PDF")
        val canonical = sampleFile.canonicalPath.lowercase()
        assertEquals(
            "path:$canonical",
            DeviceDocumentScanner.dedupKey(sampleFile.absolutePath, Uri.parse("content://docs/1"))
        )

        val uri = Uri.parse("content://com.example.provider/doc/99")
        assertEquals(
            "uri:$uri",
            DeviceDocumentScanner.dedupKey("   ", uri)
        )
    }

    @Test
    fun documentSignatureValidator_handlesOffsetPdfHeadersAndRejectsNonPdfBinaries() {
        // Offset %PDF- after UTF-8 BOM / junk bytes within first 1024 bytes must be accepted
        val offsetPdf = ByteArray(128) { 0x20.toByte() }
        "%PDF-1.7\n".toByteArray(Charsets.US_ASCII).copyInto(offsetPdf, destinationOffset = 64)
        assertTrue(DocumentSignatureValidator.hasPdfSignatureInHeader(offsetPdf))

        // Signatures past the 1024-byte scan window or ZIP/APK/ELF magics must be rejected
        val latePdf = ByteArray(1200) { 0x20.toByte() }
        "%PDF-1.7".toByteArray(Charsets.US_ASCII).copyInto(latePdf, destinationOffset = 1024)
        assertFalse(DocumentSignatureValidator.hasPdfSignatureInHeader(latePdf))

        val zipMagic = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        assertTrue(DocumentSignatureValidator.hasDisallowedBinaryMagic(zipMagic))
        assertFalse(DocumentSignatureValidator.isLikelyPlainText(zipMagic))
    }

    @Test
    fun pdfCompressorEngine_rejectsMissingAndEmptyFilesWithoutOrphanOutput() = runBlocking {
        val compressedDir = File(context.cacheDir, "compressed_pdfs")
        compressedDir.deleteRecursively()

        val missing = File(tempDir, "does_not_exist.pdf")
        val missingRes = PdfCompressorEngine.compressPdf(context, missing)
        assertFalse(missingRes.isSuccess)
        assertNull(missingRes.outputFile)

        val empty = File(tempDir, "empty.pdf").apply { createNewFile() }
        val emptyRes = PdfCompressorEngine.compressPdf(context, empty)
        assertFalse(emptyRes.isSuccess)
        assertNull(emptyRes.outputFile)

        val corrupt = File(tempDir, "corrupt_src.pdf").apply { writeText("NOT A REAL PDF") }
        val corruptRes = PdfCompressorEngine.compressPdf(context, corrupt)
        assertFalse(corruptRes.isSuccess)
        assertNull(corruptRes.outputFile)

        val leftovers = compressedDir.listFiles()?.toList().orEmpty()
        assertTrue("Expected no orphaned files in compressed_pdfs: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun documentConverterEngine_cleansOrphansAndTempFilesOnMissingOrInvalidUris(): Unit = runBlocking {
        val badTxtOut = File(tempDir, "bad_txt.pdf")
        val missingUri = Uri.fromFile(File(tempDir, "missing_input.txt"))
        assertFalse(DocumentConverterEngine.convertTxtToPdf(context, missingUri, badTxtOut, "Missing"))
        assertFalse(badTxtOut.exists())

        val badWordOut = File(tempDir, "bad_word.pdf")
        val missingWordUri = Uri.fromFile(File(tempDir, "missing.docx"))
        assertFalse(DocumentConverterEngine.convertWordToPdf(context, missingWordUri, badWordOut, "MissingDoc"))
        assertFalse(badWordOut.exists())
        val leftoverTemps = context.cacheDir.listFiles { _, name -> name.startsWith("temp_word_") }.orEmpty()
        assertTrue("Expected no temp_word_* leftovers", leftoverTemps.isEmpty())

        val badRawOut = File(tempDir, "unwritable_dir").apply { mkdirs() }
        // Attempting to write over a directory fails cleanly without throwing unhandled exception
        assertFalse(DocumentConverterEngine.convertTextToPdf("Line 1\nLine 2", badRawOut, "DirCollision"))
        Unit
    }

    @Test
    fun documentScanProcessor_rejectsEmptyOrUndecodablePagesWithoutOrphanPdf() = runBlocking {
        val scansDir = File(context.filesDir, "scans").apply { deleteRecursively() }

        var emptyThrew = false
        try {
            DocumentScanProcessor.generatePdf(context, emptyList(), "EmptyScan")
        } catch (_: IllegalArgumentException) {
            emptyThrew = true
        }
        assertTrue(emptyThrew)

        val badPage = ScannedPage(sourceUri = Uri.fromFile(File(tempDir, "non_existent_scan.jpg")))
        var decodeThrew = false
        try {
            DocumentScanProcessor.generatePdf(context, listOf(badPage), "BrokenScan")
        } catch (_: IllegalStateException) {
            decodeThrew = true
        }
        assertTrue(decodeThrew)
        assertTrue(scansDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun myersDiff_downsamplesOversizedBitmapsSafelyWithoutOom() {
        val bigA = Bitmap.createBitmap(1500, 1200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val bigB = Bitmap.createBitmap(1500, 1200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            // Paint a distinct black block in top-left quadrant
            for (y in 0 until 600) {
                for (x in 0 until 750) {
                    setPixel(x, y, Color.BLACK)
                }
            }
        }

        try {
            val (diffBmp, pct) = MyersDiff.computePixelDiffBitmap(bigA, bigB)
            try {
                assertTrue("Expected downsampled width <= 1024, got ${diffBmp.width}", diffBmp.width <= 1024)
                assertTrue("Expected downsampled height <= 1024, got ${diffBmp.height}", diffBmp.height <= 1024)
                assertEquals(25.0, pct, 1.0)
            } finally {
                diffBmp.recycle()
            }
        } finally {
            bigA.recycle()
            bigB.recycle()
        }
    }

    @Test
    fun ttsManager_queuesPreInitUtteranceAndResetsOnStopAndShutdown() {
        val tts = TtsManager(context)
        tts.speak("Hello pre-init TTS queue")
        assertEquals("Hello pre-init TTS queue", tts.currentSentence.value)

        tts.stop()
        assertFalse(tts.isPlaying.value)
        assertEquals("", tts.currentSentence.value)

        tts.speak("Second sentence")
        assertEquals("Second sentence", tts.currentSentence.value)

        tts.shutdown()
        assertFalse(tts.isPlaying.value)
        assertEquals("", tts.currentSentence.value)
    }

    @Test
    fun storageRenameCoordinator_sanitizesPathTraversalAndIllegalFilenameCharacters() {
        assertEquals(
            "Quarterly_Report_2026",
            StorageRenameCoordinator.sanitizeForStorageFileName("  Quarterly/Report:2026*.pdf ")
        )
        assertEquals(
            "FallbackDoc",
            StorageRenameCoordinator.sanitizeForStorageFileName("///...  ", fallback = "FallbackDoc")
        )
    }

    @Test
    fun pdfViewModel_handlesSharedTextStateInvalidImportSignatureStampAndDelete(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val vm = PdfViewModel(app)
        var scanWait = 0
        while (vm.isScanningDeviceFiles.value && scanWait < 30) {
            Thread.sleep(30)
            shadowOf(app.mainLooper).idle()
            scanWait++
        }
        vm.clearStatusMessage()

        val docsDir = File(context.filesDir, "imported_pdfs").apply { mkdirs() }
        val beforeCount = docsDir.listFiles()?.size ?: 0

        // 1. Non-PDF binary import is rejected cleanly and leaves no orphan files
        val fakeApk = File(tempDir, "payload.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00, 0x00))
        }
        vm.importPdfFromUri(Uri.fromFile(fakeApk), explicitMimeType = "application/vnd.android.package-archive")
        var waitAttempts = 0
        while (vm.statusMessage.value == null && waitAttempts < 40) {
            Thread.sleep(30)
            shadowOf(app.mainLooper).idle()
            waitAttempts++
        }
        val afterInvalidCount = docsDir.listFiles()?.size ?: 0
        assertEquals(beforeCount, afterInvalidCount)
        assertTrue(
            "Unexpected status: ${vm.statusMessage.value}",
            vm.statusMessage.value?.contains("PDF and TXT", ignoreCase = true) == true ||
                vm.statusMessage.value?.contains("Unsupported", ignoreCase = true) == true
        )

        // 2. Shared plain text populates TXT viewer with Uri.EMPTY and normalized line breaks
        vm.openSharedPlainText("First line of shared text\r\nSecond line", "My/Shared:Note")
        val txtState = vm.currentTxtDocument.value
        assertNotNull(txtState)
        assertEquals(Uri.EMPTY, txtState!!.uri)
        assertEquals(listOf("First line of shared text", "Second line"), txtState.lines)
        assertEquals(AppScreen.TXT_VIEWER, vm.currentScreen.value)

        // 3. stampSignature onto explicit targetDoc works even when _currentDocument is null
        val dao = PdfDatabase.getInstance(app).pdfDao()
        val targetFile = File(tempDir, "sig_target.pdf").apply { writeText("%PDF-1.4\n") }
        val targetId = dao.insertDocument(
            com.example.data.local.DocumentEntity(
                uriString = Uri.fromFile(targetFile).toString(),
                title = "SigTarget",
                filePath = targetFile.absolutePath,
                pageCount = 1,
                fileSizeBytes = targetFile.length()
            )
        )
        val targetEntity = dao.getDocumentByIdSync(targetId)!!

        vm.stampSignature(
            pageIndex = 0,
            isTyped = true,
            typedText = "Approved By QA",
            targetDoc = targetEntity
        )
        var sigAttempts = 0
        while (dao.getAllAnnotationsForDoc(targetId).isEmpty() && sigAttempts < 25) {
            Thread.sleep(40)
            shadowOf(app.mainLooper).idle()
            sigAttempts++
        }
        val stamped = dao.getAllAnnotationsForDoc(targetId)
        assertTrue("Expected stamped signature on targetDoc", stamped.any { it.textContent == "Approved By QA" })

        // 4. deleteDocument removes file & database entry cleanly
        vm.deleteDocument(targetEntity)
        var delAttempts = 0
        while (dao.getDocumentByIdSync(targetId) != null && delAttempts < 25) {
            Thread.sleep(40)
            shadowOf(app.mainLooper).idle()
            delAttempts++
        }
        assertNull(dao.getDocumentByIdSync(targetId))
        assertFalse(targetFile.exists())
        Unit
    }

    @Test
    fun legalPrivacyCenterScreen_displaysDynamicBuildConfigVersionName() {
        composeRule.setContent {
            AcrobatTheme {
                LegalPrivacyCenterScreen(onBack = {})
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(
            "10 Official Policies • PDF (AIO) v${BuildConfig.VERSION_NAME}",
            substring = false
        ).assertIsDisplayed()
    }
}
