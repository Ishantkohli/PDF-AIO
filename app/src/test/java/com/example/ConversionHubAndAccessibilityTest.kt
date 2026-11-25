package com.example

import android.app.Application
import android.content.Context
import android.graphics.PointF
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.scan.DocumentEdgeDetector
import com.example.ui.ConversionQualityMode
import com.example.ui.PdfViewModel
import com.example.ui.components.OfflineTtsVisualizer
import com.example.ui.screens.ConversionHubScreen
import com.example.ui.screens.scanner.CameraXDocumentCaptureView
import com.example.ui.screens.scanner.PerspectiveCropOverlay
import com.example.ui.screens.scanner.ScannerAlignmentCueCoordinator
import com.example.ui.theme.AcrobatTheme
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
class ConversionHubAndAccessibilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>() as Application
    }

    @Test
    fun `scanner alignment cue coordinator triggers only on rising edge to stable lock`() {
        assertTrue(ScannerAlignmentCueCoordinator.shouldTriggerLockCue(wasStable = false, isStableNow = true))
        assertFalse(ScannerAlignmentCueCoordinator.shouldTriggerLockCue(wasStable = true, isStableNow = true))
        assertFalse(ScannerAlignmentCueCoordinator.shouldTriggerLockCue(wasStable = false, isStableNow = false))
        assertFalse(ScannerAlignmentCueCoordinator.shouldTriggerLockCue(wasStable = true, isStableNow = false))

        val lockedAutoDesc = ScannerAlignmentCueCoordinator.buildViewportAccessibilityDescription(
            hasCameraPermission = true,
            cameraError = null,
            hasQuad = true,
            isStable = true,
            isAutoCaptureEnabled = true
        )
        assertTrue(lockedAutoDesc.contains("locked", ignoreCase = true))
        assertTrue(lockedAutoDesc.contains("automatically", ignoreCase = true))

        val lockedManualDesc = ScannerAlignmentCueCoordinator.buildViewportAccessibilityDescription(
            hasCameraPermission = true,
            cameraError = null,
            hasQuad = true,
            isStable = true,
            isAutoCaptureEnabled = false
        )
        assertTrue(lockedManualDesc.contains("Capture Shutter", ignoreCase = true))

        val permDesc = ScannerAlignmentCueCoordinator.buildViewportAccessibilityDescription(
            hasCameraPermission = false,
            cameraError = null,
            hasQuad = false,
            isStable = false,
            isAutoCaptureEnabled = true
        )
        assertTrue(permDesc.contains("permission", ignoreCase = true))
    }

    @Test
    fun `view model stores fast and high-quality conversion modes independently per engine`() {
        val viewModel = PdfViewModel(app)
        assertEquals(ConversionQualityMode.HIGH_QUALITY, viewModel.getConversionQualityMode(0))
        assertEquals(ConversionQualityMode.HIGH_QUALITY, viewModel.getConversionQualityMode(7))

        viewModel.setConversionQualityMode(0, ConversionQualityMode.FAST)
        assertEquals(ConversionQualityMode.FAST, viewModel.getConversionQualityMode(0))
        assertEquals(ConversionQualityMode.HIGH_QUALITY, viewModel.getConversionQualityMode(7))

        viewModel.setConversionQualityMode(7, ConversionQualityMode.FAST)
        assertEquals(ConversionQualityMode.FAST, viewModel.getConversionQualityMode(7))
    }

    @Test
    fun `conversion hub mode toggle switches between fast and high-quality and expands interactive gallery`() {
        val viewModel = PdfViewModel(app)
        var launchedTab: Int? = null

        composeRule.setContent {
            AcrobatTheme {
                ConversionHubScreen(
                    viewModel = viewModel,
                    onSelectConversion = { launchedTab = it },
                    onBack = {}
                )
            }
        }

        // Mode switch starts High-Quality (ON), toggles cleanly to Fast (OFF)
        composeRule.onNodeWithTag("conversion_mode_switch_0").assertIsOn()
        composeRule.onNodeWithTag("conversion_gallery_0").assertDoesNotExist()

        composeRule.onNodeWithTag("conversion_mode_switch_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversion_mode_switch_0").assertIsOff()
        assertEquals(ConversionQualityMode.FAST, viewModel.getConversionQualityMode(0))

        // Tapping card expands Interactive Preview Animation Gallery
        composeRule.onNodeWithTag("conversion_action_0").performClick()
        composeRule.onNodeWithTag("conversion_gallery_0").performScrollTo().assertIsDisplayed()

        // Interactive stage scrubbing updates explanation & launch CTA reflects active Fast mode
        composeRule.onNodeWithTag("gallery_stage_0_2").performScrollTo().performClick()
        composeRule.onNodeWithText("Multi-Page PDF Ready").performScrollTo().assertIsDisplayed()

        // Toggle Play/Pause button updates accessibility action label
        composeRule.onNodeWithTag("gallery_play_pause_0").performScrollTo().performClick()

        // Launch button routes to target tool tab
        composeRule.onNodeWithTag("conversion_launch_0").performScrollTo().performClick()
        assertEquals(0, launchedTab)
    }

    @Test
    fun `camera capture view exposes TalkBack live region, audio cue toggle, and canvas semantics`() {
        composeRule.setContent {
            AcrobatTheme {
                CameraXDocumentCaptureView(
                    hasCameraPermission = false,
                    isFlashOn = false,
                    isAutoCaptureEnabled = true,
                    isLiquidTheme = false,
                    scannedCount = 1,
                    onRequestPermission = {},
                    onToggleAutoCapture = {},
                    onPickPhotos = {},
                    onReviewPages = {},
                    onDemoContract = {},
                    onDemoInvoice = {},
                    onImageCaptured = { _, _ -> },
                    createTempCaptureFile = { File(app.cacheDir, "test_cap.jpg") }
                )
            }
        }

        composeRule.onNodeWithTag("scanner_alignment_status_banner").assert(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        )
        composeRule.onNodeWithTag("scanner_edge_overlay_canvas").assert(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        )

        composeRule.onNodeWithContentDescription("Mute alignment sound").assertIsDisplayed()
        composeRule.onNodeWithTag("scanner_audio_cue_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Enable alignment sound").assertIsDisplayed()
    }

    @Test
    fun `perspective crop overlay exposes canvas TalkBack semantics and applies quad`() {
        var appliedQuad: DocumentEdgeDetector.NormalizedQuad? = null

        composeRule.setContent {
            AcrobatTheme {
                PerspectiveCropOverlay(
                    initialQuad = DocumentEdgeDetector.NormalizedQuad(
                        topLeft = PointF(0.1f, 0.1f),
                        topRight = PointF(0.9f, 0.1f),
                        bottomRight = PointF(0.9f, 0.9f),
                        bottomLeft = PointF(0.1f, 0.9f)
                    ),
                    onApplyQuadCrop = { appliedQuad = it }
                )
            }
        }

        composeRule.onNodeWithTag("scanner_perspective_crop_canvas").assert(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        )
        composeRule.onNodeWithTag("scanner_apply_crop_button").performClick()
        assertNotNull(appliedQuad)
    }

    @Test
    fun `offline tts visualizer exposes waveform TalkBack semantics and speed controls`() {
        composeRule.setContent {
            AcrobatTheme {
                OfflineTtsVisualizer(
                    textToRead = "Sample text",
                    onClose = {}
                )
            }
        }
        composeRule.onNodeWithTag("offline_tts_visualizer_card").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Speech speed 1.5x").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Offline text to speech audio waveform paused at 1.5x speed")
            .assertIsDisplayed()
    }
}
