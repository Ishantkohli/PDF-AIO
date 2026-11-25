package com.example.data.pdf

import android.content.Context
import android.util.Log
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Layout-aware Android PDFBox (`com.tom-roush:pdfbox-android`) document extractor.
 *
 * Reconstructs logical reading order, headings, paragraph spacing, RTL runs, and aligned
 * tabular grids (`<w:tbl>`) using glyph coordinates (`TextPosition`) while explicitly triaging
 * encrypted / password-protected or corrupt PDFs without falsely triggering OCR.
 */
object PdfLayoutDocxExtractor {

    private const val TAG = "PdfLayoutDocxExtractor"

    sealed interface StructuredBlock {
        data class Paragraph(
            val text: String,
            val isHeading: Boolean = false,
            val isRtl: Boolean = false
        ) : StructuredBlock

        data class Table(
            val rows: List<List<String>>,
            val isRtl: Boolean = false
        ) : StructuredBlock
    }

    data class ExtractedPdfPageLayout(
        val pageNumber: Int,
        val blocks: List<StructuredBlock>,
        val hasVectorCharacters: Boolean
    )

    sealed interface ExtractionOutcome {
        data class Success(val pages: List<ExtractedPdfPageLayout>) : ExtractionOutcome
        data class PasswordProtected(val message: String) : ExtractionOutcome
        data class CorruptOrUnreadable(val message: String) : ExtractionOutcome
    }

    private data class WordFragment(
        val x: Float,
        val endX: Float,
        val y: Float,
        val fontSize: Float,
        val text: String
    )

    private data class VisualRow(
        val y: Float,
        val fontSize: Float,
        val fragments: List<WordFragment>
    ) {
        val leftX: Float get() = fragments.minOfOrNull { it.x } ?: 0f
        val fullText: String get() = fragments.joinToString(" ") { it.text }.trim()
    }

    fun extractStructuredDocument(context: Context, pdfFile: File): ExtractionOutcome {
        if (!pdfFile.exists() || pdfFile.length() == 0L) {
            return ExtractionOutcome.CorruptOrUnreadable("PDF file is missing or empty.")
        }

        PdfBoxInitializer.ensureInitialized(context)

        var document: PDDocument? = null
        try {
            document = try {
                PDDocument.load(pdfFile)
            } catch (_: InvalidPasswordException) {
                // Attempt empty user password automatically (standard owner-restricted PDFs)
                PDDocument.load(pdfFile, "")
            }

            if (document.isEncrypted) {
                runCatching { document.setAllSecurityToBeRemoved(true) }
            }

            val totalPages = document.numberOfPages
            if (totalPages <= 0) {
                return ExtractionOutcome.CorruptOrUnreadable("PDF contains zero pages.")
            }

            val pages = mutableListOf<ExtractedPdfPageLayout>()
            for (pageIdx in 0 until totalPages) {
                val stripper = CoordinateCaptureStripper().apply {
                    sortByPosition = true
                    startPage = pageIdx + 1
                    endPage = pageIdx + 1
                }
                val rawText = stripper.getText(document)
                val rows = buildVisualRows(stripper.capturedPositions)
                val hasChars = stripper.capturedPositions.isNotEmpty()

                val blocks = if (rows.isNotEmpty()) {
                    reconstructBlocksFromRows(rows)
                } else if (isCleanReadableText(rawText)) {
                    rawText.replace("\r\n", "\n")
                        .split(Regex("\n{2,}"))
                        .map { it.trim() }
                        .filter { it.isNotBlank() && isCleanReadableText(it) }
                        .map { para ->
                            StructuredBlock.Paragraph(
                                text = para,
                                isHeading = false,
                                isRtl = containsRtlScript(para)
                            )
                        }
                } else {
                    emptyList()
                }

                pages.add(
                    ExtractedPdfPageLayout(
                        pageNumber = pageIdx + 1,
                        blocks = blocks,
                        hasVectorCharacters = hasChars
                    )
                )
            }

            return ExtractionOutcome.Success(pages)
        } catch (pw: InvalidPasswordException) {
            Log.w(TAG, "Password-protected PDF rejected for DOCX conversion", pw)
            return ExtractionOutcome.PasswordProtected(
                "This PDF is password-protected. Unlock or decrypt the PDF before converting to Word."
            )
        } catch (t: Throwable) {
            val msg = t.message.orEmpty()
            if (msg.contains("password", ignoreCase = true) || msg.contains("encrypted", ignoreCase = true)) {
                return ExtractionOutcome.PasswordProtected(
                    "This PDF is password-protected. Unlock it before converting to Word."
                )
            }
            Log.e(TAG, "PDFBox extraction failed", t)
            return ExtractionOutcome.CorruptOrUnreadable(
                "Unable to parse PDF stream: ${t.localizedMessage ?: "Malformed file structure"}"
            )
        } finally {
            try {
                document?.close()
            } catch (_: Exception) {}
        }
    }

    private class CoordinateCaptureStripper : PDFTextStripper() {
        val capturedPositions = ArrayList<TextPosition>()

        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
            if (!textPositions.isNullOrEmpty()) {
                capturedPositions.addAll(textPositions)
            }
            super.writeString(text, textPositions)
        }
    }

    private fun buildVisualRows(positions: List<TextPosition>): List<VisualRow> {
        if (positions.isEmpty()) return emptyList()

        // Sort positions top-to-bottom, left-to-right with baseline tolerance
        val cleanPos = positions.filter { !it.unicode.isNullOrEmpty() && !it.unicode.all { ch -> ch.isISOControl() } }
        if (cleanPos.isEmpty()) return emptyList()

        val sorted = cleanPos.sortedBy { it.yDirAdj }
        val rawLineGroups = mutableListOf<MutableList<TextPosition>>()
        for (tp in sorted) {
            val prevGroup = rawLineGroups.lastOrNull()
            if (prevGroup == null) {
                rawLineGroups.add(mutableListOf(tp))
            } else {
                val refY = prevGroup.first().yDirAdj
                val tol = max(3.0f, prevGroup.first().fontSizeInPt * 0.45f)
                if (abs(tp.yDirAdj - refY) <= tol) {
                    prevGroup.add(tp)
                } else {
                    rawLineGroups.add(mutableListOf(tp))
                }
            }
        }

        val visualRows = mutableListOf<VisualRow>()
        for (group in rawLineGroups) {
            val rowOrdered = group.sortedBy { it.xDirAdj }
            val fragments = mutableListOf<WordFragment>()
            val curText = StringBuilder()
            var startX = 0f
            var lastEndX = 0f
            var maxFontPt = 11f
            var avgY = 0f
            var charCount = 0

            fun flushFragment() {
                val str = PdfTextExtractor.sanitizeExtractedLine(curText.toString()).trim()
                if (str.isNotEmpty() && isCleanReadableText(str)) {
                    fragments.add(
                        WordFragment(
                            x = startX,
                            endX = lastEndX,
                            y = avgY / charCount.coerceAtLeast(1),
                            fontSize = maxFontPt,
                            text = str
                        )
                    )
                }
                curText.setLength(0)
                charCount = 0
                maxFontPt = 11f
                avgY = 0f
            }

            for (tp in rowOrdered) {
                val glyph = tp.unicode ?: continue
                if (glyph.isBlank()) {
                    if (curText.isNotEmpty() && curText.last() != ' ') curText.append(' ')
                    continue
                }
                val x = tp.xDirAdj
                val w = max(tp.widthDirAdj, tp.fontSizeInPt * 0.4f)
                val gapThreshold = max(14f, tp.fontSizeInPt * 1.45f)
                val wordSpaceThreshold = max(2.2f, tp.fontSizeInPt * 0.25f)

                if (curText.isEmpty()) {
                    startX = x
                } else if (x - lastEndX > gapThreshold) {
                    // Wide horizontal gap -> separate visual cell / column fragment
                    flushFragment()
                    startX = x
                } else if (x - lastEndX > wordSpaceThreshold && curText.lastOrNull() != ' ') {
                    curText.append(' ')
                }

                curText.append(glyph)
                lastEndX = x + w
                maxFontPt = max(maxFontPt, tp.fontSizeInPt)
                avgY += tp.yDirAdj
                charCount++
            }
            flushFragment()

            if (fragments.isNotEmpty()) {
                visualRows.add(
                    VisualRow(
                        y = fragments.map { it.y }.average().toFloat(),
                        fontSize = fragments.maxOf { it.fontSize },
                        fragments = fragments
                    )
                )
            }
        }
        return visualRows.sortedBy { it.y }
    }

    private fun reconstructBlocksFromRows(rows: List<VisualRow>): List<StructuredBlock> {
        if (rows.isEmpty()) return emptyList()
        val fontSizes = rows.map { it.fontSize }.sorted()
        val medianFontPt = fontSizes[fontSizes.size / 2].coerceIn(8f, 24f)

        val blocks = mutableListOf<StructuredBlock>()
        var idx = 0
        while (idx < rows.size) {
            // Detect aligned multi-column tables (>= 2 consecutive rows with >= 2 separated column fragments)
            val row = rows[idx]
            if (row.fragments.size >= 2) {
                val tableRows = mutableListOf(row)
                var j = idx + 1
                while (j < rows.size && rows[j].fragments.size >= 2) {
                    val prevY = tableRows.last().y
                    val gapY = rows[j].y - prevY
                    if (gapY > medianFontPt * 3.2f) break
                    if (columnsAlign(row, rows[j])) {
                        tableRows.add(rows[j])
                        j++
                    } else {
                        break
                    }
                }
                if (tableRows.size >= 2) {
                    val maxCols = tableRows.maxOf { it.fragments.size }.coerceIn(2, 8)
                    val normalizedRows = tableRows.map { r ->
                        val cells = r.fragments.map { it.text }.toMutableList()
                        while (cells.size < maxCols) cells.add("")
                        cells.take(maxCols)
                    }
                    val allText = normalizedRows.flatten().joinToString(" ")
                    blocks.add(StructuredBlock.Table(normalizedRows, isRtl = containsRtlScript(allText)))
                    idx = j
                    continue
                }
            }

            // Otherwise group consecutive wrapped lines into coherent paragraphs / headings
            val paraBuilder = StringBuilder(row.fullText)
            val isHeading = row.fontSize >= medianFontPt * 1.28f && row.fullText.length <= 120
            var prevRow = row
            var j = idx + 1
            while (j < rows.size) {
                val nextRow = rows[j]
                if (nextRow.fragments.size >= 2 && j + 1 < rows.size && rows[j + 1].fragments.size >= 2 && columnsAlign(nextRow, rows[j + 1])) {
                    break
                }
                val nextIsHeading = nextRow.fontSize >= medianFontPt * 1.28f
                if (isHeading != nextIsHeading) break

                val verticalGap = nextRow.y - prevRow.y
                val maxWrapGap = max(prevRow.fontSize, nextRow.fontSize) * 1.55f
                val startsWithBullet = startsWithListMarker(nextRow.fullText)
                val significantIndentShift = abs(nextRow.leftX - prevRow.leftX) > medianFontPt * 2.5f

                if (verticalGap > maxWrapGap || startsWithBullet || significantIndentShift) {
                    break
                }

                // Append wrapped line preserving hyphenation cleanup or space join
                if (paraBuilder.endsWith("-") && nextRow.fullText.firstOrNull()?.isLetter() == true) {
                    paraBuilder.deleteCharAt(paraBuilder.length - 1)
                    paraBuilder.append(nextRow.fullText)
                } else {
                    paraBuilder.append(' ').append(nextRow.fullText)
                }
                prevRow = nextRow
                j++
            }

            val finalText = paraBuilder.toString().trim()
            if (finalText.isNotBlank() && isCleanReadableText(finalText)) {
                blocks.add(
                    StructuredBlock.Paragraph(
                        text = finalText,
                        isHeading = isHeading,
                        isRtl = containsRtlScript(finalText)
                    )
                )
            }
            idx = j
        }
        return blocks
    }

    private fun columnsAlign(baseRow: VisualRow, candidate: VisualRow): Boolean {
        val anchorXs = baseRow.fragments.map { it.x }
        var aligned = 0
        for (frag in candidate.fragments) {
            if (anchorXs.any { anchor -> abs(frag.x - anchor) <= 28f }) {
                aligned++
            }
        }
        return aligned >= minOf(2, candidate.fragments.size)
    }

    private fun startsWithListMarker(line: String): Boolean {
        val t = line.trimStart()
        return t.startsWith("•") || t.startsWith("- ") || t.startsWith("* ") ||
            Regex("^\\d+[.)]\\s+.*").matches(t)
    }

    internal fun containsRtlScript(text: String): Boolean {
        return text.any { ch ->
            ch in '\u0600'..'\u06FF' ||
                ch in '\u0750'..'\u077F' ||
                ch in '\u08A0'..'\u08FF' ||
                ch in '\uFB50'..'\uFDFF' ||
                ch in '\uFE70'..'\uFEFF' ||
                ch in '\u0590'..'\u05FF'
        }
    }

    internal fun isCleanReadableText(text: String): Boolean {
        if (text.isBlank()) return false
        var printable = 0
        var broken = 0
        for (ch in text) {
            when {
                ch == '\uFFFD' || (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t') -> broken++
                !ch.isWhitespace() -> printable++
            }
        }
        if (printable == 0) return false
        return broken == 0 || (broken.toFloat() / (printable + broken).toFloat()) < 0.08f
    }
}
