package com.example

import android.app.Application
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.fps.DisplayRefreshRateManager
import com.example.data.scan.DocumentScanProcessor
import com.example.data.scan.ScanFilter
import com.example.ui.PdfViewModel
import com.example.ui.screens.CreditScreen
import com.example.ui.theme.AcrobatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PerformanceAndCreditsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recommendOptimalFps_selects30ForConstrainedPhones_and60ForCapablePhones() {
        // Low-RAM Go device -> 30 FPS
        assertEquals(
            30,
            DisplayRefreshRateManager.recommendOptimalFps(
                isLowRamDevice = true,
                totalRamMb = 6144L,
                cpuCores = 8,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
        // <= 3 GB RAM -> 30 FPS
        assertEquals(
            30,
            DisplayRefreshRateManager.recommendOptimalFps(
                isLowRamDevice = false,
                totalRamMb = 3072L,
                cpuCores = 8,
                sdkInt = Build.VERSION_CODES.TIRAMISU
            )
        )
        // Quad-core CPU -> 30 FPS
        assertEquals(
            30,
            DisplayRefreshRateManager.recommendOptimalFps(
                isLowRamDevice = false,
                totalRamMb = 6144L,
                cpuCores = 4,
                sdkInt = Build.VERSION_CODES.TIRAMISU
            )
        )
        // Older Android 8 device with 4 GB RAM -> 30 FPS
        assertEquals(
            30,
            DisplayRefreshRateManager.recommendOptimalFps(
                isLowRamDevice = false,
                totalRamMb = 4096L,
                cpuCores = 8,
                sdkInt = Build.VERSION_CODES.O_MR1
            )
        )
        // Modern 6 GB octa-core phone -> 60 FPS
        assertEquals(
            60,
            DisplayRefreshRateManager.recommendOptimalFps(
                isLowRamDevice = false,
                totalRamMb = 6144L,
                cpuCores = 8,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )
    }

    @Test
    fun displayRefreshRateManager_hardLocksStrictlyTo30Or60() {
        assertEquals(30, DisplayRefreshRateManager.coerceToLockedTier(24))
        assertEquals(30, DisplayRefreshRateManager.coerceToLockedTier(30))
        assertEquals(30, DisplayRefreshRateManager.coerceToLockedTier(45))
        assertEquals(60, DisplayRefreshRateManager.coerceToLockedTier(46))
        assertEquals(60, DisplayRefreshRateManager.coerceToLockedTier(60))
        assertEquals(60, DisplayRefreshRateManager.coerceToLockedTier(90))
        assertEquals(60, DisplayRefreshRateManager.coerceToLockedTier(120))
        assertEquals(60, DisplayRefreshRateManager.coerceToLockedTier(165))

        DisplayRefreshRateManager.setPreferredRefreshRate(30)
        assertEquals(30, DisplayRefreshRateManager.preferredTargetFps.value)
        assertEquals(30, DisplayRefreshRateManager.currentRefreshRate.value)
        assertEquals(33L, DisplayRefreshRateManager.frameIntervalMs.value)
        assertFalse(DisplayRefreshRateManager.isAutoMode.value)

        DisplayRefreshRateManager.setPreferredRefreshRate(120)
        assertEquals(60, DisplayRefreshRateManager.preferredTargetFps.value)
        assertEquals(60, DisplayRefreshRateManager.currentRefreshRate.value)
        assertEquals(16L, DisplayRefreshRateManager.frameIntervalMs.value)
        assertTrue(DisplayRefreshRateManager.isLock60FpsActive.value)

        DisplayRefreshRateManager.setPreferredRefreshRate(null)
        assertNull(DisplayRefreshRateManager.preferredTargetFps.value)
        assertTrue(DisplayRefreshRateManager.isAutoMode.value)
    }

    @Test
    fun createAllFilterPreviewThumbnails_returnsValidBitmapPerFilter() {
        val src = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        try {
            val thumbs = DocumentScanProcessor.createAllFilterPreviewThumbnails(src, targetSize = 96)
            assertEquals(ScanFilter.entries.size, thumbs.size)
            ScanFilter.entries.forEach { filter ->
                val bmp = thumbs[filter]
                assertTrue("Missing or recycled thumbnail for $filter", bmp != null && !bmp.isRecycled)
                assertTrue(bmp!!.width in 40..96)
                assertTrue(bmp.height in 40..96)
            }
            thumbs.values.forEach { if (!it.isRecycled) it.recycle() }
        } finally {
            if (!src.isRecycled) src.recycle()
        }
    }

    @Test
    fun creditScreen_excludesFacebookAndFeedbackForm_andCyclesSocialMedia() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = PdfViewModel(app)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AcrobatTheme {
                Box(modifier = Modifier.requiredSize(420.dp, 2400.dp)) {
                    CreditScreen(viewModel = vm, updateViewModel = null, onBack = {})
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(100)

        // Feedback form must not appear in Developer/Credits section
        composeRule.onNodeWithTag("submit_feedback_button").assertDoesNotExist()
        composeRule.onNodeWithTag("feedback_form_card").assertDoesNotExist()

        // Facebook must be removed from Social Media
        composeRule.onNodeWithTag("social_chip_facebook").assertDoesNotExist()
        composeRule.onNodeWithText("Facebook").assertDoesNotExist()

        // Panel & 5s Auto toggle exist
        composeRule.onNode(hasTestTag("neon_follow_me_panel")).assertExists()
        composeRule.onNodeWithTag("social_autoplay_toggle").assertExists()

        // Initially Instagram, clicking next advances to GitHub smoothly
        composeRule.onNodeWithText("Follow on Instagram").assertExists()
        composeRule.onNodeWithTag("social_next_button").performClick()
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.onNodeWithText("Follow on GitHub").assertExists()

        // Auto-advances every 5 seconds to LinkedIn
        composeRule.mainClock.advanceTimeBy(5200)
        composeRule.onNodeWithText("Follow on LinkedIn").assertExists()
    }
}
