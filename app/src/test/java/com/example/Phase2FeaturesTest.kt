package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AnnotationEntity
import com.example.data.local.PdfDatabase
import com.example.data.local.VaultDocumentEntity
import com.example.data.pdf.MyersDiff
import com.example.data.pdf.PdfBoxInitializer
import com.example.data.pdf.PdfRedactionEngine
import com.example.data.pdf.PdfSecurityEngine
import com.example.data.vault.VaultCryptoEngine
import com.example.data.vault.VaultPreferences
import com.example.ui.PdfViewModel
import com.example.ui.components.SearchAndRedactDialog
import com.example.ui.screens.PdfDiffScreen
import com.example.ui.screens.PrivateVaultScreen
import com.example.ui.screens.tools.SecurityAndMetadataTab
import com.example.ui.theme.AcrobatTheme
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.util.Calendar
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase2FeaturesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var testKeyProvider: VaultCryptoEngine.SecretKeyProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PdfBoxInitializer.ensureInitialized(context)
        tempDir = File(context.cacheDir, "phase2_test_${System.nanoTime()}").apply { mkdirs() }
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key: SecretKey = keyGen.generateKey()
        testKeyProvider = object : VaultCryptoEngine.SecretKeyProvider {
            override fun getOrCreateSecretKey(): SecretKey = key
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        VaultCryptoEngine.wipeEphemeralDirectory(context)
    }

    @Test
    fun vaultCryptoEngine_encryptsDecryptsDetectsTamperAndWipesEphemeral() {
        val secretBytes = "Confidential PDF byte payload %PDF-1.7".toByteArray(Charsets.UTF_8)
        val encrypted = VaultCryptoEngine.encryptBytes(secretBytes, testKeyProvider)
        assertFalse(encrypted.contentEquals(secretBytes))

        val decrypted = VaultCryptoEngine.decryptBytes(encrypted, testKeyProvider)
        assertArrayEquals(secretBytes, decrypted)

        // Tamper one ciphertext byte -> must fail GCM authentication tag check
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        var tamperCaught = false
        try {
            VaultCryptoEngine.decryptBytes(tampered, testKeyProvider)
        } catch (_: AEADBadTagException) {
            tamperCaught = true
        }
        assertTrue("Modified ciphertext must throw AEADBadTagException", tamperCaught)

        // File round-trip + ephemeral cleanup
        val srcFile = File(tempDir, "plain.pdf").apply { writeBytes(secretBytes) }
        val vaultBlob = File(tempDir, "sealed.vault")
        val ephemDir = VaultCryptoEngine.getEphemeralCacheDir(context)
        val restoredEphem = File(ephemDir, "ephem_preview.pdf")

        assertTrue(VaultCryptoEngine.encryptFile(srcFile, vaultBlob, testKeyProvider).isSuccess)
        assertTrue(VaultCryptoEngine.decryptFileToTarget(vaultBlob, restoredEphem, testKeyProvider).isSuccess)
        assertArrayEquals(secretBytes, restoredEphem.readBytes())

        VaultCryptoEngine.wipeEphemeralDirectory(context)
        assertFalse("Ephemeral preview must be deleted on wipe", restoredEphem.exists())
    }

    @Test
    fun roomMigration2To3_preservesDocumentsAndCreatesVaultTable() = runBlocking {
        val dbName = "mig2to3_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS documents (
                            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            uriString TEXT NOT NULL,
                            title TEXT NOT NULL,
                            filePath TEXT NOT NULL,
                            sourceUri TEXT NOT NULL DEFAULT '',
                            pageCount INTEGER NOT NULL,
                            lastReadPage INTEGER NOT NULL,
                            readingMode TEXT NOT NULL,
                            colorFilter TEXT NOT NULL,
                            isFavorite INTEGER NOT NULL,
                            isSample INTEGER NOT NULL,
                            isPinned INTEGER NOT NULL DEFAULT 0,
                            folderCategory TEXT NOT NULL DEFAULT 'General',
                            author TEXT NOT NULL DEFAULT '',
                            subject TEXT NOT NULL DEFAULT '',
                            keywords TEXT NOT NULL DEFAULT '',
                            lastOpenedTimestamp INTEGER NOT NULL,
                            fileSizeBytes INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS annotations (
                            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            documentId INTEGER NOT NULL,
                            pageIndex INTEGER NOT NULL,
                            type TEXT NOT NULL,
                            pointsJson TEXT NOT NULL,
                            colorHex INTEGER NOT NULL,
                            strokeWidth REAL NOT NULL,
                            posX REAL NOT NULL,
                            posY REAL NOT NULL,
                            width REAL NOT NULL,
                            height REAL NOT NULL,
                            textContent TEXT NOT NULL,
                            timestamp INTEGER NOT NULL,
                            opacity REAL NOT NULL DEFAULT 1.0,
                            extraData TEXT NOT NULL DEFAULT ''
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS signatures (
                            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            title TEXT NOT NULL,
                            pathsJson TEXT NOT NULL,
                            createdTimestamp INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS bookmarks (
                            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            documentId INTEGER NOT NULL,
                            pageIndex INTEGER NOT NULL,
                            label TEXT NOT NULL,
                            createdTimestamp INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS index_bookmarks_documentId ON bookmarks(documentId)"
                    )
                    db.execSQL(
                        """
                        INSERT INTO documents (id, uriString, title, filePath, sourceUri, pageCount, lastReadPage, readingMode, colorFilter, isFavorite, isSample, isPinned, folderCategory, author, subject, keywords, lastOpenedTimestamp, fileSizeBytes)
                        VALUES (7, 'file:///tmp/contract.pdf', 'ContractV2', '/tmp/contract.pdf', '', 5, 2, 'VERTICAL', 'NONE', 1, 0, 1, 'Legal', 'Alice', 'NDA', 'nda', 1700000000000, 8192)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(config).writableDatabase.close()

        val migratedDb = Room.databaseBuilder(context, PdfDatabase::class.java, dbName)
            .addMigrations(PdfDatabase.MIGRATION_1_2, PdfDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = migratedDb.pdfDao()
            val preserved = dao.getDocumentByIdSync(7L)
            assertNotNull(preserved)
            assertEquals("ContractV2", preserved!!.title)
            assertEquals("Legal", preserved.folderCategory)

            val vaultId = dao.insertVaultDocument(
                VaultDocumentEntity(
                    title = "Secret Tax Return",
                    encryptedFilePath = "/data/user/0/tax.vault",
                    originalFileSizeBytes = 20480L,
                    pageCount = 4
                )
            )
            assertTrue(vaultId > 0L)
            val allVault = dao.getAllVaultDocumentsSync()
            assertEquals(1, allVault.size)
            assertEquals("Secret Tax Return", allVault[0].title)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun pdfSecurityEngine_granularPermissionsInspectionAndOneTapPrivacyScrubber() = runBlocking {
        val samplePdf = File(tempDir, "rich_meta.pdf")
        val xmpXml = """
            <?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:pdf="http://ns.adobe.com/pdf/1.3/">
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Confidential Merger</rdf:li></rdf:Alt></dc:title>
                  <pdf:Producer>Secret Corp Tool</pdf:Producer>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
            <?xpacket end="w"?>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        PDDocument().use { doc ->
            doc.documentInformation = PDDocumentInformation().apply {
                title = "M&A Agreement"
                author = "John Doe"
                subject = "Corporate"
                keywords = "merger, secret"
                creator = "WriterPro"
                producer = "PDFEngine"
                creationDate = Calendar.getInstance()
                modificationDate = Calendar.getInstance()
            }
            val meta = PDMetadata(doc)
            meta.importXMPMetadata(xmpXml)
            doc.documentCatalog.metadata = meta

            val page = PDPage()
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Preserved Legal Clause Body")
                cs.endText()
            }
            doc.save(samplePdf)
        }

        // 1. Inspect XMP + Info before scrubbing
        val preInspect = PdfSecurityEngine.inspectPdfSecurity(context, samplePdf).getOrThrow()
        assertFalse(preInspect.isEncrypted)
        assertTrue(preInspect.hasXmpMetadata)
        assertEquals("M&A Agreement", preInspect.title)
        assertEquals("John Doe", preInspect.author)
        assertTrue(preInspect.xmpFields.values.any { it.contains("Confidential Merger") || it.contains("Secret Corp Tool") })

        // 2. Granular Owner/User Permissions Encryption
        val protectedPdf = File(tempDir, "granular_locked.pdf")
        val encRes = PdfSecurityEngine.encryptPdf(
            context = context,
            sourceFile = samplePdf,
            outputFile = protectedPdf,
            userPassword = "user123",
            ownerPassword = "owner999",
            permissions = PdfSecurityEngine.PermissionOptions(
                allowPrinting = false,
                allowPrintingFaithful = false,
                allowCopying = true,
                allowModifyingContent = false,
                allowModifyAnnotations = true,
                allowFillInForms = true,
                allowAssembleDocument = false,
                allowAccessibility = true,
                keyLengthBits = 256
            )
        )
        assertTrue(encRes.isSuccess)

        val userInspect = PdfSecurityEngine.inspectPdfSecurity(context, protectedPdf, "user123").getOrThrow()
        assertTrue(userInspect.isEncrypted)
        assertFalse(userInspect.canPrint)
        assertTrue(userInspect.canExtractContent)
        assertFalse(userInspect.canModify)
        assertTrue(userInspect.canModifyAnnotations)
        assertTrue(userInspect.canFillInForm)
        assertFalse(userInspect.canAssembleDocument)

        // 3. One-Tap Privacy Scrubber strips Info + Dates + XMP while preserving page text
        val scrubbedPdf = File(tempDir, "scrubbed_clean.pdf")
        val scrubRes = PdfSecurityEngine.scrubAllMetadata(context, samplePdf, scrubbedPdf).getOrThrow()
        assertTrue(scrubRes.infoCleared)
        assertTrue(scrubRes.xmpCleared)
        assertTrue(scrubRes.verifiedClean)

        val postInspect = PdfSecurityEngine.inspectPdfSecurity(context, scrubbedPdf).getOrThrow()
        assertFalse(postInspect.hasXmpMetadata)
        assertEquals("", postInspect.title)
        assertEquals("", postInspect.author)
        assertEquals("", postInspect.creator)
        assertEquals("", postInspect.producer)
        PDDocument.load(scrubbedPdf).use { d ->
            assertTrue(PDFTextStripper().getText(d).contains("Preserved Legal Clause Body"))
        }
    }

    @Test
    fun pdfRedactionEngine_searchAndRedactMatchesPatternsAndAudits() = runBlocking {
        val piiPdf = File(tempDir, "pii_doc.pdf")
        PDDocument().use { doc ->
            doc.documentInformation = PDDocumentInformation().apply {
                title = "HR Roster"
                author = "Admin Team"
            }
            val page1 = PDPage()
            doc.addPage(page1)
            PDPageContentStream(doc, page1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(60f, 700f)
                cs.showText("Contact alice.smith@example.com or call 555-867-5309")
                cs.newLineAtOffset(0f, -24f)
                cs.showText("Employee Tax ID: 123-45-6789 CONFIDENTIAL")
                cs.endText()
            }
            doc.save(piiPdf)
        }

        val emailMatches = PdfRedactionEngine.findRedactionMatches(
            context = context,
            pdfFile = piiPdf,
            query = "",
            preset = PdfRedactionEngine.SensitivePatternPreset.EMAIL
        ).getOrThrow()
        assertEquals(1, emailMatches.size)
        assertEquals("alice.smith@example.com", emailMatches[0].matchedText)
        assertTrue(emailMatches[0].boxes.isNotEmpty())

        val ssnMatches = PdfRedactionEngine.findRedactionMatches(
            context = context,
            pdfFile = piiPdf,
            query = "",
            preset = PdfRedactionEngine.SensitivePatternPreset.SSN_TAX_ID
        ).getOrThrow()
        assertEquals(1, ssnMatches.size)
        assertEquals("123-45-6789", ssnMatches[0].matchedText)

        val literalMatches = PdfRedactionEngine.findRedactionMatches(
            context = context,
            pdfFile = piiPdf,
            query = "confidential",
            preset = PdfRedactionEngine.SensitivePatternPreset.CUSTOM_TEXT
        ).getOrThrow()
        assertEquals(1, literalMatches.size)

        val queuedBoxes = (emailMatches + ssnMatches).flatMap { m ->
            m.boxes.map { b ->
                AnnotationEntity(
                    documentId = 1L,
                    pageIndex = m.pageIndex,
                    type = "REDACT",
                    posX = b.left,
                    posY = b.top,
                    width = b.width,
                    height = b.height,
                    textContent = m.matchedText
                )
            }
        }
        val audit = PdfRedactionEngine.auditPendingRedactions(context, piiPdf, queuedBoxes)
        assertEquals(queuedBoxes.size, audit.totalBoxes)
        assertEquals(listOf(0), audit.affectedPages)
        assertTrue(audit.presentInfoKeys.contains("Author"))
        assertTrue(audit.matchedSnippets.isNotEmpty())
    }

    @Test
    fun myersDiff_perPageSummaryThresholdAndPdfReportGeneration() {
        val pagesA = listOf(
            listOf("Section 1", "Original Rate 5%"),
            listOf("Section 2", "Identical Clause")
        )
        val pagesB = listOf(
            listOf("Section 1", "Revised Rate 7%", "Added Bonus"),
            listOf("Section 2", "Identical Clause")
        )
        val perPage = MyersDiff.computePerPageSummary(pagesA, pagesB)
        assertEquals(2, perPage.size)
        assertTrue(perPage[0].hasChanges)
        assertEquals(1, perPage[0].removedCount)
        assertEquals(2, perPage[0].addedCount)
        assertFalse(perPage[1].hasChanges)

        // Pixel threshold sensitivity check
        val bmp1 = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 200, 200)) }
        val bmp2 = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(218, 218, 218)) }
        val sensitive = MyersDiff.computePixelDiffBitmap(bmp1, bmp2, threshold = 10)
        val tolerant = MyersDiff.computePixelDiffBitmap(bmp1, bmp2, threshold = 32)
        assertTrue(sensitive.second > 90.0)
        assertEquals(0.0, tolerant.second, 0.01)

        // Export valid PDF comparison report
        val reportPdf = File(tempDir, "diff_report.pdf")
        val fullSummary = MyersDiff.computeLineDiff(pagesA.flatten(), pagesB.flatten())
        val pdfRes = MyersDiff.generateComparisonPdfReport(
            outputFile = reportPdf,
            nameA = "Original.pdf",
            nameB = "Revised.pdf",
            pageCountA = 2,
            pageCountB = 2,
            perPageStats = perPage,
            summary = fullSummary,
            pixelDiffPercent = 12.5
        )
        assertTrue(pdfRes.isSuccess)
        assertTrue(reportPdf.exists() && reportPdf.length() > 100L)
        PDDocument.load(reportPdf).use { doc ->
            assertTrue(doc.numberOfPages >= 1)
        }
    }

    @Test
    fun phase2Ui_privateVaultSecurityTabSearchRedactAndPdfDiffRender() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PdfViewModel(app)
        VaultPreferences.initialize(app)

        // 1. PrivateVaultScreen Locked -> Auto-lock chip -> Unlocked state
        vm.setVaultUnlocked(false)
        composeRule.setContent {
            AcrobatTheme {
                PrivateVaultScreen(viewModel = vm, onBack = {})
            }
        }
        composeRule.onNodeWithTag("vault_locked_gate").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_unlock_button").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_autolock_300").performScrollTo().performClick()
        assertEquals(300, vm.vaultAutoLockSeconds.value)

        vm.setVaultUnlocked(true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_unlocked_list").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_import_pdf_button").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_lock_now_button").performClick()
        composeRule.waitForIdle()
        assertFalse(vm.isVaultUnlocked.value)
    }

    @Test
    fun phase2Ui_securityAndMetadataTabControlsDisplayed() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PdfViewModel(app)
        composeRule.setContent {
            AcrobatTheme {
                SecurityAndMetadataTab(viewModel = vm, documents = emptyList(), currentDoc = null)
            }
        }
        composeRule.onNodeWithTag("sec_inspector_card").assertIsDisplayed()
        composeRule.onNodeWithTag("sec_tab_list").performScrollToNode(hasTestTag("sec_perm_print"))
        composeRule.onNodeWithTag("sec_perm_print").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("sec_tab_list").performScrollToNode(hasTestTag("sec_perm_assemble"))
        composeRule.onNodeWithTag("sec_perm_assemble").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("sec_tab_list").performScrollToNode(hasTestTag("sec_scrub_metadata_button"))
        composeRule.onNodeWithTag("sec_scrub_metadata_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun phase2Ui_searchAndRedactDialogScansAndQueues() {
        var queuedCount = 0
        composeRule.setContent {
            AcrobatTheme {
                SearchAndRedactDialog(
                    currentPage = 0,
                    onDismiss = {},
                    onScan = { _, _, _, callback ->
                        callback(
                            Result.success(
                                listOf(
                                    PdfRedactionEngine.SearchRedactMatch(
                                        id = "m1",
                                        pageIndex = 0,
                                        matchedText = "alice@example.com",
                                        snippet = "Email: alice@example.com",
                                        boxes = listOf(PdfRedactionEngine.NormalizedBox(0.1f, 0.2f, 0.3f, 0.03f))
                                    )
                                )
                            )
                        )
                    },
                    onQueueSelected = { selected -> queuedCount = selected.size }
                )
            }
        }
        composeRule.onNodeWithTag("redact_search_input").performTextInput("alice")
        composeRule.onNodeWithTag("redact_scan_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("P1: alice@example.com").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("redact_queue_selected_button").performClick()
        assertEquals(1, queuedCount)
    }

    @Test
    fun phase2Ui_pdfDiffScreenModeAndZoomControls() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PdfViewModel(app)
        composeRule.setContent {
            AcrobatTheme {
                PdfDiffScreen(viewModel = vm, onBack = {})
            }
        }
        composeRule.onNodeWithTag("pdf_diff_pick_a").assertIsDisplayed()
        composeRule.onNodeWithTag("pdf_diff_pick_b").assertIsDisplayed()
        composeRule.onNodeWithTag("diff_mode_side_by_side").performClick()
        composeRule.onNodeWithTag("diff_zoom_in").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Sync Zoom: 125%").assertIsDisplayed()
        composeRule.onNodeWithTag("diff_zoom_reset").performClick()
        composeRule.onNodeWithText("Sync Zoom: 100%").assertIsDisplayed()
    }
}
