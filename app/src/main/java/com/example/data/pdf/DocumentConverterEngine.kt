package com.example.data.pdf

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.Xml
import com.example.data.scan.DocumentOcrEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.*
import java.util.zip.*
import javax.xml.parsers.DocumentBuilderFactory

/**
 * High-performance Document Conversion Engine
 * Supports:
 * 1. PDF to Images (PNG / JPG with resolution & DPI options, batch ZIP export)
 * 2. Images (PNG, JPG, WebP, BMP, GIF) to PDF (custom margins, fit/fill, page size, compression)
 * 3. Word (.docx / .doc) to PDF (OpenXML parsing, paragraph formatting, headings, page layout)
 * 4. PDF to Word (.docx) (Decompressed stream + ToUnicode CMap extraction & rendered image fallback for scanned pages)
 * 5. PDF to TXT & TXT to PDF (Clean UTF-8 conversion)
 * 6. Watermark Application (custom text, opacity, angle, color, repeated diagonal tiling)
 */
object DocumentConverterEngine {

    private const val TAG = "DocumentConverter"

    data class WatermarkOptions(
        val text: String = "CONFIDENTIAL",
        val colorHex: Long = 0xFFDC2626,
        val opacity: Float = 0.25f,
        val rotationAngle: Float = 45f,
        val fontSizeSp: Float = 38f,
        val isTiledPattern: Boolean = false,
        val applyToAllPages: Boolean = true,
        val imagePath: String? = null,
        val imageScale: Float = 0.35f,
        val pageRangeSpec: String = "",
        val positionPreset: String = "CENTER"
    )

    enum class ImageFitMode {
        FIT_WITH_MARGINS,
        FULL_BLEED,
        CENTER_ORIGINAL
    }

    enum class PdfPageSize(val widthPoints: Int, val heightPoints: Int, val displayName: String) {
        A4(595, 842, "A4 (Standard)"),
        US_LETTER(612, 792, "US Letter"),
        AUTO(0, 0, "Auto (Match Image)")
    }

    // ==========================================
    // 1. PDF TO IMAGES
    // ==========================================

    suspend fun convertPdfToImages(
        context: Context,
        pdfFile: File,
        outputFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        dpiScale: Int = 2,
        pageIndices: List<Int>? = null
    ): List<File> = withContext(Dispatchers.IO) {
        val outputFiles = mutableListOf<File>()
        val stagingRoot = File(context.cacheDir, "share_staging").apply { if (!exists()) mkdirs() }
        val exportDir = File(stagingRoot, "pdf_images_${System.currentTimeMillis()}").apply { mkdirs() }
        val ext = if (outputFormat == Bitmap.CompressFormat.PNG) "png" else "jpg"

        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null

        try {
            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val totalPages = renderer.pageCount
            val pagesToRender = pageIndices ?: (0 until totalPages).toList()

            for (pageIdx in pagesToRender) {
                if (pageIdx < 0 || pageIdx >= totalPages) continue
                val page = renderer.openPage(pageIdx)
                val targetW: Int
                val targetH: Int
                val bitmap: Bitmap
                try {
                    val rawW = (page.width * dpiScale).coerceAtLeast(1)
                    val rawH = (page.height * dpiScale).coerceAtLeast(1)
                    val maxDim = 4096
                    val downscale = if (rawW > maxDim || rawH > maxDim) {
                        minOf(maxDim.toFloat() / rawW, maxDim.toFloat() / rawH)
                    } else 1f
                    targetW = (rawW * downscale).toInt().coerceAtLeast(1)
                    targetH = (rawH * downscale).toInt().coerceAtLeast(1)
                    bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                } finally {
                    try { page.close() } catch (_: Exception) {}
                }

                val outFile = File(exportDir, "${pdfFile.nameWithoutExtension}_page_${pageIdx + 1}.$ext")
                FileOutputStream(outFile).use { fos ->
                    val quality = if (outputFormat == Bitmap.CompressFormat.PNG) 100 else 92
                    bitmap.compress(outputFormat, quality, fos)
                }
                bitmap.recycle()
                outputFiles.add(outFile)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Error converting PDF to images", e)
        } finally {
            try { renderer?.close() } catch (ignored: Exception) {}
            try { pfd?.close() } catch (ignored: Exception) {}
            if (outputFiles.isEmpty()) {
                runCatching { exportDir.deleteRecursively() }
            }
        }
        outputFiles
    }

    suspend fun createZipFromFiles(files: List<File>, zipFile: File): Boolean = withContext(Dispatchers.IO) {
        try {
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                val buffer = ByteArray(8192)
                for (file in files) {
                    val entry = ZipEntry(file.name)
                    zos.putNextEntry(entry)
                    FileInputStream(file).use { fis ->
                        var len: Int
                        while (fis.read(buffer).also { len = it } > 0) {
                            zos.write(buffer, 0, len)
                        }
                    }
                    zos.closeEntry()
                }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create ZIP", e)
            false
        }
    }

    // ==========================================
    // 2. IMAGES (ALL FORMATS) TO PDF
    // ==========================================

    suspend fun convertImagesToPdfAdvanced(
        context: Context,
        imageUris: List<Uri>,
        outputFile: File,
        pageSize: PdfPageSize = PdfPageSize.A4,
        fitMode: ImageFitMode = ImageFitMode.FIT_WITH_MARGINS,
        compressionQuality: Int = 90
    ): Boolean = withContext(Dispatchers.IO) {
        val newDoc = PdfDocument()
        try {
            val safeQuality = compressionQuality.coerceIn(15, 100)
            val maxDim = when {
                safeQuality >= 85 -> 2048
                safeQuality >= 60 -> 1600
                else -> 1200
            }
            var pageNum = 0
            for (uri in imageUris) {
                val decoded = PdfExportEngine.decodeSampledRotatedBitmap(context, uri, maxDim) ?: continue
                val rawBitmap = if (safeQuality < 100) {
                    val baos = ByteArrayOutputStream()
                    decoded.compress(Bitmap.CompressFormat.JPEG, safeQuality, baos)
                    val compressed = BitmapFactory.decodeByteArray(baos.toByteArray(), 0, baos.size())
                    if (compressed != null) {
                        decoded.recycle()
                        compressed
                    } else {
                        decoded
                    }
                } else {
                    decoded
                }

                pageNum++
                val targetPageW = if (pageSize == PdfPageSize.AUTO) rawBitmap.width else pageSize.widthPoints
                val targetPageH = if (pageSize == PdfPageSize.AUTO) rawBitmap.height else pageSize.heightPoints

                val pageInfo = PdfDocument.PageInfo.Builder(targetPageW, targetPageH, pageNum).create()
                val page = newDoc.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                when (fitMode) {
                    ImageFitMode.FULL_BLEED -> {
                        val rect = RectF(0f, 0f, targetPageW.toFloat(), targetPageH.toFloat())
                        canvas.drawBitmap(rawBitmap, null, rect, null)
                    }
                    ImageFitMode.CENTER_ORIGINAL -> {
                        val left = (targetPageW - rawBitmap.width) / 2f
                        val top = (targetPageH - rawBitmap.height) / 2f
                        canvas.drawBitmap(rawBitmap, left, top, null)
                    }
                    ImageFitMode.FIT_WITH_MARGINS -> {
                        val margin = if (pageSize == PdfPageSize.AUTO) 0f else 36f
                        val availW = targetPageW - (margin * 2)
                        val availH = targetPageH - (margin * 2)

                        val scale = minOf(
                            availW / rawBitmap.width.coerceAtLeast(1),
                            availH / rawBitmap.height.coerceAtLeast(1)
                        )
                        val destW = rawBitmap.width * scale
                        val destH = rawBitmap.height * scale
                        val left = margin + (availW - destW) / 2f
                        val top = margin + (availH - destH) / 2f

                        val destRect = RectF(left, top, left + destW, top + destH)
                        canvas.drawBitmap(rawBitmap, null, destRect, null)
                    }
                }

                rawBitmap.recycle()
                newDoc.finishPage(page)
            }

            if (pageNum == 0) return@withContext false

            FileOutputStream(outputFile).use { fos ->
                newDoc.writeTo(fos)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error converting images to PDF", e)
            false
        } finally {
            try { newDoc.close() } catch (ignored: Exception) {}
        }
    }

    // ==========================================
    // 3. WORD (.DOCX / .DOC) TO PDF
    // ==========================================

    data class WordParagraph(
        val text: String,
        val isHeading: Boolean = false,
        val headingLevel: Int = 1,
        val isBold: Boolean = false,
        val isItalic: Boolean = false,
        val isBullet: Boolean = false
    )

    suspend fun convertWordToPdf(
        context: Context,
        wordUri: Uri,
        outputFile: File,
        docTitle: String = "Word Document"
    ): Boolean = withContext(Dispatchers.IO) {
        val tempWordFile = File(context.cacheDir, "temp_word_${System.currentTimeMillis()}.bin")
        try {
            val paragraphs = mutableListOf<WordParagraph>()
            val inputStream = context.contentResolver.openInputStream(wordUri) ?: return@withContext false

            inputStream.use { src ->
                FileOutputStream(tempWordFile).use { fos ->
                    src.copyTo(fos)
                }
            }

            val isDocx = try {
                ZipFile(tempWordFile).use { zip -> zip.getEntry("word/document.xml") != null }
            } catch (e: Exception) {
                false
            }

            if (isDocx) {
                paragraphs.addAll(parseDocxFile(tempWordFile))
            } else {
                paragraphs.addAll(parseLegacyDocFile(tempWordFile))
            }

            if (paragraphs.isEmpty()) {
                paragraphs.add(WordParagraph(text = docTitle, isHeading = true, headingLevel = 1))
                paragraphs.add(WordParagraph(text = "This document was converted from a Word processing file."))
            }

            renderParagraphsToPdf(paragraphs, outputFile, docTitle)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error converting Word to PDF", e)
            runCatching { if (outputFile.exists()) outputFile.delete() }
            false
        } finally {
            runCatching { if (tempWordFile.exists()) tempWordFile.delete() }
        }
    }

    private fun parseDocxFile(docxFile: File): List<WordParagraph> {
        val result = mutableListOf<WordParagraph>()
        try {
            ZipFile(docxFile).use { zip ->
                val entry = zip.getEntry("word/document.xml") ?: return emptyList()
                zip.getInputStream(entry).use { xmlStream ->
                    val parser = Xml.newPullParser()
                    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                    parser.setInput(xmlStream, "UTF-8")

                    var eventType = parser.eventType
                    var currentText = StringBuilder()
                    var isBold = false
                    var isItalic = false
                    var isHeading = false
                    var headingLevel = 1
                    var isBullet = false
                    var inParagraph = false

                    while (eventType != XmlPullParser.END_DOCUMENT) {
                        val localName = parser.name?.substringAfter(':') ?: ""
                        when (eventType) {
                            XmlPullParser.START_TAG -> {
                                when (localName) {
                                    "p" -> {
                                        inParagraph = true
                                        currentText = StringBuilder()
                                        isBold = false
                                        isItalic = false
                                        isHeading = false
                                        headingLevel = 1
                                        isBullet = false
                                    }
                                    "pStyle" -> {
                                        val styleVal = parser.getAttributeValue(null, "val")
                                            ?: parser.getAttributeValue("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                                            ?: ""
                                        if (styleVal.contains("Heading", ignoreCase = true) ||
                                            styleVal.contains("Title", ignoreCase = true)
                                        ) {
                                            isHeading = true
                                            headingLevel = styleVal.filter { it.isDigit() }.toIntOrNull() ?: 1
                                        }
                                    }
                                    "numPr" -> isBullet = true
                                    "b" -> isBold = true
                                    "i" -> isItalic = true
                                    "t" -> {
                                        if (inParagraph) {
                                            val text = parser.nextText()
                                            currentText.append(text)
                                        }
                                    }
                                    "tab" -> if (inParagraph) currentText.append("    ")
                                    "br", "cr" -> if (inParagraph) currentText.append("\n")
                                }
                            }
                            XmlPullParser.END_TAG -> {
                                if (localName == "p" && inParagraph) {
                                    inParagraph = false
                                    val paragraphText = currentText.toString().trim()
                                    if (paragraphText.isNotBlank()) {
                                        result.add(
                                            WordParagraph(
                                                text = paragraphText,
                                                isHeading = isHeading,
                                                headingLevel = headingLevel,
                                                isBold = isBold,
                                                isItalic = isItalic,
                                                isBullet = isBullet
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        eventType = parser.next()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing docx", e)
        }
        return result
    }

    private fun parseLegacyDocFile(docFile: File): List<WordParagraph> {
        val result = mutableListOf<WordParagraph>()
        try {
            val bytes = docFile.readBytes()
            val textBuilder = StringBuilder()
            var printableCount = 0

            for (b in bytes) {
                val c = b.toInt().toChar()
                if (c in ' '..'~' || c == '\n' || c == '\r' || c == '\t') {
                    textBuilder.append(c)
                    printableCount++
                } else if (textBuilder.length > 20 && printableCount > 10) {
                    textBuilder.append('\n')
                    printableCount = 0
                }
            }

            val lines = textBuilder.toString().split('\n')
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.length > 3 && trimmed.any { it.isLetterOrDigit() }) {
                    result.add(
                        WordParagraph(
                            text = trimmed,
                            isHeading = trimmed.length < 50 && trimmed == trimmed.uppercase(),
                            isBullet = trimmed.startsWith("-") || trimmed.startsWith("*")
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error reading legacy doc", e)
        }
        return result
    }

    private fun renderParagraphsToPdf(
        paragraphs: List<WordParagraph>,
        outputFile: File,
        docTitle: String
    ) {
        val doc = PdfDocument()
        try {
            val pageW = 595
            val pageH = 842
            val margin = 54f
            val contentW = pageW - (margin * 2)

            val titlePaint = Paint().apply {
                color = Color.rgb(20, 20, 25)
                textSize = 18f
                isFakeBoldText = true
                isAntiAlias = true
            }
            val heading1Paint = Paint().apply {
                color = Color.rgb(220, 38, 38)
                textSize = 14.5f
                isFakeBoldText = true
                isAntiAlias = true
            }
            val heading2Paint = Paint().apply {
                color = Color.rgb(30, 41, 59)
                textSize = 12.5f
                isFakeBoldText = true
                isAntiAlias = true
            }
            val bodyPaint = Paint().apply {
                color = Color.rgb(51, 65, 85)
                textSize = 10f
                isAntiAlias = true
            }
            val bodyBoldPaint = Paint().apply {
                color = Color.rgb(30, 41, 59)
                textSize = 10f
                isFakeBoldText = true
                isAntiAlias = true
            }
            val footerPaint = Paint().apply {
                color = Color.rgb(148, 163, 184)
                textSize = 8.5f
                isAntiAlias = true
            }
            val linePaint = Paint().apply {
                color = Color.rgb(226, 232, 240)
                strokeWidth = 1f
                isAntiAlias = true
            }

            var pageNumber = 1
            var currentPageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber).create()
            var currentPage: PdfDocument.Page? = doc.startPage(currentPageInfo)
            var canvas = currentPage!!.canvas
            var cursorY = margin + 20f

            fun startNewPage() {
                canvas.drawText("Page $pageNumber", pageW - margin - 40f, pageH - 24f, footerPaint)
                currentPage?.let { doc.finishPage(it) }
                currentPage = null
                pageNumber++
                currentPageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber).create()
                currentPage = doc.startPage(currentPageInfo)
                canvas = currentPage!!.canvas
                cursorY = margin + 20f
            }

            try {
                canvas.drawText(docTitle.replace("_", " ").take(65), margin, cursorY, titlePaint)
                cursorY += 12f
                canvas.drawLine(margin, cursorY, pageW - margin, cursorY, linePaint)
                cursorY += 22f

                for (p in paragraphs) {
                    val paint = when {
                        p.isHeading && p.headingLevel == 1 -> heading1Paint
                        p.isHeading -> heading2Paint
                        p.isBold -> bodyBoldPaint
                        else -> bodyPaint
                    }

                    val prefix = if (p.isBullet) "•  " else ""
                    val subLines = (prefix + p.text).replace("\r\n", "\n").replace('\r', '\n').split('\n')

                    for (subLine in subLines) {
                        val words = subLine.split(Regex("\\s+"))
                        var lineBuilder = StringBuilder()

                        for (word in words) {
                            if (word.isEmpty()) continue
                            val testLine = if (lineBuilder.isEmpty()) word else "$lineBuilder $word"
                            val measuredW = paint.measureText(testLine)

                            if (measuredW > contentW && lineBuilder.isNotEmpty()) {
                                if (cursorY > pageH - margin - 30f) startNewPage()
                                canvas.drawText(lineBuilder.toString(), margin, cursorY, paint)
                                cursorY += paint.textSize * 1.45f
                                lineBuilder = StringBuilder(word)
                            } else {
                                lineBuilder = StringBuilder(testLine)
                            }
                        }

                        if (lineBuilder.isNotEmpty()) {
                            if (cursorY > pageH - margin - 30f) startNewPage()
                            canvas.drawText(lineBuilder.toString(), margin, cursorY, paint)
                            cursorY += (paint.textSize * 1.45f)
                        } else {
                            cursorY += paint.textSize * 0.7f
                        }
                    }
                    cursorY += if (p.isHeading) 10f else 5f
                }

                canvas.drawText("Page $pageNumber", pageW - margin - 40f, pageH - 24f, footerPaint)
            } finally {
                currentPage?.let { runCatching { doc.finishPage(it) } }
                currentPage = null
            }

            FileOutputStream(outputFile).use { fos ->
                doc.writeTo(fos)
            }
        } finally {
            runCatching { doc.close() }
        }
    }

    // ==========================================
    // 4. PDF TO WORD (.DOCX)
    // ==========================================

    private data class DocxPageContent(
        val pageNumber: Int,
        val blocks: List<PdfLayoutDocxExtractor.StructuredBlock> = emptyList(),
        val paragraphs: List<String> = emptyList(),
        val renderedImageJpeg: ByteArray? = null,
        val imageWidthPx: Int = 0,
        val imageHeightPx: Int = 0,
        val pageNote: String? = null
    )

    data class PdfToWordOutcome(
        val success: Boolean,
        val outputFile: File? = null,
        val errorMessage: String? = null,
        val conversionNote: String? = null,
        val usedOcrPages: Int = 0,
        val preservedImagePages: Int = 0
    )

    suspend fun convertPdfToWord(
        context: Context,
        pdfFile: File,
        outputDocxFile: File,
        docTitle: String = "Exported Document"
    ): Boolean = convertPdfToWordDetailed(context, pdfFile, outputDocxFile, docTitle).success

    suspend fun convertPdfToWordDetailed(
        context: Context,
        pdfFile: File,
        outputDocxFile: File,
        docTitle: String = "Exported Document"
    ): PdfToWordOutcome = withContext(Dispatchers.IO) {
        if (!pdfFile.exists() || pdfFile.length() == 0L) {
            return@withContext PdfToWordOutcome(
                success = false,
                errorMessage = "Source PDF file is missing or empty."
            )
        }

        // Primary extraction via verified Android PDFBox (layout-aware reading order, tables, RTL, password triage)
        val layoutOutcome = PdfLayoutDocxExtractor.extractStructuredDocument(context, pdfFile)
        val structuredPages = when (layoutOutcome) {
            is PdfLayoutDocxExtractor.ExtractionOutcome.PasswordProtected -> {
                return@withContext PdfToWordOutcome(
                    success = false,
                    errorMessage = layoutOutcome.message
                )
            }
            is PdfLayoutDocxExtractor.ExtractionOutcome.CorruptOrUnreadable -> {
                return@withContext PdfToWordOutcome(
                    success = false,
                    errorMessage = layoutOutcome.message
                )
            }
            is PdfLayoutDocxExtractor.ExtractionOutcome.Success -> layoutOutcome.pages
        }

        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        val docxPages = mutableListOf<DocxPageContent>()
        var ocrPagesCount = 0
        var preservedImagePagesCount = 0

        try {
            val streamFallbackPages by lazy { PdfTextExtractor.extractPages(pdfFile) }
            val totalPdfPages = structuredPages.size

            for (pageIdx in 0 until totalPdfPages) {
                val pageNum = pageIdx + 1
                val structured = structuredPages[pageIdx]

                if (structured.blocks.isNotEmpty()) {
                    docxPages.add(
                        DocxPageContent(
                            pageNumber = pageNum,
                            blocks = structured.blocks
                        )
                    )
                    continue
                }

                // Secondary fallback ONLY if PDFBox yielded no glyph positions and stream extractor returns valid clean text
                val fallbackParas = if (!structured.hasVectorCharacters) {
                    streamFallbackPages.getOrNull(pageIdx)?.paragraphs
                        ?.map { PdfTextExtractor.sanitizeExtractedLine(it) }
                        ?.filter { it.isNotBlank() && PdfLayoutDocxExtractor.isCleanReadableText(it) }
                        ?: emptyList()
                } else {
                    emptyList()
                }

                if (fallbackParas.isNotEmpty()) {
                    docxPages.add(
                        DocxPageContent(
                            pageNumber = pageNum,
                            blocks = fallbackParas.map {
                                PdfLayoutDocxExtractor.StructuredBlock.Paragraph(
                                    text = it,
                                    isHeading = false,
                                    isRtl = PdfLayoutDocxExtractor.containsRtlScript(it)
                                )
                            }
                        )
                    )
                    continue
                }

                // Genuinely image-only / scanned page -> render once and run offline bundled ML Kit OCR
                val renderedBmp: Bitmap? = try {
                    if (renderer == null) {
                        if (pfd == null) {
                            pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        }
                        renderer = PdfRenderer(pfd!!)
                    }
                    if (pageIdx < renderer!!.pageCount) {
                        val page = renderer!!.openPage(pageIdx)
                        val targetW = (page.width * 2).coerceIn(600, 1600)
                        val scaleFactor = targetW.toFloat() / page.width.coerceAtLeast(1)
                        val targetH = (page.height * scaleFactor).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bmp)
                        canvas.drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        page.close()
                        bmp
                    } else null
                } catch (sec: SecurityException) {
                    return@withContext PdfToWordOutcome(
                        success = false,
                        errorMessage = "PDF is restricted/encrypted and cannot be rendered for conversion."
                    )
                }

                if (renderedBmp != null) {
                    val ocrResult = runCatching {
                        DocumentOcrEngine.recognizeTextFromBitmap(renderedBmp, pageIdx)
                    }.getOrNull()

                    if (ocrResult != null && ocrResult.blocks.isNotEmpty()) {
                        ocrPagesCount++
                        val ocrParagraphBlocks = ocrResult.blocks.mapNotNull { blk ->
                            val txt = blk.fullText.trim()
                            if (txt.isBlank()) null
                            else PdfLayoutDocxExtractor.StructuredBlock.Paragraph(
                                text = txt,
                                isHeading = false,
                                isRtl = PdfLayoutDocxExtractor.containsRtlScript(txt)
                            )
                        }
                        renderedBmp.recycle()
                        docxPages.add(
                            DocxPageContent(
                                pageNumber = pageNum,
                                blocks = ocrParagraphBlocks,
                                pageNote = "Offline OCR (${ocrResult.detectedScriptHint}) • Linear text extracted; complex columns/tables are flattened."
                            )
                        )
                    } else {
                        preservedImagePagesCount++
                        val jpegOut = ByteArrayOutputStream()
                        renderedBmp.compress(Bitmap.CompressFormat.JPEG, 88, jpegOut)
                        val wPx = renderedBmp.width
                        val hPx = renderedBmp.height
                        renderedBmp.recycle()

                        docxPages.add(
                            DocxPageContent(
                                pageNumber = pageNum,
                                blocks = emptyList(),
                                renderedImageJpeg = jpegOut.toByteArray(),
                                imageWidthPx = wPx,
                                imageHeightPx = hPx,
                                pageNote = "Scanned image preserved: offline OCR supports English, Hindi/Devanagari & CJK text; image-only Urdu or graphics remain embedded images."
                            )
                        )
                    }
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Error converting PDF to Word", e)
            return@withContext PdfToWordOutcome(
                success = false,
                errorMessage = "PDF to Word conversion failed: ${e.localizedMessage ?: "Unexpected error"}"
            )
        } finally {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
        }

        if (docxPages.isEmpty()) {
            return@withContext PdfToWordOutcome(
                success = false,
                errorMessage = "No convertible pages found in this PDF document."
            )
        }

        val written = writeDocxFile(outputDocxFile, docTitle, docxPages)
        if (!written || !validateDocxPackage(outputDocxFile)) {
            outputDocxFile.delete()
            return@withContext PdfToWordOutcome(
                success = false,
                errorMessage = "Generated DOCX failed structural OpenXML validation."
            )
        }

        val note = when {
            ocrPagesCount > 0 && preservedImagePagesCount > 0 ->
                "Converted with offline OCR on $ocrPagesCount scanned page(s) and visual image preservation on $preservedImagePagesCount page(s)."
            ocrPagesCount > 0 ->
                "Converted $ocrPagesCount scanned page(s) via offline OCR (linear paragraphs; complex multi-column layouts may simplify)."
            preservedImagePagesCount > 0 ->
                "Preserved $preservedImagePagesCount scanned/non-Latin page(s) as embedded high-res images inside .docx."
            else -> null
        }

        PdfToWordOutcome(
            success = true,
            outputFile = outputDocxFile,
            conversionNote = note,
            usedOcrPages = ocrPagesCount,
            preservedImagePages = preservedImagePagesCount
        )
    }

    /**
     * Verifies that the exported .docx ZIP container and its core OpenXML parts parse as valid XML
     * so files open cleanly in Microsoft Word, Google Docs, and LibreOffice Writer.
     */
    fun validateDocxPackage(docxFile: File): Boolean {
        if (!docxFile.exists() || docxFile.length() < 200L) return false
        return try {
            ZipFile(docxFile).use { zip ->
                val requiredXmlParts = listOf(
                    "[Content_Types].xml",
                    "_rels/.rels",
                    "word/_rels/document.xml.rels",
                    "word/styles.xml",
                    "word/document.xml"
                )
                val factory = DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = true
                }
                for (part in requiredXmlParts) {
                    val entry = zip.getEntry(part) ?: return false
                    zip.getInputStream(entry).use { stream ->
                        val builder = factory.newDocumentBuilder()
                        val parsed = builder.parse(stream)
                        if (parsed.documentElement == null) return false
                    }
                }
                true
            }
        } catch (t: Throwable) {
            Log.e(TAG, "DOCX package validation failed", t)
            false
        }
    }

    private fun writeDocxFile(
        outputFile: File,
        title: String,
        pages: List<DocxPageContent>
    ): Boolean {
        return try {
            val hasImages = pages.any { it.renderedImageJpeg != null }
            val imageRels = mutableListOf<Pair<String, String>>() // rId -> media/page_N.jpg

            ZipOutputStream(FileOutputStream(outputFile)).use { zos ->
                // 1. [Content_Types].xml
                zos.putNextEntry(ZipEntry("[Content_Types].xml"))
                val jpgContentType = if (hasImages) {
                    "\n    <Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>"
                } else ""
                val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
    <Default Extension="xml" ContentType="application/xml"/>$jpgContentType
    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
    <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"""
                zos.write(contentTypesXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                // 2. _rels/.rels
                zos.putNextEntry(ZipEntry("_rels/.rels"))
                val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
                zos.write(rootRelsXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                // 3. Write page images (for scanned / image-only / Urdu fallback pages)
                var nextRelNum = 2
                val pageRelIdMap = HashMap<Int, String>()
                for (p in pages) {
                    val imgBytes = p.renderedImageJpeg ?: continue
                    val fileName = "page_${p.pageNumber}.jpg"
                    val rId = "rId${nextRelNum++}"
                    imageRels.add(rId to "media/$fileName")
                    pageRelIdMap[p.pageNumber] = rId

                    zos.putNextEntry(ZipEntry("word/media/$fileName"))
                    zos.write(imgBytes)
                    zos.closeEntry()
                }

                // 4. word/_rels/document.xml.rels
                zos.putNextEntry(ZipEntry("word/_rels/document.xml.rels"))
                val docRelsBuilder = StringBuilder()
                docRelsBuilder.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
                for ((rId, target) in imageRels) {
                    docRelsBuilder.append(
                        "\n    <Relationship Id=\"$rId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"$target\"/>"
                    )
                }
                docRelsBuilder.append("\n</Relationships>")
                zos.write(docRelsBuilder.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                // 5. word/styles.xml with cross-script font substitution (Latin, Devanagari/CS, EastAsia)
                zos.putNextEntry(ZipEntry("word/styles.xml"))
                val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
    <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
        <w:name w:val="Normal"/>
        <w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr>
        <w:rPr>
            <w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Mangal" w:eastAsia="MS Mincho"/>
            <w:sz w:val="22"/>
            <w:szCs w:val="22"/>
            <w:color w:val="1E293B"/>
        </w:rPr>
    </w:style>
    <w:style w:type="paragraph" w:styleId="Heading1">
        <w:name w:val="heading 1"/>
        <w:pPr><w:spacing w:before="160" w:after="140"/></w:pPr>
        <w:rPr>
            <w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Mangal" w:eastAsia="MS Mincho"/>
            <w:b/>
            <w:bCs/>
            <w:sz w:val="30"/>
            <w:szCs w:val="30"/>
            <w:color w:val="0F172A"/>
        </w:rPr>
    </w:style>
    <w:style w:type="table" w:styleId="TableGrid">
        <w:name w:val="Table Grid"/>
        <w:tblPr>
            <w:tblBorders>
                <w:top w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:left w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:bottom w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:right w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:insideH w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:insideV w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
            </w:tblBorders>
        </w:tblPr>
    </w:style>
</w:styles>"""
                zos.write(stylesXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                // 6. word/document.xml
                zos.putNextEntry(ZipEntry("word/document.xml"))
                val docBody = StringBuilder()
                docBody.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
    <w:body>
""")
                val escapedTitle = escapeXml(stripInvalidXmlChars(title.replace("_", " ")))
                docBody.append("""        <w:p>
            <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
            <w:r><w:t xml:space="preserve">$escapedTitle</w:t></w:r>
        </w:p>
""")

                var docPrId = 1
                pages.forEachIndexed { pageIdx, pageContent ->
                    if (pages.size > 1) {
                        docBody.append("""        <w:p>
            <w:pPr><w:pBdr><w:bottom w:val="single" w:sz="4" w:space="2" w:color="CBD5E1"/></w:pBdr></w:pPr>
            <w:r><w:rPr><w:b/><w:sz w:val="18"/><w:color w:val="64748B"/></w:rPr><w:t>Page ${pageContent.pageNumber}</w:t></w:r>
        </w:p>
""")
                    }

                    val blocksToWrite = if (pageContent.blocks.isNotEmpty()) {
                        pageContent.blocks
                    } else {
                        pageContent.paragraphs.map {
                            PdfLayoutDocxExtractor.StructuredBlock.Paragraph(
                                text = it,
                                isHeading = false,
                                isRtl = PdfLayoutDocxExtractor.containsRtlScript(it)
                            )
                        }
                    }

                    for (blk in blocksToWrite) {
                        when (blk) {
                            is PdfLayoutDocxExtractor.StructuredBlock.Paragraph -> {
                                val safePara = stripInvalidXmlChars(blk.text)
                                if (safePara.isNotBlank()) {
                                    val escaped = escapeXml(safePara)
                                    val pStyleTag = if (blk.isHeading) "<w:pStyle w:val=\"Heading1\"/>" else ""
                                    val bidiTag = if (blk.isRtl) "<w:bidi/>" else ""
                                    val rPrTag = if (blk.isRtl) {
                                        "<w:rPr><w:rFonts w:cs=\"Arial\" w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/><w:rtl/></w:rPr>"
                                    } else {
                                        "<w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"Mangal\" w:eastAsia=\"MS Mincho\"/></w:rPr>"
                                    }
                                    val pPrXml = if (pStyleTag.isNotEmpty() || bidiTag.isNotEmpty()) "<w:pPr>$pStyleTag$bidiTag</w:pPr>" else ""
                                    docBody.append("""        <w:p>
            $pPrXml<w:r>$rPrTag<w:t xml:space="preserve">$escaped</w:t></w:r>
        </w:p>
""")
                                }
                            }

                            is PdfLayoutDocxExtractor.StructuredBlock.Table -> {
                                val colCount = blk.rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
                                val colWidthDxa = (9026 / colCount).coerceAtLeast(900)
                                docBody.append("""        <w:tbl>
            <w:tblPr>
                <w:tblStyle w:val="TableGrid"/>
                <w:tblW w:w="9026" w:type="dxa"/>
                <w:tblBorders>
                    <w:top w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                    <w:left w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                    <w:bottom w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                    <w:right w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                    <w:insideH w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                    <w:insideV w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                </w:tblBorders>
            </w:tblPr>
            <w:tblGrid>""")
                                repeat(colCount) {
                                    docBody.append("<w:gridCol w:w=\"$colWidthDxa\"/>")
                                }
                                docBody.append("</w:tblGrid>\n")
                                for (rowCells in blk.rows) {
                                    docBody.append("            <w:tr>\n")
                                    for (cIdx in 0 until colCount) {
                                        val rawCell = rowCells.getOrNull(cIdx).orEmpty()
                                        val safeCell = escapeXml(stripInvalidXmlChars(rawCell))
                                        val cellRtl = PdfLayoutDocxExtractor.containsRtlScript(rawCell)
                                        val cellPpr = if (cellRtl) "<w:pPr><w:bidi/></w:pPr>" else ""
                                        docBody.append("""                <w:tc><w:tcPr><w:tcW w:w="$colWidthDxa" w:type="dxa"/></w:tcPr><w:p>$cellPpr<w:r><w:t xml:space="preserve">$safeCell</w:t></w:r></w:p></w:tc>
""")
                                    }
                                    docBody.append("            </w:tr>\n")
                                }
                                docBody.append("        </w:tbl>\n")
                            }
                        }
                    }

                    val rId = pageRelIdMap[pageContent.pageNumber]
                    if (rId != null && pageContent.imageWidthPx > 0 && pageContent.imageHeightPx > 0) {
                        val maxWidthEmu = 5760000L
                        val aspect = pageContent.imageHeightPx.toDouble() / pageContent.imageWidthPx.toDouble()
                        val cx = maxWidthEmu
                        val cy = (maxWidthEmu * aspect).toLong().coerceIn(500000L, 8400000L)
                        val imgId = docPrId++
                        docBody.append("""        <w:p>
            <w:pPr><w:jc w:val="center"/></w:pPr>
            <w:r>
                <w:drawing>
                    <wp:inline distT="0" distB="0" distL="0" distR="0">
                        <wp:extent cx="$cx" cy="$cy"/>
                        <wp:docPr id="$imgId" name="Page_${pageContent.pageNumber}"/>
                        <a:graphic>
                            <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
                                <pic:pic>
                                    <pic:nvPicPr>
                                        <pic:cNvPr id="$imgId" name="page_${pageContent.pageNumber}.jpg"/>
                                        <pic:cNvPicPr/>
                                    </pic:nvPicPr>
                                    <pic:blipFill>
                                        <a:blip r:embed="$rId"/>
                                        <a:stretch><a:fillRect/></a:stretch>
                                    </pic:blipFill>
                                    <pic:spPr>
                                        <a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
                                        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                                    </pic:spPr>
                                </pic:pic>
                            </a:graphicData>
                        </a:graphic>
                    </wp:inline>
                </w:drawing>
            </w:r>
        </w:p>
""")
                    }

                    pageContent.pageNote?.let { note ->
                        val escapedNote = escapeXml(stripInvalidXmlChars(note))
                        docBody.append("""        <w:p>
            <w:r><w:rPr><w:i/><w:sz w:val="16"/><w:color w:val="64748B"/></w:rPr><w:t xml:space="preserve">$escapedNote</w:t></w:r>
        </w:p>
""")
                    }

                    if (pageIdx < pages.lastIndex && rId != null) {
                        docBody.append("""        <w:p><w:r><w:br w:type="page"/></w:r></w:p>
""")
                    }
                }

                docBody.append("""        <w:sectPr>
            <w:pgSz w:w="11906" w:h="16838"/>
            <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/>
        </w:sectPr>
    </w:body>
</w:document>""")
                zos.write(docBody.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error writing .docx file", e)
            false
        }
    }

    private fun stripInvalidXmlChars(str: String): String {
        val sb = StringBuilder(str.length)
        for (ch in str) {
            val code = ch.code
            val valid = code == 0x9 || code == 0xA || code == 0xD ||
                (code in 0x20..0xD7FF) || (code in 0xE000..0xFFFD)
            if (valid) sb.append(ch)
        }
        return sb.toString()
    }

    private fun escapeXml(str: String): String {
        return str.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    // ==========================================
    // 5. WATERMARK ENGINE
    // ==========================================

    suspend fun stampWatermarkOnPdf(
        sourcePdf: File,
        outputPdf: File,
        options: WatermarkOptions,
        context: Context? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (context != null) {
            val vectorSuccess = PdfBoxVectorEngine.stampWatermarkVector(
                context = context,
                sourcePdf = sourcePdf,
                outputPdf = outputPdf,
                options = options
            )
            if (vectorSuccess) return@withContext true
        }

        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        val newDoc = PdfDocument()
        var logoBitmap: Bitmap? = null

        try {
            if (!options.imagePath.isNullOrBlank()) {
                val imgFile = File(options.imagePath)
                if (imgFile.exists() && imgFile.length() > 0L) {
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    logoBitmap = BitmapFactory.decodeFile(imgFile.absolutePath, opts)
                }
            }

            pfd = ParcelFileDescriptor.open(sourcePdf, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val totalPages = renderer.pageCount

            val targetIndices: Set<Int> = when {
                options.pageRangeSpec.isNotBlank() -> PdfPageRangeParser.parseIndices(options.pageRangeSpec, totalPages)
                options.applyToAllPages -> (0 until totalPages).toSet()
                else -> setOf(0)
            }

            val watermarkPaint = Paint().apply {
                color = options.colorHex.toInt()
                alpha = (options.opacity * 255).toInt().coerceIn(10, 240)
                textSize = options.fontSizeSp * 2.2f
                isFakeBoldText = true
                isAntiAlias = true
                textAlign = Paint.Align.CENTER
            }
            val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (options.opacity * 255).toInt().coerceIn(15, 250)
            }

            for (pageIdx in 0 until totalPages) {
                val page = renderer.openPage(pageIdx)
                val w = page.width
                val h = page.height

                val scale = if (maxOf(w, h) > 1600) 1 else 2
                val pageBmp = Bitmap.createBitmap(w * scale, h * scale, Bitmap.Config.ARGB_8888)
                pageBmp.eraseColor(Color.WHITE)
                page.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                page.close()

                val pageInfo = PdfDocument.PageInfo.Builder(w, h, pageIdx + 1).create()
                val newPage = newDoc.startPage(pageInfo)
                val canvas = newPage.canvas
                canvas.drawColor(Color.WHITE)

                canvas.drawBitmap(pageBmp, null, Rect(0, 0, w, h), null)
                pageBmp.recycle()

                if (pageIdx in targetIndices) {
                    val (anchorNormX, anchorNormY) = when (options.positionPreset.uppercase()) {
                        "TOP_LEFT" -> 0.22f to 0.16f
                        "TOP_CENTER" -> 0.50f to 0.14f
                        "TOP_RIGHT" -> 0.78f to 0.16f
                        "BOTTOM_LEFT" -> 0.22f to 0.84f
                        "BOTTOM_CENTER" -> 0.50f to 0.86f
                        "BOTTOM_RIGHT" -> 0.78f to 0.84f
                        else -> 0.50f to 0.50f
                    }
                    val cx = w * anchorNormX
                    val cy = h * anchorNormY

                    val bmp = logoBitmap
                    if (bmp != null) {
                        val targetSpan = minOf(w, h) * options.imageScale.coerceIn(0.12f, 0.85f)
                        val ratio = bmp.height.toFloat() / bmp.width.coerceAtLeast(1)
                        val drawW = targetSpan
                        val drawH = targetSpan * ratio
                        canvas.save()
                        if (options.isTiledPattern) {
                            canvas.rotate(-options.rotationAngle, w / 2f, h / 2f)
                            val stepX = (drawW * 1.6f).coerceAtLeast(140f)
                            val stepY = (drawH * 1.8f).coerceAtLeast(140f)
                            for (x in (-w).toInt()..(w * 2).toInt() step stepX.toInt()) {
                                for (y in (-h).toInt()..(h * 2).toInt() step stepY.toInt()) {
                                    val dest = RectF(x - drawW / 2f, y - drawH / 2f, x + drawW / 2f, y + drawH / 2f)
                                    canvas.drawBitmap(bmp, null, dest, logoPaint)
                                }
                            }
                        } else {
                            val logoCy = if (options.text.isNotBlank()) (cy - h * 0.06f).coerceIn(drawH * 0.5f, h - drawH * 0.5f) else cy
                            canvas.rotate(-options.rotationAngle, cx, logoCy)
                            val dest = RectF(cx - drawW / 2f, logoCy - drawH / 2f, cx + drawW / 2f, logoCy + drawH / 2f)
                            canvas.drawBitmap(bmp, null, dest, logoPaint)
                        }
                        canvas.restore()
                    }

                    if (options.text.isNotBlank()) {
                        canvas.save()
                        if (options.isTiledPattern) {
                            canvas.rotate(-options.rotationAngle, w / 2f, h / 2f)
                            val stepX = (w * 0.45f).coerceAtLeast(150f)
                            val stepY = (h * 0.22f).coerceAtLeast(120f)
                            for (x in (-w).toInt()..(w * 2).toInt() step stepX.toInt()) {
                                for (y in (-h).toInt()..(h * 2).toInt() step stepY.toInt()) {
                                    canvas.drawText(options.text, x.toFloat(), y.toFloat(), watermarkPaint)
                                }
                            }
                        } else {
                            val textCy = if (bmp != null) (cy + h * 0.09f).coerceAtMost(h * 0.94f) else cy
                            canvas.rotate(-options.rotationAngle, cx, textCy)
                            canvas.drawText(options.text, cx, textCy, watermarkPaint)
                        }
                        canvas.restore()
                    }
                }

                newDoc.finishPage(newPage)
            }

            FileOutputStream(outputPdf).use { fos ->
                newDoc.writeTo(fos)
            }
            true
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "Error stamping watermark", e)
            false
        } finally {
            try { logoBitmap?.recycle() } catch (_: Exception) {}
            try { newDoc.close() } catch (ignored: Exception) {}
            try { renderer?.close() } catch (ignored: Exception) {}
            try { pfd?.close() } catch (ignored: Exception) {}
        }
    }

    // ==========================================
    // 6. PDF TO TXT & TXT TO PDF
    // ==========================================

    suspend fun convertPdfToTxt(
        pdfFile: File,
        outputTxtFile: File,
        docTitle: String = "Exported Text",
        context: Context? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val pages = PdfTextExtractor.extractPages(pdfFile)
            val sb = StringBuilder()
            sb.appendLine(docTitle.replace("_", " "))
            sb.appendLine("=".repeat(minOf(48, docTitle.length.coerceAtLeast(12))))
            sb.appendLine()

            if (pages.isEmpty()) {
                val pdfBoxAll = if (context != null) extractAllPagesWithPdfBox(context, pdfFile) else emptyList()
                if (pdfBoxAll.isNotEmpty()) {
                    pdfBoxAll.forEachIndexed { idx, paras ->
                        if (pdfBoxAll.size > 1) {
                            sb.appendLine("--- Page ${idx + 1} ---")
                            sb.appendLine()
                        }
                        paras.forEach { p ->
                            sb.appendLine(p)
                            sb.appendLine()
                        }
                    }
                } else {
                    sb.appendLine("No selectable text layer was detected in this PDF.")
                }
            } else {
                for (page in pages) {
                    if (pages.size > 1) {
                        sb.appendLine("--- Page ${page.pageNumber} ---")
                        sb.appendLine()
                    }
                    val paras = if (page.paragraphs.isNotEmpty()) {
                        page.paragraphs
                    } else if (context != null) {
                        extractParagraphsWithPdfBox(context, pdfFile, page.pageNumber - 1)
                    } else {
                        emptyList()
                    }
                    if (paras.isNotEmpty()) {
                        for (para in paras) {
                            sb.appendLine(para)
                            sb.appendLine()
                        }
                    } else {
                        sb.appendLine("[Scanned/Image Page ${page.pageNumber}: no selectable text layer]")
                        sb.appendLine()
                    }
                }
            }

            outputTxtFile.writeText(sb.toString().trimEnd() + "\n", Charsets.UTF_8)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error converting PDF to TXT", e)
            false
        }
    }

    private fun extractParagraphsWithPdfBox(context: Context, pdfFile: File, pageIndex: Int): List<String> {
        return try {
            PdfBoxInitializer.ensureInitialized(context)
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(pdfFile).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages || doc.isEncrypted) return emptyList()
                val stripper = com.tom_roush.pdfbox.text.PDFTextStripper().apply {
                    sortByPosition = true
                    startPage = pageIndex + 1
                    endPage = pageIndex + 1
                }
                stripper.getText(doc)
                    .replace("\r\n", "\n")
                    .split(Regex("\n{2,}"))
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun extractAllPagesWithPdfBox(context: Context, pdfFile: File): List<List<String>> {
        return try {
            PdfBoxInitializer.ensureInitialized(context)
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(pdfFile).use { doc ->
                if (doc.isEncrypted) return emptyList()
                (0 until doc.numberOfPages).map { idx ->
                    val stripper = com.tom_roush.pdfbox.text.PDFTextStripper().apply {
                        sortByPosition = true
                        startPage = idx + 1
                        endPage = idx + 1
                    }
                    stripper.getText(doc)
                        .replace("\r\n", "\n")
                        .split(Regex("\n{2,}"))
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun convertTxtToPdf(
        context: Context,
        txtUri: Uri,
        outputFile: File,
        docTitle: String = "Text Document"
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val paragraphs = mutableListOf<WordParagraph>()
            val input = context.contentResolver.openInputStream(txtUri) ?: return@withContext false
            input.use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null) {
                        val trimmed = line.trimEnd()
                        if (trimmed.isNotBlank()) {
                            paragraphs.add(WordParagraph(text = trimmed))
                        }
                        line = reader.readLine()
                    }
                }
            }
            if (paragraphs.isEmpty()) {
                paragraphs.add(WordParagraph(text = "(Empty text file)"))
            }
            renderParagraphsToPdf(paragraphs, outputFile, docTitle)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error converting TXT to PDF", e)
            runCatching { if (outputFile.exists()) outputFile.delete() }
            false
        }
    }

    suspend fun convertTextToPdf(
        rawText: String,
        outputFile: File,
        docTitle: String = "Text Document"
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val paragraphs = rawText
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .mapNotNull { line ->
                    val trimmed = line.trimEnd()
                    if (trimmed.isNotBlank()) WordParagraph(text = trimmed) else null
                }
                .ifEmpty { listOf(WordParagraph(text = "(Empty text file)")) }
            renderParagraphsToPdf(paragraphs, outputFile, docTitle)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error converting plain text to PDF", e)
            runCatching { if (outputFile.exists()) outputFile.delete() }
            false
        }
    }
}
