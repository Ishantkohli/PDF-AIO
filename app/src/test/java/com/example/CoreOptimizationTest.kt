package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.data.pdf.MyersDiff
import com.example.data.scan.DocumentOcrEngine
import com.example.ui.theme.AppThemeStyle
import com.example.ui.theme.ThemeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoreOptimizationTest {

    @Test
    fun myersDiff_identicalLargeDocument_trimsInLinearTime() {
        val lines = List(2000) { "Paragraph line number $it with unchanged content." }
        val summary = MyersDiff.computeLineDiff(lines, lines)
        assertEquals(2000, summary.equalCount)
        assertEquals(0, summary.addedCount)
        assertEquals(0, summary.removedCount)
        assertTrue(summary.changePositions.isEmpty())
        assertEquals(1, summary.lines.first().lineNumberA)
        assertEquals(2000, summary.lines.last().lineNumberB)
    }

    @Test
    fun myersDiff_singleMiddleEdit_preservesExactLineNumbers() {
        val a = listOf("Header", "Line 2", "Old Line 3", "Line 4", "Footer")
        val b = listOf("Header", "Line 2", "New Line 3", "Line 4", "Footer")
        val summary = MyersDiff.computeLineDiff(a, b)

        assertEquals(4, summary.equalCount)
        assertEquals(1, summary.removedCount)
        assertEquals(1, summary.addedCount)
        assertEquals(listOf(2, 3), summary.changePositions)

        val deleted = summary.lines.first { it.type == MyersDiff.OpType.DELETE }
        val inserted = summary.lines.first { it.type == MyersDiff.OpType.INSERT }
        assertEquals("Old Line 3", deleted.text)
        assertEquals(3, deleted.lineNumberA)
        assertEquals("New Line 3", inserted.text)
        assertEquals(3, inserted.lineNumberB)

        val last = summary.lines.last()
        assertEquals(MyersDiff.OpType.EQUAL, last.type)
        assertEquals(5, last.lineNumberA)
        assertEquals(5, last.lineNumberB)
    }

    @Test
    fun myersDiff_startAndEndInsertions_reconstructsTargetExactly() {
        val a = listOf("B", "C")
        val b = listOf("A", "B", "C", "D")
        val summary = MyersDiff.computeLineDiff(a, b)

        val reconstructedB = summary.lines
            .filter { it.type != MyersDiff.OpType.DELETE }
            .map { it.text }
        assertEquals(b, reconstructedB)
        assertEquals(2, summary.equalCount)
        assertEquals(2, summary.addedCount)
        assertEquals(0, summary.removedCount)
    }

    @Test
    fun myersDiff_largeDivergedFallback_handlesOverEditCapSafely() {
        val a = List(600) { "Old unique line $it" }
        val b = List(600) { "New unique line $it" }
        val summary = MyersDiff.computeLineDiff(a, b)

        // D = 1200 > 850 cap: triggers safe bounded fallback without OOM
        assertEquals(600, summary.removedCount)
        assertEquals(600, summary.addedCount)
        assertEquals(0, summary.equalCount)
        assertEquals(1200, summary.lines.size)
    }

    @Test
    fun pixelDiff_identicalWhiteAndAlteredPatch_computesExactPercentage() {
        val a = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val bSame = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val (diffSame, pctSame) = MyersDiff.computePixelDiffBitmap(a, bSame, threshold = 24)
        assertEquals(0.0, pctSame, 0.001)
        diffSame.recycle()
        bSame.recycle()

        val bAltered = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        for (y in 10 until 20) {
            for (x in 10 until 20) {
                bAltered.setPixel(x, y, Color.BLACK) // 10x10 = 100 of 1600 pixels = 6.25%
            }
        }

        val (diffAltered, pctAltered) = MyersDiff.computePixelDiffBitmap(a, bAltered, threshold = 24)
        assertEquals(6.25, pctAltered, 0.05)

        diffAltered.recycle()
        bAltered.recycle()
        a.recycle()
    }

    @Test
    fun ocrHasDarkInkStrokes_skipsBlankPageAndDetectsInk() {
        val blank = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        assertFalse(DocumentOcrEngine.hasDarkInkStrokes(blank))
        blank.recycle()

        val inked = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        for (y in 10 until 30) {
            for (x in 10 until 50) {
                inked.setPixel(x, y, Color.BLACK)
            }
        }
        assertTrue(DocumentOcrEngine.hasDarkInkStrokes(inked))
        inked.recycle()
    }

    @Test
    fun themeManager_colorSchemeFor_returnsCachedSingletonsWithSemanticTokens() {
        AppThemeStyle.entries.forEach { style ->
            val first = ThemeManager.colorSchemeFor(style)
            val second = ThemeManager.colorSchemeFor(style)
            assertSame("ColorScheme for $style must be cached singleton", first, second)
            assertTrue(first.primary != first.background)
            assertTrue(first.onBackground != first.background)
            assertTrue(first.error.alpha == 1f)
            assertTrue(first.surfaceContainer.alpha == 1f)
        }
    }
}
