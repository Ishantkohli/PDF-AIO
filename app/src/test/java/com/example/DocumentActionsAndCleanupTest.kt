package com.example

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DocumentEntity
import com.example.data.pdf.ShareCoordinator
import com.example.ui.AppScreen
import com.example.ui.PdfViewModel
import com.example.ui.components.DeleteDocumentConfirmDialog
import com.example.ui.components.RefreshRateDialog
import com.example.ui.components.SetDocumentPasswordDialog
import com.example.ui.screens.CreditScreen
import com.example.ui.theme.AcrobatTheme
import com.example.update.UpdateManager
import com.example.update.UpdateViewModel
import kotlinx.coroutines.runBlocking
import androidx.core.content.FileProvider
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
class DocumentActionsAndCleanupTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    @After
    fun resetFileProviderCache() {
        runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    @Test
    fun appScreen_excludesBootupShowcase() {
        assertFalse(AppScreen.entries.any { it.name == "BOOTUP_SHOWCASE" })
    }

    @Test
    fun updateViewModel_locksRepositorySettingsAndNeverOpensDialog() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val updateVm = UpdateViewModel(app)

        updateVm.openSettingsDialog()
        assertFalse(updateVm.showSettingsDialog.value)

        updateVm.saveRepoSettings(app, "evil-user", "wrong-repo")
        assertFalse(updateVm.showSettingsDialog.value)
        assertEquals(UpdateManager.DEFAULT_GITHUB_OWNER, UpdateManager.getGithubOwner(app))
        assertEquals(UpdateManager.DEFAULT_GITHUB_REPO, UpdateManager.getGithubRepo(app))
    }

    @Test
    fun creditScreen_hidesUpdateSettingsGearButton() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PdfViewModel(app)
        val updateVm = UpdateViewModel(app)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AcrobatTheme {
                Box(modifier = Modifier.requiredSize(420.dp, 2400.dp)) {
                    CreditScreen(viewModel = vm, updateViewModel = updateVm, onBack = {})
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(100)

        composeRule.onNodeWithTag("developer_check_for_update_button").assertExists()
        composeRule.onNodeWithTag("developer_update_settings_button").assertDoesNotExist()
    }

    @Test
    fun refreshRateDialog_excludesReplayBootupButton() {
        composeRule.setContent {
            AcrobatTheme {
                RefreshRateDialog(
                    showFpsHud = false,
                    onToggleFpsHud = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText("Replay Bootup Showcase").assertDoesNotExist()
        composeRule.onNodeWithTag("fps_option_auto").assertExists()
        composeRule.onNodeWithTag("fps_option_60").assertExists()
        composeRule.onNodeWithTag("fps_option_30").assertExists()
    }

    @Test
    fun shareCoordinator_customPdfAndTxtNames_setsChooserClipDataAndReadGrant() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tmpPdf = File(app.cacheDir, "original_report_test.pdf").apply {
            writeBytes("%PDF-1.4\n%test\n%%EOF\n".toByteArray())
        }
        val tmpTxt = File(app.cacheDir, "notes_test.txt").apply {
            writeText("Hello PDF AIO")
        }
        try {
            val doc = DocumentEntity(
                id = 77L,
                uriString = "",
                title = "Original: Report.pdf",
                filePath = tmpPdf.absolutePath,
                pageCount = 1,
                fileSizeBytes = tmpPdf.length()
            )
            val customPdf = ShareCoordinator.prepareShare(
                context = app,
                doc = doc,
                option = ShareCoordinator.ShareOption.PDF_CUSTOM_NAME,
                annotations = emptyList(),
                activeWatermark = null,
                customPdfName = "Renamed Invoice 2026.pdf"
            ).getOrThrow()

            assertEquals("Renamed Invoice 2026.pdf", customPdf.displayName)
            assertEquals("application/pdf", customPdf.mimeType)
            assertTrue(customPdf.stagedFile.exists())
            assertTrue(customPdf.contentUri.toString().startsWith("content://${app.packageName}.fileprovider/"))

            val chooser = ShareCoordinator.buildShareIntent(app, customPdf)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertNotNull("Chooser must carry clipData for Android 10-15 URI grants", chooser.clipData)
            assertTrue(
                "Chooser must include FLAG_GRANT_READ_URI_PERMISSION",
                (chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
            )

            // Custom filename for TXT file
            val customTxt = ShareCoordinator.prepareShareForFile(
                context = app,
                filePath = tmpTxt.absolutePath,
                uriCandidates = emptyList(),
                displayTitle = "notes_test.txt",
                isPdf = false,
                option = ShareCoordinator.ShareOption.PDF_CUSTOM_NAME,
                customName = "Meeting_Summary.txt"
            ).getOrThrow()

            assertEquals("Meeting_Summary.txt", customTxt.displayName)
            assertEquals("text/plain", customTxt.mimeType)
            assertTrue(customTxt.stagedFile.exists())

            // IMAGE_PNG gracefully rejects plain text files
            val imgOnTxt = ShareCoordinator.prepareShareForFile(
                context = app,
                filePath = tmpTxt.absolutePath,
                uriCandidates = emptyList(),
                displayTitle = "notes_test.txt",
                isPdf = false,
                option = ShareCoordinator.ShareOption.IMAGE_PNG
            )
            assertTrue(imgOnTxt.isFailure)
        } finally {
            tmpPdf.delete()
            tmpTxt.delete()
        }
    }

    @Test
    fun setDocumentPasswordDialog_validatesLengthAndConfirmation() {
        var submittedPassword: String? = null
        composeRule.setContent {
            AcrobatTheme {
                SetDocumentPasswordDialog(
                    title = "Confidential.pdf",
                    canReplaceOriginal = true,
                    isEncrypting = false,
                    errorMessage = null,
                    onDismiss = {},
                    onConfirm = { pwd, _, _, _ -> submittedPassword = pwd }
                )
            }
        }

        // Disabled initially
        composeRule.onNodeWithTag("confirm_set_password_button").assertIsNotEnabled()

        // Mismatched passwords stay disabled
        composeRule.onNodeWithTag("doc_password_input").performTextInput("Secret123")
        composeRule.onNodeWithTag("doc_password_confirm_input").performTextInput("Secret12")
        composeRule.onNodeWithTag("confirm_set_password_button").assertIsNotEnabled()

        // Matching passwords enable & trigger callback
        composeRule.onNodeWithTag("doc_password_confirm_input").performTextInput("3")
        composeRule.onNodeWithTag("confirm_set_password_button").assertIsEnabled().performClick()
        assertEquals("Secret123", submittedPassword)
    }

    @Test
    fun deleteDocumentConfirmDialog_invokesConfirmCallback() {
        var confirmed = false
        composeRule.setContent {
            AcrobatTheme {
                DeleteDocumentConfirmDialog(
                    title = "OldInvoice.pdf",
                    isDeviceStorageFile = true,
                    isSample = false,
                    isDeleting = false,
                    onDismiss = {},
                    onConfirm = { confirmed = true }
                )
            }
        }
        composeRule.onNodeWithText("OldInvoice.pdf").assertExists()
        composeRule.onNodeWithTag("confirm_delete_doc_button").performClick()
        assertTrue(confirmed)
    }
}
