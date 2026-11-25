package com.example.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.example.data.local.AnnotationEntity
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLine
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationSquareCircle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Unified lossless vector PDFBox engine for:
 * 1. Page organization (reorder, CW/CCW rotation, blank/lined notes, external PDF page slots)
 * 2. Coordinate mapping between Compose top-left normalized [0..1] and PDF cropBox/rotation space
 * 3. Vector watermark stamping with page ranges, position presets, font size, alpha & tiling
 * 4. Editable vector annotation & signature export (plus vector appearance baking)
 */
object PdfBoxVectorEngine {

    private const val TAG = "PdfBoxVectorEngine"

    data class NormalizedRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
    }

    data class SignatureMetadata(
        val rotationDegrees: Float = 0f,
        val printedName: String = "",
        val dateStamp: String = "",
        val styleName: String = ""
    )

    fun parseSignatureMetadata(extraData: String): SignatureMetadata {
        if (extraData.isBlank() || !extraData.trimStart().startsWith("{")) {
            return SignatureMetadata()
        }
        return try {
            val obj = JSONObject(extraData)
            SignatureMetadata(
                rotationDegrees = obj.optDouble("rotation", 0.0).toFloat(),
                printedName = obj.optString("printedName", ""),
                dateStamp = obj.optString("dateStamp", ""),
                styleName = obj.optString("style", "")
            )
        } catch (_: Exception) {
            SignatureMetadata()
        }
    }

    fun encodeSignatureMetadata(meta: SignatureMetadata): String {
        val obj = JSONObject()
        obj.put("rotation", meta.rotationDegrees.toDouble())
        if (meta.printedName.isNotBlank()) obj.put("printedName", meta.printedName.trim())
        if (meta.dateStamp.isNotBlank()) obj.put("dateStamp", meta.dateStamp.trim())
        if (meta.styleName.isNotBlank()) obj.put("style", meta.styleName)
        return obj.toString()
    }

    fun getPageCount(context: Context, file: File): Int {
        if (!file.exists() || file.length() == 0L) return 0
        return try {
            PdfBoxInitializer.ensureInitialized(context)
            PDDocument.load(file).use { doc -> doc.numberOfPages }
        } catch (_: Throwable) {
            0
        }
    }

    /**
     * Maps a single unrotated PDF content-space point `(pdfX, pdfY)` into Compose visual
     * top-left normalized coordinates `[0..1]`, accounting for page cropBox & rotation.
     */
    fun pdfPointToNormalized(
        pdfX: Float,
        pdfY: Float,
        cropBox: PDRectangle,
        pageRotation: Int
    ): Pair<Float, Float> {
        val rot = ((pageRotation % 360) + 360) % 360
        val w = cropBox.width.coerceAtLeast(1f)
        val h = cropBox.height.coerceAtLeast(1f)
        val u = ((pdfX - cropBox.lowerLeftX) / w)
        val v = ((pdfY - cropBox.lowerLeftY) / h)
        val (nx, ny) = when (rot) {
            90 -> v to u
            180 -> (1f - u) to v
            270 -> (1f - v) to (1f - u)
            else -> u to (1f - v)
        }
        return nx.coerceIn(0f, 1f) to ny.coerceIn(0f, 1f)
    }

    /**
     * Converts visual Compose top-left normalized `[0..1]` `(normX, normY)` back to unrotated
     * PDF user-space `(pdfX, pdfY)` relative to `cropBox`.
     */
    fun normalizedToPdfPoint(
        normX: Float,
        normY: Float,
        cropBox: PDRectangle,
        pageRotation: Int
    ): Pair<Float, Float> {
        val rot = ((pageRotation % 360) + 360) % 360
        val nx = normX.coerceIn(0f, 1f)
        val ny = normY.coerceIn(0f, 1f)
        val (u, v) = when (rot) {
            90 -> ny to nx
            180 -> (1f - nx) to ny
            270 -> (1f - ny) to (1f - nx)
            else -> nx to (1f - ny)
        }
        return (cropBox.lowerLeftX + u * cropBox.width) to (cropBox.lowerLeftY + v * cropBox.height)
    }

    fun pdfRectToNormalizedRect(
        rect: PDRectangle,
        cropBox: PDRectangle,
        pageRotation: Int
    ): NormalizedRect {
        val p1 = pdfPointToNormalized(rect.lowerLeftX, rect.lowerLeftY, cropBox, pageRotation)
        val p2 = pdfPointToNormalized(rect.upperRightX, rect.upperRightY, cropBox, pageRotation)
        return NormalizedRect(
            left = min(p1.first, p2.first),
            top = min(p1.second, p2.second),
            right = max(p1.first, p2.first),
            bottom = max(p1.second, p2.second)
        )
    }

    fun normalizedRectToPdfRect(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cropBox: PDRectangle,
        pageRotation: Int
    ): PDRectangle {
        val p1 = normalizedToPdfPoint(left, top, cropBox, pageRotation)
        val p2 = normalizedToPdfPoint(right, bottom, cropBox, pageRotation)
        val minX = min(p1.first, p2.first)
        val minY = min(p1.second, p2.second)
        val maxX = max(p1.first, p2.first)
        val maxY = max(p1.second, p2.second)
        return PDRectangle(minX, minY, (maxX - minX).coerceAtLeast(1f), (maxY - minY).coerceAtLeast(1f))
    }

    /**
     * Atomically moves or copies `tempFile` over `destinationFile` only after validating non-empty size.
     */
    fun commitTempFileAtomically(tempFile: File, destinationFile: File): Boolean {
        if (!tempFile.exists() || tempFile.length() == 0L) return false
        destinationFile.parentFile?.mkdirs()
        if (destinationFile.exists()) {
            destinationFile.delete()
        }
        if (tempFile.renameTo(destinationFile)) return true
        return try {
            tempFile.copyTo(destinationFile, overwrite = true)
            tempFile.delete()
            destinationFile.exists() && destinationFile.length() > 0L
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Lossless vector page organizer supporting:
     * - Reordering & duplicating original source pages cleanly via `importPage`
     * - Cumulative clockwise/anticlockwise page rotation (`page.rotation = (base + delta) % 360`)
     * - Blank A4 pages (`originalIndex == -1`) and vector lined Notes pages (`originalIndex == -2`)
     * - External/library replacement PDF pages (lossless vector `importPage`)
     * - Image replacement pages (`LosslessFactory.createFromImage`)
     */
    suspend fun organizeSlotsVector(
        context: Context,
        sourceFile: File,
        slots: List<PdfExportEngine.PageSlotSpec>,
        outputFile: File
    ): Boolean = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L || slots.isEmpty()) return@withContext false
        PdfBoxInitializer.ensureInitialized(context)

        val tempFile = File(outputFile.parentFile ?: context.cacheDir, ".org_vec_${System.currentTimeMillis()}.pdf")
        val openedExternalDocs = mutableListOf<PDDocument>()
        val externalDocMap = mutableMapOf<String, PDDocument>()

        try {
            PDDocument.load(sourceFile).use { srcDoc ->
                if (srcDoc.isEncrypted) return@withContext false

                PDDocument().use { outDoc ->
                    for (slot in slots) {
                        val deltaRot = ((slot.rotationDegrees % 360) + 360) % 360

                        // Case 1: Image page
                        if (!slot.replacementImageUri.isNullOrBlank()) {
                            val bmp = PdfExportEngine.decodeSampledRotatedBitmap(
                                context,
                                Uri.parse(slot.replacementImageUri),
                                1800
                            ) ?: continue
                            val baseRect = if (deltaRot == 90 || deltaRot == 270) {
                                PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width)
                            } else {
                                PDRectangle.A4
                            }
                            val newPage = PDPage(baseRect)
                            outDoc.addPage(newPage)
                            val pdImage = LosslessFactory.createFromImage(outDoc, bmp)
                            bmp.recycle()
                            val availW = baseRect.width - 24f
                            val availH = baseRect.height - 24f
                            val scale = min(availW / pdImage.width.coerceAtLeast(1), availH / pdImage.height.coerceAtLeast(1))
                            val drawW = pdImage.width * scale
                            val drawH = pdImage.height * scale
                            val x = (baseRect.width - drawW) / 2f
                            val y = (baseRect.height - drawH) / 2f
                            PDPageContentStream(outDoc, newPage).use { cs ->
                                cs.drawImage(pdImage, x, y, drawW, drawH)
                            }
                            if (deltaRot != 0) newPage.rotation = deltaRot
                            continue
                        }

                        // Case 2: Replacement or Inserted Page from another PDF
                        if (!slot.replacementPdfUri.isNullOrBlank()) {
                            val uriStr = slot.replacementPdfUri
                            val extDoc = externalDocMap[uriStr] ?: run {
                                val uri = Uri.parse(uriStr)
                                val loaded = if (uri.scheme == "file" && uri.path != null) {
                                    PDDocument.load(File(uri.path!!))
                                } else {
                                    context.contentResolver.openInputStream(uri)?.use { stream ->
                                        PDDocument.load(stream)
                                    }
                                }
                                if (loaded == null || loaded.isEncrypted || loaded.numberOfPages <= 0) {
                                    loaded?.close()
                                    null
                                } else {
                                    externalDocMap[uriStr] = loaded
                                    openedExternalDocs.add(loaded)
                                    loaded
                                }
                            }
                            if (extDoc != null) {
                                val repIdx = slot.replacementPdfPageIndex.coerceIn(0, extDoc.numberOfPages - 1)
                                val imported = outDoc.importPage(extDoc.getPage(repIdx))
                                imported.rotation = (((imported.rotation + deltaRot) % 360) + 360) % 360
                                continue
                            }
                        }

                        // Case 3: Blank / Vector Notes Page
                        if (slot.originalIndex == -1 || slot.originalIndex == -2) {
                            val page = PDPage(PDRectangle.A4)
                            outDoc.addPage(page)
                            if (slot.originalIndex == -2) {
                                drawVectorNotesTemplate(outDoc, page)
                            }
                            if (deltaRot != 0) {
                                page.rotation = deltaRot
                            }
                            continue
                        }

                        // Case 4: Standard vector page from source document
                        if (slot.originalIndex in 0 until srcDoc.numberOfPages) {
                            val srcPage = srcDoc.getPage(slot.originalIndex)
                            val imported = outDoc.importPage(srcPage)
                            val baseRot = ((imported.rotation % 360) + 360) % 360
                            imported.rotation = (baseRot + deltaRot) % 360
                        }
                    }

                    if (outDoc.numberOfPages <= 0) {
                        tempFile.delete()
                        return@withContext false
                    }
                    outDoc.save(tempFile)
                }
            }
            commitTempFileAtomically(tempFile, outputFile)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "Vector page organize failed", t)
            tempFile.delete()
            false
        } finally {
            openedExternalDocs.forEach { runCatching { it.close() } }
        }
    }

    private fun drawVectorNotesTemplate(doc: PDDocument, page: PDPage) {
        val w = page.mediaBox.width
        val h = page.mediaBox.height
        PDPageContentStream(doc, page).use { cs ->
            // Header text
            cs.beginText()
            cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
            cs.setNonStrokingColor(220, 38, 38)
            cs.newLineAtOffset(50f, h - 50f)
            cs.showText("NOTES / MEMORANDUM")
            cs.endText()

            // Header divider
            cs.setStrokingColor(220, 38, 38)
            cs.setLineWidth(1.5f)
            cs.moveTo(50f, h - 65f)
            cs.lineTo(w - 50f, h - 65f)
            cs.stroke()

            // Left margin rule
            cs.setStrokingColor(248, 113, 113)
            cs.setLineWidth(1.2f)
            cs.moveTo(70f, 40f)
            cs.lineTo(70f, h - 80f)
            cs.stroke()

            // Horizontal note lines
            cs.setStrokingColor(226, 232, 240)
            cs.setLineWidth(0.8f)
            var y = h - 95f
            while (y >= 45f) {
                cs.moveTo(40f, y)
                cs.lineTo(w - 40f, y)
                cs.stroke()
                y -= 26f
            }
        }
    }

    /**
     * Lossless vector watermark stamping preserving selectable text, forms, links, and fonts.
     * Supports custom page ranges (`"1-3, 5"`), alpha blending, position presets, angle, font size,
     * tiled pattern, and optional PNG/JPEG bitmap logo.
     */
    suspend fun stampWatermarkVector(
        context: Context,
        sourcePdf: File,
        outputPdf: File,
        options: DocumentConverterEngine.WatermarkOptions
    ): Boolean = withContext(Dispatchers.IO) {
        if (!sourcePdf.exists() || sourcePdf.length() == 0L) return@withContext false
        if (options.text.isBlank() && options.imagePath.isNullOrBlank()) return@withContext false
        PdfBoxInitializer.ensureInitialized(context)

        val tempFile = File(outputPdf.parentFile ?: context.cacheDir, ".wm_vec_${System.currentTimeMillis()}.pdf")
        var logoBitmap: Bitmap? = null

        try {
            if (!options.imagePath.isNullOrBlank()) {
                val imgFile = File(options.imagePath)
                if (imgFile.exists() && imgFile.length() > 0L) {
                    logoBitmap = BitmapFactory.decodeFile(imgFile.absolutePath)
                }
            }

            PDDocument.load(sourcePdf).use { doc ->
                if (doc.isEncrypted || doc.numberOfPages == 0) return@withContext false

                val targetIndices: Set<Int> = when {
                    options.pageRangeSpec.isNotBlank() ->
                        PdfPageRangeParser.parseIndices(options.pageRangeSpec, doc.numberOfPages)
                    options.applyToAllPages -> (0 until doc.numberOfPages).toSet()
                    else -> setOf(0)
                }
                if (targetIndices.isEmpty()) return@withContext false

                val pdLogo = logoBitmap?.let { LosslessFactory.createFromImage(doc, it) }
                val extGState = PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = options.opacity.coerceIn(0.08f, 0.90f)
                    strokingAlphaConstant = options.opacity.coerceIn(0.08f, 0.90f)
                }
                val (r, g, b) = colorHexToRgbInts(options.colorHex)
                val font = PDType1Font.HELVETICA_BOLD
                val fontSize = options.fontSizeSp.coerceIn(12f, 110f)

                for (pageIdx in targetIndices) {
                    if (pageIdx !in 0 until doc.numberOfPages) continue
                    val page = doc.getPage(pageIdx)
                    val cropBox = page.cropBox ?: page.mediaBox
                    val pageRot = ((page.rotation % 360) + 360) % 360
                    val visualW = if (pageRot == 90 || pageRot == 270) cropBox.height else cropBox.width
                    val visualH = if (pageRot == 90 || pageRot == 270) cropBox.width else cropBox.height

                    PDPageContentStream(
                        doc,
                        page,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true
                    ).use { cs ->
                        cs.saveGraphicsState()
                        cs.setGraphicsStateParameters(extGState)

                        val baseRotRad = when (pageRot) {
                            90 -> Math.toRadians(90.0)
                            180 -> Math.toRadians(180.0)
                            270 -> Math.toRadians(-90.0)
                            else -> 0.0
                        }
                        val wmAngleRad = baseRotRad + Math.toRadians(options.rotationAngle.toDouble())

                        if (pdLogo != null) {
                            val span = min(visualW, visualH) * options.imageScale.coerceIn(0.10f, 0.80f)
                            val ratio = pdLogo.height.toFloat() / pdLogo.width.coerceAtLeast(1)
                            val drawW = span
                            val drawH = span * ratio

                            if (options.isTiledPattern) {
                                val stepX = (drawW * 1.6f).coerceAtLeast(120f)
                                val stepY = (drawH * 1.8f).coerceAtLeast(120f)
                                var vx = stepX * 0.5f
                                while (vx < visualW) {
                                    var vy = stepY * 0.5f
                                    while (vy < visualH) {
                                        val (px, py) = normalizedToPdfPoint(vx / visualW, vy / visualH, cropBox, pageRot)
                                        cs.saveGraphicsState()
                                        cs.transform(Matrix.getRotateInstance(wmAngleRad, px, py))
                                        cs.drawImage(pdLogo, -drawW / 2f, -drawH / 2f, drawW, drawH)
                                        cs.restoreGraphicsState()
                                        vy += stepY
                                    }
                                    vx += stepX
                                }
                            } else {
                                val (nx, ny) = resolveWatermarkAnchor(options.positionPreset, hasText = options.text.isNotBlank(), isLogo = true)
                                val (px, py) = normalizedToPdfPoint(nx, ny, cropBox, pageRot)
                                cs.saveGraphicsState()
                                cs.transform(Matrix.getRotateInstance(wmAngleRad, px, py))
                                cs.drawImage(pdLogo, -drawW / 2f, -drawH / 2f, drawW, drawH)
                                cs.restoreGraphicsState()
                            }
                        }

                        if (options.text.isNotBlank()) {
                            val safeText = sanitizePdfText(options.text)
                            val textW = (font.getStringWidth(safeText) / 1000f) * fontSize
                            cs.setNonStrokingColor(r, g, b)

                            if (options.isTiledPattern) {
                                val stepX = (visualW * 0.42f).coerceAtLeast(130f)
                                val stepY = (visualH * 0.24f).coerceAtLeast(100f)
                                var vx = stepX * 0.45f
                                while (vx < visualW) {
                                    var vy = stepY * 0.45f
                                    while (vy < visualH) {
                                        val (px, py) = normalizedToPdfPoint(vx / visualW, vy / visualH, cropBox, pageRot)
                                        cs.saveGraphicsState()
                                        cs.beginText()
                                        cs.setFont(font, fontSize)
                                        cs.setTextMatrix(Matrix.getRotateInstance(wmAngleRad, px, py))
                                        cs.newLineAtOffset(-textW / 2f, -fontSize * 0.3f)
                                        cs.showText(safeText)
                                        cs.endText()
                                        cs.restoreGraphicsState()
                                        vy += stepY
                                    }
                                    vx += stepX
                                }
                            } else {
                                val (nx, ny) = resolveWatermarkAnchor(options.positionPreset, hasText = true, isLogo = false, hasLogo = pdLogo != null)
                                val (px, py) = normalizedToPdfPoint(nx, ny, cropBox, pageRot)
                                cs.beginText()
                                cs.setFont(font, fontSize)
                                cs.setTextMatrix(Matrix.getRotateInstance(wmAngleRad, px, py))
                                cs.newLineAtOffset(-textW / 2f, -fontSize * 0.3f)
                                cs.showText(safeText)
                                cs.endText()
                            }
                        }

                        cs.restoreGraphicsState()
                    }
                }
                doc.save(tempFile)
            }
            commitTempFileAtomically(tempFile, outputPdf)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "Vector watermark stamping failed", t)
            tempFile.delete()
            false
        } finally {
            runCatching { logoBitmap?.recycle() }
        }
    }

    private fun resolveWatermarkAnchor(
        preset: String,
        hasText: Boolean,
        isLogo: Boolean,
        hasLogo: Boolean = false
    ): Pair<Float, Float> {
        val base = when (preset.uppercase()) {
            "TOP_LEFT" -> 0.22f to 0.16f
            "TOP_CENTER" -> 0.50f to 0.14f
            "TOP_RIGHT" -> 0.78f to 0.16f
            "BOTTOM_LEFT" -> 0.22f to 0.84f
            "BOTTOM_CENTER" -> 0.50f to 0.86f
            "BOTTOM_RIGHT" -> 0.78f to 0.84f
            else -> 0.50f to 0.50f
        }
        return when {
            isLogo && hasText -> base.first to (base.second - 0.06f).coerceIn(0.08f, 0.92f)
            !isLogo && hasLogo -> base.first to (base.second + 0.09f).coerceIn(0.08f, 0.92f)
            else -> base
        }
    }

    /**
     * Exports annotations & signatures cleanly into PDFBox vector content streams + standard PDF annotations
     * without rasterizing original text layers! Supports rotation & Printed Name / Date Stamp on signatures.
     */
    suspend fun exportAnnotatedPdfVector(
        context: Context,
        sourceFile: File,
        annotations: List<AnnotationEntity>,
        outputFile: File,
        bakeAsVisualContentOnly: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return@withContext false
        PdfBoxInitializer.ensureInitialized(context)

        val tempFile = File(outputFile.parentFile ?: context.cacheDir, ".ann_vec_${System.currentTimeMillis()}.pdf")
        try {
            PDDocument.load(sourceFile).use { doc ->
                if (doc.isEncrypted) return@withContext false

                val grouped = annotations.groupBy { it.pageIndex }
                for ((pageIdx, pageAnns) in grouped) {
                    if (pageIdx !in 0 until doc.numberOfPages) continue
                    val page = doc.getPage(pageIdx)
                    val cropBox = page.cropBox ?: page.mediaBox
                    val pageRot = ((page.rotation % 360) + 360) % 360
                    val visualW = if (pageRot == 90 || pageRot == 270) cropBox.height else cropBox.width
                    val visualH = if (pageRot == 90 || pageRot == 270) cropBox.width else cropBox.height
                    val baseRotRad = when (pageRot) {
                        90 -> Math.toRadians(90.0)
                        180 -> Math.toRadians(180.0)
                        270 -> Math.toRadians(-90.0)
                        else -> 0.0
                    }

                    // Always bake clean vector content streams or add standard editable PDAnnotations
                    if (bakeAsVisualContentOnly) {
                        PDPageContentStream(
                            doc,
                            page,
                            PDPageContentStream.AppendMode.APPEND,
                            true,
                            true
                        ).use { cs ->
                            for (ann in pageAnns) {
                                drawVectorAnnotationInStream(cs, ann, cropBox, pageRot, visualW, visualH, baseRotRad)
                            }
                        }
                    } else {
                        // Add editable PDFBox PDAnnotations where standard PDF types match, and vector appearance for Signatures/Whiteout/Stamps
                        val pageAnnotList = page.annotations
                        val nonNativeAnns = mutableListOf<AnnotationEntity>()
                        for (ann in pageAnns) {
                            val pdColor = colorHexToPdColor(ann.colorHex)
                            when (ann.type) {
                                "STICKY_NOTE" -> {
                                    val (px, py) = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                                    val note = PDAnnotationText().apply {
                                        rectangle = PDRectangle(px - 10f, py - 10f, 20f, 20f)
                                        contents = ann.textContent
                                        titlePopup = "Note"
                                        color = pdColor
                                        setOpen(false)
                                    }
                                    pageAnnotList.add(note)
                                    nonNativeAnns.add(ann)
                                }
                                "RECTANGLE", "CIRCLE" -> {
                                    val sub = if (ann.type == "CIRCLE") {
                                        PDAnnotationSquareCircle.SUB_TYPE_CIRCLE
                                    } else {
                                        PDAnnotationSquareCircle.SUB_TYPE_SQUARE
                                    }
                                    val rect = normalizedRectToPdfRect(
                                        ann.posX,
                                        ann.posY,
                                        (ann.posX + ann.width.coerceAtLeast(0.02f)).coerceAtMost(1f),
                                        (ann.posY + ann.height.coerceAtLeast(0.02f)).coerceAtMost(1f),
                                        cropBox,
                                        pageRot
                                    )
                                    val shape = PDAnnotationSquareCircle(sub).apply {
                                        rectangle = rect
                                        color = pdColor
                                        constantOpacity = ann.opacity.coerceIn(0.15f, 1f)
                                    }
                                    pageAnnotList.add(shape)
                                    nonNativeAnns.add(ann)
                                }
                                "HIGHLIGHT", "UNDERLINE", "STRIKETHROUGH" -> {
                                    val pts = parseNormalizedPoints(ann.pointsJson)
                                    if (pts.isEmpty() && ann.width > 0f && ann.type != "HIGHLIGHT") {
                                        val rect = normalizedRectToPdfRect(
                                            ann.posX,
                                            (ann.posY - 0.01f).coerceAtLeast(0f),
                                            (ann.posX + ann.width).coerceAtMost(1f),
                                            (ann.posY + 0.01f).coerceAtMost(1f),
                                            cropBox,
                                            pageRot
                                        )
                                        val sub = if (ann.type == "UNDERLINE") PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE else PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                                        val markup = PDAnnotationTextMarkup(sub).apply {
                                            rectangle = rect
                                            color = pdColor
                                            constantOpacity = ann.opacity.coerceIn(0.15f, 1f)
                                        }
                                        pageAnnotList.add(markup)
                                    } else if (pts.size >= 2) {
                                        val minX = pts.minOf { it.first }
                                        val maxX = pts.maxOf { it.first }
                                        val minY = pts.minOf { it.second }
                                        val maxY = pts.maxOf { it.second }
                                        val rect = normalizedRectToPdfRect(minX, minY, maxX, maxY, cropBox, pageRot)
                                        val sub = when (ann.type) {
                                            "UNDERLINE" -> PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE
                                            "STRIKETHROUGH" -> PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                                            else -> PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                                        }
                                        val markup = PDAnnotationTextMarkup(sub).apply {
                                            rectangle = rect
                                            color = pdColor
                                            constantOpacity = if (ann.type == "HIGHLIGHT") min(ann.opacity, 0.45f) else ann.opacity.coerceIn(0.15f, 1f)
                                        }
                                        pageAnnotList.add(markup)
                                    }
                                    nonNativeAnns.add(ann)
                                }
                                "PEN" -> {
                                    val pts = parseNormalizedPoints(ann.pointsJson)
                                    if (pts.size >= 2) {
                                        val minX = pts.minOf { it.first }
                                        val maxX = pts.maxOf { it.first }
                                        val minY = pts.minOf { it.second }
                                        val maxY = pts.maxOf { it.second }
                                        val rect = normalizedRectToPdfRect(minX, minY, maxX, maxY, cropBox, pageRot)
                                        val ink = PDAnnotationMarkup().apply {
                                            cosObject.setName(COSName.SUBTYPE, "Ink")
                                            rectangle = rect
                                            color = pdColor
                                        }
                                        val cosPath = COSArray()
                                        for ((nx, ny) in pts) {
                                            val (px, py) = normalizedToPdfPoint(nx, ny, cropBox, pageRot)
                                            cosPath.add(COSFloat(px))
                                            cosPath.add(COSFloat(py))
                                        }
                                        val listArr = COSArray().apply { add(cosPath) }
                                        ink.cosObject.setItem(COSName.INKLIST, listArr)
                                        pageAnnotList.add(ink)
                                    }
                                    nonNativeAnns.add(ann)
                                }
                                "ARROW" -> {
                                    val p1 = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                                    val p2 = normalizedToPdfPoint(ann.posX + ann.width, ann.posY + ann.height, cropBox, pageRot)
                                    val line = PDAnnotationLine().apply {
                                        rectangle = PDRectangle(
                                            min(p1.first, p2.first) - 4f,
                                            min(p1.second, p2.second) - 4f,
                                            kotlin.math.abs(p2.first - p1.first).coerceAtLeast(8f) + 8f,
                                            kotlin.math.abs(p2.second - p1.second).coerceAtLeast(8f) + 8f
                                        )
                                        setLine(floatArrayOf(p1.first, p1.second, p2.first, p2.second))
                                        endPointEndingStyle = PDAnnotationLine.LE_OPEN_ARROW
                                        color = pdColor
                                    }
                                    pageAnnotList.add(line)
                                    nonNativeAnns.add(ann)
                                }
                                else -> nonNativeAnns.add(ann)
                            }
                        }

                        if (nonNativeAnns.isNotEmpty()) {
                            PDPageContentStream(
                                doc,
                                page,
                                PDPageContentStream.AppendMode.APPEND,
                                true,
                                true
                            ).use { cs ->
                                for (ann in nonNativeAnns) {
                                    drawVectorAnnotationInStream(cs, ann, cropBox, pageRot, visualW, visualH, baseRotRad)
                                }
                            }
                        }
                    }
                }
                doc.save(tempFile)
            }
            commitTempFileAtomically(tempFile, outputFile)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "Vector annotation export failed", t)
            tempFile.delete()
            false
        }
    }

    private fun drawVectorAnnotationInStream(
        cs: PDPageContentStream,
        ann: AnnotationEntity,
        cropBox: PDRectangle,
        pageRot: Int,
        visualW: Float,
        visualH: Float,
        baseRotRad: Double
    ) {
        val (r, g, b) = colorHexToRgbInts(ann.colorHex)
        val alpha = if (ann.type == "HIGHLIGHT") min(ann.opacity, 0.45f).coerceIn(0.15f, 0.9f) else ann.opacity.coerceIn(0.15f, 1f)
        val gs = PDExtendedGraphicsState().apply {
            nonStrokingAlphaConstant = alpha
            strokingAlphaConstant = alpha
        }
        cs.saveGraphicsState()
        cs.setGraphicsStateParameters(gs)
        cs.setStrokingColor(r, g, b)
        cs.setNonStrokingColor(r, g, b)

        when (ann.type) {
            "PEN", "HIGHLIGHT", "UNDERLINE", "STRIKETHROUGH" -> {
                val pts = parseNormalizedPoints(ann.pointsJson)
                val lineW = (ann.strokeWidth * 0.45f).coerceIn(0.8f, 24f)
                cs.setLineWidth(lineW)
                cs.setLineCapStyle(1)
                cs.setLineJoinStyle(1)
                if (pts.size >= 2) {
                    val p0 = normalizedToPdfPoint(pts[0].first, pts[0].second, cropBox, pageRot)
                    cs.moveTo(p0.first, p0.second)
                    for (i in 1 until pts.size) {
                        val pi = normalizedToPdfPoint(pts[i].first, pts[i].second, cropBox, pageRot)
                        cs.lineTo(pi.first, pi.second)
                    }
                    cs.stroke()
                } else if ((ann.type == "UNDERLINE" || ann.type == "STRIKETHROUGH") && ann.width > 0f) {
                    val p1 = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                    val p2 = normalizedToPdfPoint((ann.posX + ann.width).coerceAtMost(1f), ann.posY, cropBox, pageRot)
                    cs.moveTo(p1.first, p1.second)
                    cs.lineTo(p2.first, p2.second)
                    cs.stroke()
                }
            }
            "RECTANGLE" -> {
                val lineW = (ann.strokeWidth * 0.45f).coerceIn(1f, 16f)
                cs.setLineWidth(lineW)
                val p1 = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                val p2 = normalizedToPdfPoint((ann.posX + ann.width.coerceAtLeast(0.03f)).coerceAtMost(1f), ann.posY, cropBox, pageRot)
                val p3 = normalizedToPdfPoint((ann.posX + ann.width.coerceAtLeast(0.03f)).coerceAtMost(1f), (ann.posY + ann.height.coerceAtLeast(0.03f)).coerceAtMost(1f), cropBox, pageRot)
                val p4 = normalizedToPdfPoint(ann.posX, (ann.posY + ann.height.coerceAtLeast(0.03f)).coerceAtMost(1f), cropBox, pageRot)
                cs.moveTo(p1.first, p1.second)
                cs.lineTo(p2.first, p2.second)
                cs.lineTo(p3.first, p3.second)
                cs.lineTo(p4.first, p4.second)
                cs.closeAndStroke()
            }
            "CIRCLE" -> {
                val lineW = (ann.strokeWidth * 0.45f).coerceIn(1f, 16f)
                cs.setLineWidth(lineW)
                val wNorm = ann.width.coerceAtLeast(0.03f)
                val hNorm = ann.height.coerceAtLeast(0.03f)
                val cx = (ann.posX + wNorm * 0.5f).coerceIn(0f, 1f)
                val cy = (ann.posY + hNorm * 0.5f).coerceIn(0f, 1f)
                val rx = wNorm * 0.5f
                val ry = hNorm * 0.5f
                val segments = 36
                for (i in 0..segments) {
                    val theta = (2.0 * Math.PI * i) / segments
                    val nx = (cx + rx * cos(theta).toFloat()).coerceIn(0f, 1f)
                    val ny = (cy + ry * sin(theta).toFloat()).coerceIn(0f, 1f)
                    val (px, py) = normalizedToPdfPoint(nx, ny, cropBox, pageRot)
                    if (i == 0) cs.moveTo(px, py) else cs.lineTo(px, py)
                }
                cs.closeAndStroke()
            }
            "ARROW" -> {
                val lineW = (ann.strokeWidth * 0.45f).coerceIn(1.2f, 16f)
                cs.setLineWidth(lineW)
                cs.setLineCapStyle(1)
                val x2Norm = (ann.posX + ann.width).coerceIn(0f, 1f)
                val y2Norm = (ann.posY + ann.height).coerceIn(0f, 1f)
                val p1 = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                val p2 = normalizedToPdfPoint(x2Norm, y2Norm, cropBox, pageRot)
                cs.moveTo(p1.first, p1.second)
                cs.lineTo(p2.first, p2.second)
                cs.stroke()

                val angle = atan2((p2.second - p1.second).toDouble(), (p2.first - p1.first).toDouble())
                val headLen = (10f + lineW * 1.5f)
                val wing = Math.toRadians(28.0)
                val wx1 = p2.first - (headLen * cos(angle - wing)).toFloat()
                val wy1 = p2.second - (headLen * sin(angle - wing)).toFloat()
                val wx2 = p2.first - (headLen * cos(angle + wing)).toFloat()
                val wy2 = p2.second - (headLen * sin(angle + wing)).toFloat()
                cs.moveTo(wx1, wy1)
                cs.lineTo(p2.first, p2.second)
                cs.lineTo(wx2, wy2)
                cs.stroke()
            }
            "STICKY_NOTE" -> {
                val (px, py) = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                cs.setNonStrokingColor(245, 158, 11)
                cs.addRect(px - 8f, py - 8f, 16f, 16f)
                cs.fill()
                if (ann.textContent.isNotBlank()) {
                    cs.setNonStrokingColor(15, 23, 42)
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    cs.setTextMatrix(Matrix.getRotateInstance(baseRotRad, px + 12f, py))
                    cs.showText(sanitizePdfText(ann.textContent.take(64)))
                    cs.endText()
                }
            }
            "STAMP" -> {
                val (px, py) = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                cs.setLineWidth(1.8f)
                cs.saveGraphicsState()
                cs.transform(Matrix.getRotateInstance(baseRotRad, px, py))
                cs.addRect(-52f, -14f, 104f, 28f)
                cs.stroke()
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 12f)
                cs.newLineAtOffset(-40f, -4f)
                cs.showText(sanitizePdfText(ann.textContent.take(20)))
                cs.endText()
                cs.restoreGraphicsState()
            }
            "TEXT_BOX", "FORM_FIELD" -> {
                val (px, py) = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                val fSize = (if (ann.strokeWidth > 6f) ann.strokeWidth * 0.72f else 11f).coerceIn(7f, 36f)
                if (ann.width > 0f && ann.height > 0f) {
                    val rw = ann.width * visualW
                    val rh = ann.height * visualH
                    cs.saveGraphicsState()
                    cs.transform(Matrix.getRotateInstance(baseRotRad, px, py))
                    cs.setNonStrokingColor(255, 255, 255)
                    cs.addRect(0f, -rh * 0.8f, rw, rh)
                    cs.fill()
                    cs.restoreGraphicsState()
                }
                cs.setNonStrokingColor(r, g, b)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, fSize)
                cs.setTextMatrix(Matrix.getRotateInstance(baseRotRad, px, py))
                cs.showText(sanitizePdfText(ann.textContent))
                cs.endText()
            }
            "WHITEOUT", "REDACT" -> {
                val wNorm = if (ann.width > 0f) ann.width else 0.25f
                val hNorm = if (ann.height > 0f) ann.height else 0.04f
                val p1 = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                val p3 = normalizedToPdfPoint((ann.posX + wNorm).coerceAtMost(1f), (ann.posY + hNorm).coerceAtMost(1f), cropBox, pageRot)
                val rx = min(p1.first, p3.first)
                val ry = min(p1.second, p3.second)
                val rw = kotlin.math.abs(p3.first - p1.first).coerceAtLeast(8f)
                val rh = kotlin.math.abs(p3.second - p1.second).coerceAtLeast(8f)
                if (ann.type == "REDACT") cs.setNonStrokingColor(0, 0, 0) else cs.setNonStrokingColor(255, 255, 255)
                cs.addRect(rx, ry, rw, rh)
                cs.fill()
                if (ann.textContent.isNotBlank()) {
                    cs.setNonStrokingColor(r, g, b)
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 10f)
                    cs.setTextMatrix(Matrix.getRotateInstance(baseRotRad, rx + 4f, ry + rh * 0.3f))
                    cs.showText(sanitizePdfText(ann.textContent))
                    cs.endText()
                }
            }
            "SIGNATURE", "TYPED_SIGNATURE" -> {
                val meta = parseSignatureMetadata(ann.extraData)
                val sigRotRad = baseRotRad + Math.toRadians(-meta.rotationDegrees.toDouble())
                if (ann.textContent.isNotBlank()) {
                    val (px, py) = normalizedToPdfPoint(ann.posX, ann.posY, cropBox, pageRot)
                    val fSize = (if (ann.strokeWidth > 10f) ann.strokeWidth * 0.72f else 18f).coerceIn(10f, 48f)
                    val safeSig = sanitizePdfText(ann.textContent)
                    val textW = (PDType1Font.HELVETICA_OBLIQUE.getStringWidth(safeSig) / 1000f) * fSize
                    cs.saveGraphicsState()
                    cs.transform(Matrix.getRotateInstance(sigRotRad, px, py))
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD_OBLIQUE, fSize)
                    cs.showText(safeSig)
                    cs.endText()
                    cs.setLineWidth(1.5f)
                    cs.moveTo(-2f, -4f)
                    cs.lineTo(textW + 6f, -4f)
                    cs.stroke()
                    drawSignatureCompanionMeta(cs, meta, 0f, -14f)
                    cs.restoreGraphicsState()
                } else if (ann.pointsJson.isNotBlank()) {
                    val wPts = (if (ann.width > 0.05f) ann.width else 0.30f) * visualW
                    val hPts = (if (ann.height > 0.03f) ann.height else 0.12f) * visualH
                    val centerNormX = (ann.posX + (if (ann.width > 0.05f) ann.width else 0.30f) * 0.5f).coerceIn(0f, 1f)
                    val centerNormY = (ann.posY + (if (ann.height > 0.03f) ann.height else 0.12f) * 0.5f).coerceIn(0f, 1f)
                    val (cx, cy) = normalizedToPdfPoint(centerNormX, centerNormY, cropBox, pageRot)
                    cs.saveGraphicsState()
                    cs.transform(Matrix.getRotateInstance(sigRotRad, cx, cy))
                    cs.setLineWidth(1.8f)
                    cs.setLineCapStyle(1)
                    cs.setLineJoinStyle(1)
                    try {
                        val strokes = JSONArray(ann.pointsJson)
                        for (s in 0 until strokes.length()) {
                            val strokeArr = strokes.getJSONArray(s)
                            if (strokeArr.length() == 0) continue
                            for (p in 0 until strokeArr.length()) {
                                val pt = strokeArr.getJSONObject(p)
                                val sx = (pt.getDouble("x").toFloat() - 0.5f) * wPts
                                val sy = (0.5f - pt.getDouble("y").toFloat()) * hPts
                                if (p == 0) cs.moveTo(sx, sy) else cs.lineTo(sx, sy)
                            }
                            cs.stroke()
                        }
                    } catch (_: Exception) {}
                    drawSignatureCompanionMeta(cs, meta, -wPts * 0.5f, -hPts * 0.5f - 10f)
                    cs.restoreGraphicsState()
                }
            }
        }
        cs.restoreGraphicsState()
    }

    private fun drawSignatureCompanionMeta(
        cs: PDPageContentStream,
        meta: SignatureMetadata,
        offsetX: Float,
        offsetY: Float
    ) {
        val parts = listOfNotNull(
            meta.printedName.takeIf { it.isNotBlank() },
            meta.dateStamp.takeIf { it.isNotBlank() }
        )
        if (parts.isEmpty()) return
        val label = sanitizePdfText(parts.joinToString(" • "))
        cs.setNonStrokingColor(51, 65, 85)
        cs.beginText()
        cs.setFont(PDType1Font.HELVETICA, 8f)
        cs.newLineAtOffset(offsetX, offsetY)
        cs.showText(label)
        cs.endText()
    }

    private fun parseNormalizedPoints(pointsJson: String): List<Pair<Float, Float>> {
        if (pointsJson.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(pointsJson)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                o.optDouble("x", 0.0).toFloat() to o.optDouble("y", 0.0).toFloat()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun colorHexToRgbInts(colorHex: Long): Triple<Int, Int, Int> {
        val r = ((colorHex shr 16) and 0xFFL).toInt().coerceIn(0, 255)
        val g = ((colorHex shr 8) and 0xFFL).toInt().coerceIn(0, 255)
        val b = (colorHex and 0xFFL).toInt().coerceIn(0, 255)
        return Triple(r, g, b)
    }

    private fun colorHexToPdColor(colorHex: Long): PDColor {
        val (r, g, b) = colorHexToRgbInts(colorHex)
        return PDColor(floatArrayOf(r / 255f, g / 255f, b / 255f), PDDeviceRGB.INSTANCE)
    }

    internal fun sanitizePdfText(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                ch.code in 32..126 -> sb.append(ch)
                ch == '\u2713' || ch == '\u2714' -> sb.append('X')
                ch in '\u00A0'..'\u00FF' -> sb.append(ch)
                else -> sb.append(' ')
            }
        }
        return sb.toString().ifBlank { " " }
    }
}
