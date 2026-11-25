package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.fps.FpsMonitor
import com.example.data.fps.JankMetricsTracker
import com.example.data.local.DocumentSignatureValidator
import com.example.data.pdf.DocumentConverterEngine
import com.example.data.pdf.PdfBoxInitializer
import com.example.data.pdf.PdfLayoutDocxExtractor
import com.example.data.scan.DocumentEdgeDetector
import com.example.data.scan.ScanFilter
import com.example.data.scan.ScannedPage
import com.example.ui.screens.scanner.computeFittedImageRect
import com.example.update.UpdatePushCoordinator
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OverhaulVerificationTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PdfBoxInitializer.ensureInitialized(context)
        tempDir = File(context.cacheDir, "overhaul_${System.nanoTime()}").apply { mkdirs() }
        context.getSharedPreferences("pdf_aio_updater_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // Phase 2: Automatic Update Push Notification Coordinator & Deduplication
    // -------------------------------------------------------------------------

    @Test
    fun updatePushCoordinator_handlesExistingUpgradeSyncDeduplicationAndPayloads() {
        assertTrue(UpdatePushCoordinator.needsSubscriptionSync(context, currentVersionCode = 530))
        UpdatePushCoordinator.markTopicSubscribed(context, versionCode = 530)
        assertFalse(UpdatePushCoordinator.needsSubscriptionSync(context, currentVersionCode = 530))

        // Existing user upgrading to 531 must trigger re-sync
        assertTrue(UpdatePushCoordinator.needsSubscriptionSync(context, currentVersionCode = 531))

        // Valid HTTPS payload parsing
        val parsed = UpdatePushCoordinator.parseReleaseFromPayload(
            mapOf(
                "version_name" to "v5.4.0",
                "version_code" to "540",
                "download_url" to "https://github.com/ishantkohli/PDF-AIO/releases/download/v5.4.0/app.apk",
                "release_title" to "Major Update",
                "apk_size" to "12345678"
            )
        )
        assertNotNull(parsed)
        assertEquals("5.4.0", parsed?.versionName)
        assertEquals(540, parsed?.versionCode)

        // Reject insecure HTTP download URL in payload
        assertNull(
            UpdatePushCoordinator.parseReleaseFromPayload(
                mapOf("version_name" to "5.4.0", "download_url" to "http://insecure.example/app.apk")
            )
        )

        // Deduplication prevents repeat notifications for same release tag
        assertTrue(UpdatePushCoordinator.shouldNotifyRelease(context, remoteVersion = "5.4.0", currentVersion = "5.3.0", remoteCode = 540, currentCode = 530))
        UpdatePushCoordinator.recordReleaseNotified(context, "v5.4.0")
        assertFalse(UpdatePushCoordinator.shouldNotifyRelease(context, remoteVersion = "5.4.0", currentVersion = "5.3.0", remoteCode = 540, currentCode = 530))
        assertTrue(UpdatePushCoordinator.shouldNotifyRelease(context, remoteVersion = "5.5.0", currentVersion = "5.3.0", remoteCode = 550, currentCode = 530))

        // Foreground fallback interval throttling
        assertTrue(UpdatePushCoordinator.shouldRunForegroundFallback(context, nowMs = 1_000_000L, minIntervalMs = 10_000L))
        assertFalse(UpdatePushCoordinator.shouldRunForegroundFallback(context, nowMs = 1_005_000L, minIntervalMs = 10_000L))
        assertTrue(UpdatePushCoordinator.shouldRunForegroundFallback(context, nowMs = 1_015_000L, minIntervalMs = 10_000L))
    }

    // -------------------------------------------------------------------------
    // Phase 3: Strict File Associations (PDF + TXT only) & Signature Validation
    // -------------------------------------------------------------------------

    @Test
    fun documentSignatureValidator_acceptsOffsetPdfAndTxt_rejectsSpoofedApkZipAndMedia() {
        // 1. Standard PDF at byte 0
        val pdfFile = File(tempDir, "valid.pdf").apply { writeBytes("%PDF-1.7\n1 0 obj".toByteArray()) }
        val resPdf = DocumentSignatureValidator.inspectUri(context, Uri.fromFile(pdfFile), "application/pdf")
        assertTrue(resPdf is DocumentSignatureValidator.ValidationResult.ValidPdf)

        // 2. Real-world PDF with UTF-8 BOM / offset junk before %PDF- inside 1024-byte header
        val offsetPdfFile = File(tempDir, "bom_offset.pdf").apply {
            writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0x0A, 0x20) + "%PDF-1.4\n".toByteArray())
        }
        val resOffsetPdf = DocumentSignatureValidator.inspectUri(context, Uri.fromFile(offsetPdfFile), "application/pdf")
        assertTrue(resOffsetPdf is DocumentSignatureValidator.ValidationResult.ValidPdf)

        // 3. Valid UTF-8 TXT file
        val txtFile = File(tempDir, "notes.txt").apply { writeText("Hello ADF AIO\nNamaste दुनिया") }
        val resTxt = DocumentSignatureValidator.inspectUri(context, Uri.fromFile(txtFile), "text/plain")
        assertTrue(resTxt is DocumentSignatureValidator.ValidationResult.ValidTxt)

        // 4. Reject spoofed APK/ZIP renamed to .pdf or MIME application/pdf
        val spoofedApk = File(tempDir, "spoof.pdf").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00))
        }
        val resSpoofApk = DocumentSignatureValidator.inspectUri(context, Uri.fromFile(spoofedApk), "application/pdf")
        assertTrue(resSpoofApk is DocumentSignatureValidator.ValidationResult.Rejected)

        // 5. Reject PNG renamed to .txt
        val spoofedPng = File(tempDir, "photo.txt").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        val resSpoofPng = DocumentSignatureValidator.inspectUri(context, Uri.fromFile(spoofedPng), "text/plain")
        assertTrue(resSpoofPng is DocumentSignatureValidator.ValidationResult.Rejected)
    }

    @Test
    fun manifestChooserFilters_strictlyAdvertisePdfAndTxtForViewAndSendOnly() {
        val pm = context.packageManager

        fun resolvesActivity(intent: Intent): Boolean {
            return pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .any { it.activityInfo.packageName == context.packageName }
        }

        // Strict VIEW PDF & TXT supported
        assertTrue(resolvesActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://authority/doc.pdf"), "application/pdf")))
        assertTrue(resolvesActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://authority/notes.txt"), "text/plain")))

        // Strict SEND PDF & TXT supported
        assertTrue(resolvesActivity(Intent(Intent.ACTION_SEND).setType("application/pdf")))
        assertTrue(resolvesActivity(Intent(Intent.ACTION_SEND).setType("text/plain")))

        // APKs, ZIPs, Word docs, Images MUST NOT claim MainActivity chooser via wildcard */*
        assertFalse(resolvesActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://authority/app.apk"), "application/vnd.android.package-archive")))
        assertFalse(resolvesActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://authority/archive.zip"), "application/zip")))
        assertFalse(resolvesActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://authority/pic.png"), "image/png")))
        assertFalse(resolvesActivity(Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")))
    }

    // -------------------------------------------------------------------------
    // Phase 4: Layout-Aware PDF-to-Word (.docx), Tables, RTL, & Password Triage
    // -------------------------------------------------------------------------

    @Test
    fun pdfToWord_preservesLayoutTableStructure_validatesDocx_andRejectsEncryptedWithoutOcr() = runBlocking {
        // 1. Multi-column / tabular PDF
        val tablePdf = File(tempDir, "table_doc.pdf")
        PDDocument().use { doc ->
            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Invoice Summary")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 11f)
                cs.newLineAtOffset(72f, 670f)
                cs.showText("Item")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 11f)
                cs.newLineAtOffset(280f, 670f)
                cs.showText("Amount")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 11f)
                cs.newLineAtOffset(72f, 645f)
                cs.showText("Subscription")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 11f)
                cs.newLineAtOffset(280f, 645f)
                cs.showText("USD 49.00")
                cs.endText()
            }
            doc.save(tablePdf)
        }

        val outDocx = File(tempDir, "table_out.docx")
        val outcome = DocumentConverterEngine.convertPdfToWordDetailed(context, tablePdf, outDocx, "Invoice")
        assertTrue(outcome.errorMessage ?: "failed", outcome.success)
        assertTrue(outDocx.exists())
        assertTrue(DocumentConverterEngine.validateDocxPackage(outDocx))

        val docXml = ZipFile(outDocx).use { zip ->
            zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().readText()
        }
        assertTrue(docXml.contains("Invoice Summary"))
        assertTrue("Expected DOCX OpenXML table markup for columnar rows", docXml.contains("<w:tbl>"))
        assertTrue(docXml.contains("Subscription"))
        assertTrue(docXml.contains("USD 49.00"))

        // 2. Password-protected PDF MUST fail explicitly and NOT run OCR or invent pages
        val lockedPdf = File(tempDir, "locked.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            val policy = StandardProtectionPolicy("ownerSecret", "userSecret", AccessPermission())
            policy.encryptionKeyLength = 128
            doc.protect(policy)
            doc.save(lockedPdf)
        }
        val lockedDocx = File(tempDir, "locked_out.docx")
        val lockedOutcome = DocumentConverterEngine.convertPdfToWordDetailed(context, lockedPdf, lockedDocx)
        assertFalse(lockedOutcome.success)
        assertTrue(lockedOutcome.errorMessage?.contains("password", ignoreCase = true) == true)
        assertEquals(0, lockedOutcome.usedOcrPages)
        assertFalse(lockedDocx.exists())

        // 3. RTL and script detection helpers
        assertTrue(PdfLayoutDocxExtractor.containsRtlScript("اردو متن اور اردو کتاب"))
        assertFalse(PdfLayoutDocxExtractor.containsRtlScript("English Text"))
    }

    // -------------------------------------------------------------------------
    // Phase 5 & 6: Scanner Multi-Signal CV, Colored Paper, Coord Parity, Original First
    // -------------------------------------------------------------------------

    @Test
    fun scannerFilterOrder_defaultsToOriginalAtIndexZero() {
        assertEquals(ScanFilter.ORIGINAL, ScanFilter.entries.first())
        assertEquals(ScanFilter.ORIGINAL, ScannedPage(sourceUri = Uri.EMPTY).filter)
    }

    @Test
    fun documentEdgeDetector_detectsColoredPaperOnLightDeskAndLowLightDocument_withCoordParity() {
        val w = 320
        val h = 420

        // 1. Colored green/mint flyer on off-white tabletop (tests chroma fusion beyond white-only brightness)
        val coloredScene = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val lightDesk = Color.rgb(232, 232, 228)
        val greenPaper = Color.rgb(74, 178, 128)
        val coloredPixels = IntArray(w * h) { lightDesk }
        for (y in 68..356) {
            for (x in 54..268) {
                coloredPixels[y * w + x] = greenPaper
            }
        }
        coloredScene.setPixels(coloredPixels, 0, w, 0, 0, w, h)

        // 2. Low-light dim paper on very dark desk (tests percentile contrast normalization)
        val dimScene = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val dimBg = Color.rgb(10, 12, 16)
        val dimPaper = Color.rgb(52, 54, 58)
        val dimPixels = IntArray(w * h) { dimBg }
        for (y in 70..350) {
            for (x in 60..260) {
                dimPixels[y * w + x] = dimPaper
            }
        }
        dimScene.setPixels(dimPixels, 0, w, 0, 0, w, h)

        try {
            val coloredRes = DocumentEdgeDetector.detectFromBitmap(coloredScene)
            assertNotNull("Expected colored document quad over light desk", coloredRes.quad)
            assertTrue(coloredRes.confidenceScore >= 0.30f)

            val dimRes = DocumentEdgeDetector.detectFromBitmap(dimScene)
            assertNotNull("Expected low-light document quad after contrast normalization", dimRes.quad)
            assertTrue(dimRes.meanLuminance < 68f)
        } finally {
            coloredScene.recycle()
            dimScene.recycle()
        }

        // 3. Round-trip coordinate parity between 4:3 analysis frame, 16:9 preview, and 4:3 sensor photo
        val sourceQuad = DocumentEdgeDetector.NormalizedQuad(
            PointF(0.26f, 0.20f),
            PointF(0.74f, 0.22f),
            PointF(0.76f, 0.78f),
            PointF(0.24f, 0.76f)
        )
        val previewQuad = DocumentEdgeDetector.mapAnalysisQuadToPreview(
            quad = sourceQuad,
            analysisWidth = 1080,
            analysisHeight = 1440,
            previewWidth = 1080,
            previewHeight = 2400
        )
        // FILL_CENTER crops X [0.20..0.80] -> 0.26 shifts left to ~0.10 in preview coordinates
        assertTrue(abs(previewQuad.topLeft.x - 0.10f) < 0.01f)

        val photoQuad = DocumentEdgeDetector.mapPreviewQuadToSensorPhoto(
            previewQuad = previewQuad,
            photoWidth = 3000,
            photoHeight = 4000,
            previewWidth = 1080,
            previewHeight = 2400,
            zoomRatio = 1f
        )
        assertTrue(abs(photoQuad.topLeft.x - sourceQuad.topLeft.x) < 0.01f)
        assertTrue(abs(photoQuad.topLeft.y - sourceQuad.topLeft.y) < 0.01f)
        assertTrue(abs(photoQuad.bottomRight.x - sourceQuad.bottomRight.x) < 0.01f)
        assertTrue(abs(photoQuad.bottomRight.y - sourceQuad.bottomRight.y) < 0.01f)

        // 4. ContentScale.Fit crop bounds check (4:3 portrait photo inside wider container adds horizontal letterbox)
        val fitted = computeFittedImageRect(containerW = 1000f, containerH = 1000f, imageAspectRatio = 0.75f)
        assertEquals(750f, fitted.width, 0.5f)
        assertEquals(125f, fitted.left, 0.5f)
    }

    // -------------------------------------------------------------------------
    // Phase 9: Unclamped FPS Measurement & Jetpack JankStats Tracker
    // -------------------------------------------------------------------------

    @Test
    fun fpsMonitorAndJankTracker_reportGenuineMetricsWithoutFakeFloor() {
        // 30 frames in 1 second = 30 FPS (must NOT clamp to 60!)
        val fps30 = FpsMonitor.recordMeasuredSample(frames = 30, elapsedNanos = 1_000_000_000L)
        assertEquals(30, fps30)

        // 120 frames in 1 second = 120 FPS
        val fps120 = FpsMonitor.recordMeasuredSample(frames = 120, elapsedNanos = 1_000_000_000L)
        assertEquals(120, fps120)

        // JankStats telemetry tracking
        JankMetricsTracker.resetForTest()
        JankMetricsTracker.recordFrameData(isJank = false, durationUiNanos = 8_333_333L)
        JankMetricsTracker.recordFrameData(isJank = true, durationUiNanos = 24_000_000L)
        assertEquals(2, JankMetricsTracker.totalFrames.value)
        assertEquals(1, JankMetricsTracker.jankCount.value)
        assertEquals(24.0f, JankMetricsTracker.lastFrameDurationMs.value, 0.1f)
    }
}
