package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

/**
 * Deterministic Myers Shortest-Edit-Script line diff + pixel difference bitmap utility.
 * 100% offline, zero AI/ML.
 */
object MyersDiff {

    enum class OpType { EQUAL, DELETE, INSERT }

    data class DiffLine(
        val type: OpType,
        val text: String,
        val lineNumberA: Int? = null,
        val lineNumberB: Int? = null
    )

    data class DiffSummary(
        val lines: List<DiffLine>,
        val equalCount: Int,
        val removedCount: Int,
        val addedCount: Int,
        val changePositions: List<Int>
    )

    fun computeLineDiff(a: List<String>, b: List<String>): DiffSummary {
        val n = a.size
        val m = b.size
        if (n == 0 && m == 0) {
            return DiffSummary(emptyList(), 0, 0, 0, emptyList())
        }
        if (n == 0) {
            val added = b.mapIndexed { idx, s -> DiffLine(OpType.INSERT, s, null, idx + 1) }
            return DiffSummary(added, 0, 0, m, added.indices.toList())
        }
        if (m == 0) {
            val removed = a.mapIndexed { idx, s -> DiffLine(OpType.DELETE, s, idx + 1, null) }
            return DiffSummary(removed, 0, n, 0, removed.indices.toList())
        }

        // Guard memory on exceptionally large documents
        val maxSize = 2500
        val leftFull = if (n > maxSize) a.take(maxSize) else a
        val rightFull = if (m > maxSize) b.take(maxSize) else b
        val fullLn = leftFull.size
        val fullRm = rightFull.size

        // Fast O(N+M) common prefix & suffix trimming shrinks Myers work dramatically
        // on identical or lightly edited documents (often 100x-1000x faster & zero trace RAM).
        var prefix = 0
        val minLen = minOf(fullLn, fullRm)
        while (prefix < minLen && leftFull[prefix] == rightFull[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (minLen - prefix) &&
            leftFull[fullLn - 1 - suffix] == rightFull[fullRm - 1 - suffix]
        ) {
            suffix++
        }

        val ln = fullLn - prefix - suffix
        val rm = fullRm - prefix - suffix

        val middleOps: List<DiffLine> = when {
            ln == 0 && rm == 0 -> emptyList()
            ln == 0 -> List(rm) { idx ->
                DiffLine(OpType.INSERT, rightFull[prefix + idx], null, prefix + idx + 1)
            }
            rm == 0 -> List(ln) { idx ->
                DiffLine(OpType.DELETE, leftFull[prefix + idx], prefix + idx + 1, null)
            }
            else -> runMyersMiddle(leftFull, rightFull, prefix, ln, rm)
        }

        val totalLines = prefix + middleOps.size + suffix
        val result = ArrayList<DiffLine>(totalLines)
        val changeIndices = ArrayList<Int>(middleOps.size)
        var eq = 0
        var rem = 0
        var add = 0

        for (i in 0 until prefix) {
            result.add(DiffLine(OpType.EQUAL, leftFull[i], i + 1, i + 1))
            eq++
        }
        for (line in middleOps) {
            val idx = result.size
            result.add(line)
            when (line.type) {
                OpType.EQUAL -> eq++
                OpType.DELETE -> {
                    rem++
                    changeIndices.add(idx)
                }
                OpType.INSERT -> {
                    add++
                    changeIndices.add(idx)
                }
            }
        }
        for (i in 0 until suffix) {
            val aIdx = fullLn - suffix + i
            val bIdx = fullRm - suffix + i
            result.add(DiffLine(OpType.EQUAL, leftFull[aIdx], aIdx + 1, bIdx + 1))
            eq++
        }

        return DiffSummary(
            lines = result,
            equalCount = eq,
            removedCount = rem,
            addedCount = add,
            changePositions = changeIndices
        )
    }

    /**
     * Compact-slice Myers O((N+M)*D) shortest-edit-script on the trimmed middle span.
     * Stores only the active [-d..d] diagonal slice (2*d + 1 ints) per trace step instead
     * of copying the full 2*(N+M)+1 buffer, reducing peak memory from O(D*(N+M)) (~200 MB)
     * to O(D^2) and capping trace depth safely against OOM on completely unrelated PDFs.
     */
    private fun runMyersMiddle(
        leftFull: List<String>,
        rightFull: List<String>,
        prefix: Int,
        ln: Int,
        rm: Int
    ): List<DiffLine> {
        val maxD = ln + rm
        val dCap = minOf(maxD, 850) // ~5.7 MB absolute worst-case trace ceiling
        val offset = maxD
        val v = IntArray(2 * maxD + 1)
        val trace = ArrayList<IntArray>(minOf(dCap + 1, 64))
        var solved = false

        outer@ for (d in 0..dCap) {
            // Snapshot only indices [offset - d .. offset + d] actually read during backtracking
            val sliceStart = offset - d
            trace.add(v.copyOfRange(sliceStart, offset + d + 1))
            for (k in -d..d step 2) {
                var x = if (k == -d || (k != d && v[k - 1 + offset] < v[k + 1 + offset])) {
                    v[k + 1 + offset]
                } else {
                    v[k - 1 + offset] + 1
                }
                var y = x - k
                while (x < ln && y < rm && leftFull[prefix + x] == rightFull[prefix + y]) {
                    x++
                    y++
                }
                v[k + offset] = x
                if (x >= ln && y >= rm) {
                    solved = true
                    break@outer
                }
            }
        }

        if (!solved) {
            // Completely diverged large document: deterministic O(ln+rm) fallback without OOM
            val fallback = ArrayList<DiffLine>(ln + rm)
            for (i in 0 until ln) {
                fallback.add(DiffLine(OpType.DELETE, leftFull[prefix + i], prefix + i + 1, null))
            }
            for (j in 0 until rm) {
                fallback.add(DiffLine(OpType.INSERT, rightFull[prefix + j], null, prefix + j + 1))
            }
            return fallback
        }

        val opsReversed = ArrayList<DiffLine>(ln + rm)
        var x = ln
        var y = rm
        for (d in trace.size - 1 downTo 0) {
            val vPrev = trace[d] // indexed by (diag + d)
            val k = x - y
            val prevK = if (k == -d || (k != d && vPrev[k - 1 + d] < vPrev[k + 1 + d])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = if (prevK in -d..d) vPrev[prevK + d] else 0
            val prevY = prevX - prevK

            while (x > prevX && y > prevY) {
                x--
                y--
                opsReversed.add(DiffLine(OpType.EQUAL, leftFull[prefix + x], prefix + x + 1, prefix + y + 1))
            }

            if (d > 0) {
                if (x == prevX) {
                    y--
                    opsReversed.add(DiffLine(OpType.INSERT, rightFull[prefix + y], null, prefix + y + 1))
                } else {
                    x--
                    opsReversed.add(DiffLine(OpType.DELETE, leftFull[prefix + x], prefix + x + 1, null))
                }
            }
        }
        opsReversed.reverse()
        return opsReversed
    }

    data class PageDiffStat(
        val pageIndex: Int,
        val removedCount: Int,
        val addedCount: Int,
        val equalCount: Int
    ) {
        val hasChanges: Boolean get() = removedCount > 0 || addedCount > 0
        val totalChanges: Int get() = removedCount + addedCount
    }

    fun computePerPageSummary(
        pagesA: List<List<String>>,
        pagesB: List<List<String>>
    ): List<PageDiffStat> {
        val maxPages = maxOf(pagesA.size, pagesB.size)
        if (maxPages == 0) return emptyList()
        return (0 until maxPages).map { pageIdx ->
            val a = pagesA.getOrNull(pageIdx).orEmpty()
            val b = pagesB.getOrNull(pageIdx).orEmpty()
            val summary = computeLineDiff(a, b)
            PageDiffStat(
                pageIndex = pageIdx,
                removedCount = summary.removedCount,
                addedCount = summary.addedCount,
                equalCount = summary.equalCount
            )
        }
    }

    /**
     * Generates a visual pixel-difference overlay bitmap highlighting altered pixels in magenta
     * while rendering unchanged regions as dimmed grayscale. Returns (diffBitmap, percentPixelsChanged).
     */
    fun computePixelDiffBitmap(
        bitmapA: Bitmap,
        bitmapB: Bitmap,
        threshold: Int = 24
    ): Pair<Bitmap, Double> {
        val rawW = maxOf(bitmapA.width, bitmapB.width).coerceAtLeast(1)
        val rawH = maxOf(bitmapA.height, bitmapB.height).coerceAtLeast(1)
        val maxDim = 1024
        val downscale = if (rawW > maxDim || rawH > maxDim) {
            minOf(maxDim.toFloat() / rawW, maxDim.toFloat() / rawH)
        } else {
            1f
        }
        val targetW = (rawW * downscale).toInt().coerceAtLeast(1)
        val targetH = (rawH * downscale).toInt().coerceAtLeast(1)
        val scaledA = if (bitmapA.width == targetW && bitmapA.height == targetH) bitmapA
        else Bitmap.createScaledBitmap(bitmapA, targetW, targetH, true)
        val scaledB = if (bitmapB.width == targetW && bitmapB.height == targetH) bitmapB
        else Bitmap.createScaledBitmap(bitmapB, targetW, targetH, true)

        val total = targetW * targetH
        // Reuse pixelsA as the output array to save 33% RAM (~4 MB at 1024x1024)
        val pixelsA = IntArray(total)
        val pixelsB = IntArray(total)
        try {
            scaledA.getPixels(pixelsA, 0, targetW, 0, 0, targetW, targetH)
            scaledB.getPixels(pixelsB, 0, targetW, 0, 0, targetW, targetH)
        } finally {
            if (scaledA !== bitmapA) scaledA.recycle()
            if (scaledB !== bitmapB) scaledB.recycle()
        }

        var changedCount = 0
        val clampedThreshold = threshold.coerceIn(4, 120)
        val magentaHighlight = Color.rgb(236, 72, 153)
        val opaqueMask = -0x1000000
        for (i in 0 until total) {
            val pa = pixelsA[i]
            val pb = pixelsB[i]
            // Fast path: identical white paper pixels (~90%+ of typical PDF pages)
            if (pa == -1 && pb == -1) continue
            val rb = (pb ushr 16) and 0xFF
            val gb = (pb ushr 8) and 0xFF
            val bb = pb and 0xFF
            if (pa != pb) {
                val dr = abs(((pa ushr 16) and 0xFF) - rb)
                val dg = abs(((pa ushr 8) and 0xFF) - gb)
                val db = abs((pa and 0xFF) - bb)
                if (dr > clampedThreshold || dg > clampedThreshold || db > clampedThreshold) {
                    changedCount++
                    pixelsA[i] = magentaHighlight
                    continue
                }
            }
            val luma = (rb * 77 + gb * 150 + bb * 29) ushr 8
            val muted = 255 - ((255 - luma) / 3)
            pixelsA[i] = opaqueMask or (muted shl 16) or (muted shl 8) or muted
        }

        val outBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        outBitmap.setPixels(pixelsA, 0, targetW, 0, 0, targetW, targetH)
        val percent = (changedCount * 100.0) / total.coerceAtLeast(1)
        return outBitmap to percent
    }

    fun generateComparisonReport(
        nameA: String,
        nameB: String,
        pageCountA: Int,
        pageCountB: Int,
        summary: DiffSummary,
        pixelDiffPercent: Double?,
        perPageStats: List<PageDiffStat> = emptyList()
    ): String {
        val sb = StringBuilder()
        sb.appendLine("# PDF (AIO) Local Document Comparison Report")
        sb.appendLine()
        sb.appendLine("- **Document A (Original):** $nameA ($pageCountA pages)")
        sb.appendLine("- **Document B (Revised):** $nameB ($pageCountB pages)")
        if (pageCountA != pageCountB) {
            val delta = pageCountB - pageCountA
            sb.appendLine("- **Page Count Change:** ${if (delta > 0) "+$delta added" else "$delta removed"}")
        } else {
            sb.appendLine("- **Page Count:** Identical ($pageCountA pages)")
        }
        pixelDiffPercent?.let {
            sb.appendLine("- **Active Page Pixel Variance:** ${"%.2f".format(it)}%")
        }
        sb.appendLine("- **Text Summary:** ${summary.removedCount} removed lines, ${summary.addedCount} added lines, ${summary.equalCount} unchanged lines")
        if (perPageStats.isNotEmpty()) {
            val changedPages = perPageStats.filter { it.hasChanges }
            sb.appendLine("- **Changed Pages:** ${changedPages.size} of ${perPageStats.size}")
            for (stat in changedPages) {
                sb.appendLine("  - Page ${stat.pageIndex + 1}: -${stat.removedCount} / +${stat.addedCount}")
            }
        }
        sb.appendLine()
        sb.appendLine("## Line-by-Line Myers Diff")
        sb.appendLine()
        for (line in summary.lines) {
            when (line.type) {
                OpType.DELETE -> sb.appendLine("- ${line.text}")
                OpType.INSERT -> sb.appendLine("+ ${line.text}")
                OpType.EQUAL -> sb.appendLine("  ${line.text}")
            }
        }
        return sb.toString()
    }

    private fun sanitizeWinAnsi(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\r', '\n' -> sb.append(' ')
                '\t' -> sb.append("  ")
                '\u2013', '\u2014' -> sb.append('-')
                '\u2018', '\u2019' -> sb.append('\'')
                '\u201C', '\u201D' -> sb.append('"')
                '\u2022' -> sb.append('*')
                '\u2026' -> sb.append("...")
                in '\u0020'..'\u007E' -> sb.append(ch)
                in '\u00A0'..'\u00FF' -> sb.append(ch)
                else -> sb.append('?')
            }
        }
        return sb.toString()
    }

    fun generateComparisonPdfReport(
        outputFile: java.io.File,
        nameA: String,
        nameB: String,
        pageCountA: Int,
        pageCountB: Int,
        perPageStats: List<PageDiffStat>,
        summary: DiffSummary,
        pixelDiffPercent: Double?
    ): Result<java.io.File> = runCatching {
        outputFile.parentFile?.mkdirs()
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            val pageW = com.tom_roush.pdfbox.pdmodel.common.PDRectangle.A4.width
            val pageH = com.tom_roush.pdfbox.pdmodel.common.PDRectangle.A4.height
            val margin = 40f
            val lineHeight = 13.5f
            val maxChars = 84

            val titleFont = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA_BOLD
            val bodyFont = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA
            val monoFont = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.COURIER
            val monoBold = com.tom_roush.pdfbox.pdmodel.font.PDType1Font.COURIER_BOLD

            var page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle.A4)
            doc.addPage(page)
            var cs = com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page)
            var y = pageH - margin

            fun ensureSpace(required: Float = lineHeight) {
                if (y - required < margin) {
                    cs.close()
                    page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle.A4)
                    doc.addPage(page)
                    cs = com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page)
                    y = pageH - margin
                }
            }

            fun drawLine(
                text: String,
                font: com.tom_roush.pdfbox.pdmodel.font.PDFont,
                size: Float,
                r: Int,
                g: Int,
                b: Int,
                advance: Float = lineHeight
            ) {
                ensureSpace(advance)
                cs.beginText()
                cs.setFont(font, size)
                cs.setNonStrokingColor(r / 255f, g / 255f, b / 255f)
                cs.newLineAtOffset(margin, y)
                cs.showText(sanitizeWinAnsi(text))
                cs.endText()
                y -= advance
            }

            try {
                drawLine("PDF (AIO) Offline Comparison Report", titleFont, 15f, 15, 23, 42, 22f)
                drawLine("Document A: $nameA ($pageCountA pages)", bodyFont, 10f, 51, 65, 85, 14f)
                drawLine("Document B: $nameB ($pageCountB pages)", bodyFont, 10f, 51, 65, 85, 14f)
                val pixelNote = pixelDiffPercent?.let { " | Pixel Delta: ${"%.2f".format(it)}%" }.orEmpty()
                drawLine(
                    "Diff Totals: -${summary.removedCount} removed, +${summary.addedCount} added, ${summary.equalCount} unchanged$pixelNote",
                    bodyFont,
                    10f,
                    51,
                    65,
                    85,
                    18f
                )

                val changedPages = perPageStats.filter { it.hasChanges }
                if (changedPages.isNotEmpty()) {
                    drawLine("Changed Pages (${changedPages.size}):", titleFont, 11.5f, 15, 23, 42, 16f)
                    for (stat in changedPages.take(24)) {
                        drawLine(
                            "  Page ${stat.pageIndex + 1}: -${stat.removedCount} / +${stat.addedCount}",
                            bodyFont,
                            9.5f,
                            51,
                            65,
                            85,
                            13f
                        )
                    }
                    y -= 6f
                }

                drawLine("Unified Myers Line Diff:", titleFont, 11.5f, 15, 23, 42, 16f)
                for (line in summary.lines.take(800)) {
                    val (prefix, font, rgb) = when (line.type) {
                        OpType.DELETE -> Triple("- ", monoBold, Triple(185, 28, 28))
                        OpType.INSERT -> Triple("+ ", monoBold, Triple(5, 122, 85))
                        OpType.EQUAL -> Triple("  ", monoFont, Triple(30, 41, 59))
                    }
                    val full = prefix + line.text
                    val chunks = if (full.length <= maxChars) listOf(full) else full.chunked(maxChars)
                    for (chunk in chunks) {
                        drawLine(chunk, font, 9f, rgb.first, rgb.second, rgb.third, lineHeight)
                    }
                }
            } finally {
                cs.close()
            }

            val tmpFile = java.io.File(outputFile.parentFile, "${outputFile.name}.tmp")
            doc.save(tmpFile)
            if (outputFile.exists()) outputFile.delete()
            if (!tmpFile.renameTo(outputFile)) {
                tmpFile.copyTo(outputFile, overwrite = true)
                tmpFile.delete()
            }
            outputFile
        }
    }
}
