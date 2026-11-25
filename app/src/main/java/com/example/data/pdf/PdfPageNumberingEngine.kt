package com.example.data.pdf

import android.content.Context
import android.util.Log
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lossless Vector Page Numbering Engine (Feature 26).
 * Preserves vector text, hyperlinks, AcroForms, and page dimensions using PDFBox append streams,
 * accounting for mixed page sizes, cropBoxes, and 0/90/180/270 rotations.
 */
object PdfPageNumberingEngine {

    private const val TAG = "PdfPageNumberingEngine"

    enum class Zone { HEADER, FOOTER }
    enum class HorizontalAlign { LEFT, CENTER, RIGHT }
    enum class NumberFormat(val sample: String, val label: String) {
        ARABIC("1, 2, 3", "Arabic (1, 2, 3)"),
        ROMAN_UPPER("I, II, III", "Roman Upper (I, II, III)"),
        ROMAN_LOWER("i, ii, iii", "Roman Lower (i, ii, iii)"),
        ALPHA_UPPER("A, B, C", "Letters Upper (A, B, C)"),
        ALPHA_LOWER("a, b, c", "Letters Lower (a, b, c)")
    }

    data class PageNumberingOptions(
        val zone: Zone = Zone.FOOTER,
        val alignment: HorizontalAlign = HorizontalAlign.CENTER,
        val format: NumberFormat = NumberFormat.ARABIC,
        val startNumber: Int = 1,
        val prefix: String = "",
        val suffix: String = "",
        val pageRangeSpec: String = "",
        val skipFirstPage: Boolean = false,
        val fontSizePt: Float = 11f,
        val marginPt: Float = 24f,
        val colorHex: Long = 0xFF334155L,
        val opacity: Float = 0.90f
    )

    fun formatPageNumber(
        logicalNumber: Int,
        format: NumberFormat,
        prefix: String = "",
        suffix: String = ""
    ): String {
        val safeNum = logicalNumber.coerceAtLeast(1)
        val core = when (format) {
            NumberFormat.ARABIC -> safeNum.toString()
            NumberFormat.ROMAN_UPPER -> toRoman(safeNum)
            NumberFormat.ROMAN_LOWER -> toRoman(safeNum).lowercase()
            NumberFormat.ALPHA_UPPER -> toAlpha(safeNum)
            NumberFormat.ALPHA_LOWER -> toAlpha(safeNum).lowercase()
        }
        return "$prefix$core$suffix"
    }

    suspend fun stampPageNumbers(
        context: Context,
        sourceFile: File,
        outputFile: File,
        options: PageNumberingOptions
    ): Boolean = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return@withContext false
        PdfBoxInitializer.ensureInitialized(context)

        val tempFile = File(outputFile.parentFile ?: context.cacheDir, ".pgnum_vec_${System.currentTimeMillis()}.pdf")
        try {
            PDDocument.load(sourceFile).use { doc ->
                if (doc.isEncrypted || doc.numberOfPages <= 0) return@withContext false

                val parsedPages = PdfPageRangeParser.parseIndices(options.pageRangeSpec, doc.numberOfPages)
                val targetPages = if (options.skipFirstPage) parsedPages - 0 else parsedPages
                if (targetPages.isEmpty()) return@withContext false

                val sortedTargets = targetPages.sorted()
                val font = PDType1Font.HELVETICA
                val fontSize = options.fontSizePt.coerceIn(7f, 28f)
                val (r, g, b) = PdfBoxVectorEngine.colorHexToRgbInts(options.colorHex)
                val extGState = PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = options.opacity.coerceIn(0.15f, 1.0f)
                }

                sortedTargets.forEachIndexed { seqOffset, pageIdx ->
                    val page = doc.getPage(pageIdx)
                    val cropBox = page.cropBox ?: page.mediaBox
                    val pageRot = ((page.rotation % 360) + 360) % 360
                    val visualW = if (pageRot == 90 || pageRot == 270) cropBox.height else cropBox.width
                    val visualH = if (pageRot == 90 || pageRot == 270) cropBox.width else cropBox.height

                    val logicalNum = options.startNumber.coerceAtLeast(1) + seqOffset
                    val label = PdfBoxVectorEngine.sanitizePdfText(
                        formatPageNumber(logicalNum, options.format, options.prefix, options.suffix)
                    )
                    val textW = (font.getStringWidth(label) / 1000f) * fontSize

                    val marginRatioX = (options.marginPt / visualW.coerceAtLeast(1f)).coerceIn(0.02f, 0.25f)
                    val marginRatioY = (options.marginPt / visualH.coerceAtLeast(1f)).coerceIn(0.02f, 0.25f)

                    val anchorNormX = when (options.alignment) {
                        HorizontalAlign.LEFT -> marginRatioX
                        HorizontalAlign.CENTER -> 0.5f
                        HorizontalAlign.RIGHT -> (1f - marginRatioX)
                    }
                    val anchorNormY = when (options.zone) {
                        Zone.HEADER -> marginRatioY
                        Zone.FOOTER -> 1f - marginRatioY
                    }

                    val (px, py) = PdfBoxVectorEngine.normalizedToPdfPoint(anchorNormX, anchorNormY, cropBox, pageRot)
                    val baseRotRad = when (pageRot) {
                        90 -> Math.toRadians(90.0)
                        180 -> Math.toRadians(180.0)
                        270 -> Math.toRadians(-90.0)
                        else -> 0.0
                    }

                    val localXShift = when (options.alignment) {
                        HorizontalAlign.LEFT -> 0f
                        HorizontalAlign.CENTER -> -textW / 2f
                        HorizontalAlign.RIGHT -> -textW
                    }
                    val localYShift = when (options.zone) {
                        Zone.HEADER -> -fontSize * 0.85f
                        Zone.FOOTER -> fontSize * 0.25f
                    }

                    PDPageContentStream(
                        doc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true
                    ).use { cs ->
                        cs.saveGraphicsState()
                        cs.setGraphicsStateParameters(extGState)
                        cs.setNonStrokingColor(r, g, b)
                        cs.beginText()
                        cs.setFont(font, fontSize)
                        cs.setTextMatrix(Matrix.getRotateInstance(baseRotRad, px, py))
                        cs.newLineAtOffset(localXShift, localYShift)
                        cs.showText(label)
                        cs.endText()
                        cs.restoreGraphicsState()
                    }
                }

                doc.save(tempFile)
            }
            PdfBoxVectorEngine.commitTempFileAtomically(tempFile, outputFile)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "Vector page numbering failed", t)
            tempFile.delete()
            false
        }
    }

    private fun toRoman(number: Int): String {
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val numerals = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var n = number.coerceIn(1, 3999)
        val sb = StringBuilder()
        for (i in values.indices) {
            while (n >= values[i]) {
                sb.append(numerals[i])
                n -= values[i]
            }
        }
        return sb.toString()
    }

    private fun toAlpha(number: Int): String {
        var n = number.coerceAtLeast(1)
        val sb = StringBuilder()
        while (n > 0) {
            n--
            sb.append(('A'.code + (n % 26)).toChar())
            n /= 26
        }
        return sb.reverse().toString()
    }
}
