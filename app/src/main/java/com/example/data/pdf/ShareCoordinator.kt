package com.example.data.pdf

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.example.data.local.AnnotationEntity
import com.example.data.local.DocumentEntity
import com.example.data.local.StorageRenameCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

/**
 * Rebuilt sharing subsystem fixing the `editingDocument.pdf` / `Edited_<ts>_<ts>` bug.
 * Decouples internal working files from staged user-facing share filenames so Android's
 * FileProvider URI, ClipData, OpenableColumns.DISPLAY_NAME, and MIME type reflect the
 * exact user-visible or custom filename cleanly across WhatsApp, Gmail, Drive, etc.
 */
object ShareCoordinator {

    enum class ShareOption {
        PDF_ORIGINAL_NAME,
        TXT_PLAIN,
        IMAGE_PNG,
        DOCX_WORD,
        PDF_CUSTOM_NAME
    }

    data class PreparedShare(
        val stagedFile: File,
        val contentUri: Uri,
        val mimeType: String,
        val displayName: String
    )

    private const val STAGING_DIR_NAME = "share_staging"
    private const val MAX_STAGE_AGE_MS = 2 * 60 * 60 * 1000L // 2 hours
    private const val MAX_IMAGE_SHARE_DIM_PX = 2048f

    fun cleanupExpiredStaging(context: Context, maxAgeMs: Long = MAX_STAGE_AGE_MS) {
        val stagingRoot = File(context.cacheDir, STAGING_DIR_NAME)
        if (!stagingRoot.exists()) return
        val cutoff = System.currentTimeMillis() - maxAgeMs
        stagingRoot.listFiles()?.forEach { child ->
            if (child.lastModified() < cutoff) {
                child.deleteRecursively()
            }
        }
    }

    suspend fun prepareShare(
        context: Context,
        doc: DocumentEntity,
        option: ShareOption,
        annotations: List<AnnotationEntity>,
        activeWatermark: DocumentConverterEngine.WatermarkOptions?,
        customPdfName: String? = null,
        pageIndex: Int = 0,
        sessionPassword: String? = null,
        decryptedSessionFile: File? = null
    ): Result<PreparedShare> {
        val isTxt = doc.filePath.endsWith(".txt", ignoreCase = true) ||
            doc.title.endsWith(".txt", ignoreCase = true)
        return prepareShareForFile(
            context = context,
            filePath = doc.filePath,
            uriCandidates = listOf(doc.uriString, doc.sourceUri),
            displayTitle = doc.title,
            isPdf = !isTxt,
            option = option,
            annotations = annotations,
            activeWatermark = activeWatermark,
            customName = customPdfName,
            pageIndex = pageIndex,
            sessionPassword = sessionPassword,
            decryptedSessionFile = decryptedSessionFile
        )
    }

    suspend fun prepareShareForFile(
        context: Context,
        filePath: String,
        uriCandidates: List<String>,
        displayTitle: String,
        isPdf: Boolean,
        option: ShareOption,
        annotations: List<AnnotationEntity> = emptyList(),
        activeWatermark: DocumentConverterEngine.WatermarkOptions? = null,
        customName: String? = null,
        pageIndex: Int = 0,
        sessionPassword: String? = null,
        decryptedSessionFile: File? = null
    ): Result<PreparedShare> = withContext(Dispatchers.IO) {
        cleanupExpiredStaging(context)

        val token = UUID.randomUUID().toString().replace("-", "").take(8)
        val stagingDir = File(File(context.cacheDir, STAGING_DIR_NAME), token).apply { mkdirs() }
        var tempSourceCopy: File? = null

        val directFile = filePath.takeIf { it.isNotBlank() }?.let { File(it) }
        val sourceFile = if (directFile != null && directFile.exists() && directFile.length() > 0L && directFile.canRead()) {
            directFile
        } else {
            val fallbackExt = if (isPdf) "pdf" else "txt"
            val copied = copyFromUriCandidates(context, uriCandidates, File(stagingDir, ".src_fallback.$fallbackExt"))
            tempSourceCopy = copied
            copied
        }

        if (sourceFile == null || !sourceFile.exists() || sourceFile.length() == 0L) {
            stagingDir.deleteRecursively()
            return@withContext Result.failure(
                IllegalStateException("Source document file does not exist or cannot be read.")
            )
        }

        val strippedTitle = stripKnownExtension(displayTitle)
        val cleanBaseName = StorageRenameCoordinator.sanitizeForStorageFileName(strippedTitle, fallback = "Document")

        val isSourceEncrypted = isPdf && PdfEncryptionDetector.detectProtection(context, sourceFile).let {
            it == PdfEncryptionDetector.ProtectionStatus.PASSWORD_REQUIRED ||
                it == PdfEncryptionDetector.ProtectionStatus.OWNER_RESTRICTED_ONLY
        }
        val effectiveDerivedSource = if (
            isSourceEncrypted && decryptedSessionFile != null &&
            decryptedSessionFile.exists() && decryptedSessionFile.length() > 0L
        ) {
            decryptedSessionFile
        } else {
            sourceFile
        }

        return@withContext try {
            when (option) {
                ShareOption.PDF_ORIGINAL_NAME -> {
                    if (isPdf) {
                        val fileName = "$cleanBaseName.pdf"
                        val stagedFile = File(stagingDir, fileName)
                        val ok = if (isSourceEncrypted && annotations.isEmpty() && activeWatermark == null) {
                            // Keep original encrypted bytes completely untouched
                            copyFile(sourceFile, stagedFile)
                            stagedFile.exists() && stagedFile.length() > 0L
                        } else if (isSourceEncrypted && sessionPassword.isNullOrEmpty() && decryptedSessionFile == null) {
                            return@withContext Result.failure(
                                IllegalStateException("Unlock this protected PDF before applying annotations or watermarks.")
                            )
                        } else {
                            writePdfForShare(context, effectiveDerivedSource, stagedFile, annotations, activeWatermark)
                        }
                        if (!ok || !stagedFile.exists() || stagedFile.length() == 0L) {
                            return@withContext Result.failure(IllegalStateException("Failed to prepare PDF for sharing."))
                        }
                        Result.success(buildPrepared(context, stagedFile, "application/pdf", fileName))
                    } else {
                        val fileName = "$cleanBaseName.txt"
                        val stagedFile = File(stagingDir, fileName)
                        copyFile(sourceFile, stagedFile)
                        if (!stagedFile.exists() || stagedFile.length() == 0L) {
                            return@withContext Result.failure(IllegalStateException("Failed to prepare text document for sharing."))
                        }
                        Result.success(buildPrepared(context, stagedFile, "text/plain", fileName))
                    }
                }

                ShareOption.PDF_CUSTOM_NAME -> {
                    val cleanedInput = if (!isPdf) {
                        stripKnownExtension(customName.orEmpty())
                    } else {
                        customName.orEmpty()
                    }
                    val validation = StorageRenameCoordinator.validateFileName(cleanedInput)
                    if (validation is StorageRenameCoordinator.ValidationResult.Invalid) {
                        return@withContext Result.failure(IllegalArgumentException(validation.reason))
                    }
                    val valid = validation as StorageRenameCoordinator.ValidationResult.Valid
                    if (isPdf) {
                        val targetName = valid.fullFileName
                        val stagedFile = File(stagingDir, targetName)
                        val ok = if (isSourceEncrypted && annotations.isEmpty() && activeWatermark == null) {
                            copyFile(sourceFile, stagedFile)
                            stagedFile.exists() && stagedFile.length() > 0L
                        } else if (isSourceEncrypted && sessionPassword.isNullOrEmpty() && decryptedSessionFile == null) {
                            return@withContext Result.failure(
                                IllegalStateException("Unlock this protected PDF before applying annotations or watermarks.")
                            )
                        } else {
                            writePdfForShare(context, effectiveDerivedSource, stagedFile, annotations, activeWatermark)
                        }
                        if (!ok || !stagedFile.exists() || stagedFile.length() == 0L) {
                            return@withContext Result.failure(IllegalStateException("Failed to prepare custom-named PDF for sharing."))
                        }
                        Result.success(buildPrepared(context, stagedFile, "application/pdf", targetName))
                    } else {
                        val base = stripKnownExtension(valid.fullFileName)
                        val targetName = "$base.txt"
                        val stagedFile = File(stagingDir, targetName)
                        copyFile(sourceFile, stagedFile)
                        if (!stagedFile.exists() || stagedFile.length() == 0L) {
                            return@withContext Result.failure(IllegalStateException("Failed to prepare custom-named text file for sharing."))
                        }
                        Result.success(buildPrepared(context, stagedFile, "text/plain", targetName))
                    }
                }

                ShareOption.TXT_PLAIN -> {
                    val fileName = "$cleanBaseName.txt"
                    val stagedFile = File(stagingDir, fileName)
                    if (isPdf) {
                        val ok = DocumentConverterEngine.convertPdfToTxt(
                            pdfFile = effectiveDerivedSource,
                            outputTxtFile = stagedFile,
                            docTitle = cleanBaseName,
                            context = context
                        )
                        if (!ok || !stagedFile.exists() || stagedFile.length() == 0L) {
                            return@withContext Result.failure(IllegalStateException("Failed to extract plain text (.txt) from PDF."))
                        }
                    } else {
                        copyFile(sourceFile, stagedFile)
                        if (!stagedFile.exists() || stagedFile.length() == 0L) {
                            return@withContext Result.failure(IllegalStateException("Failed to prepare text file for sharing."))
                        }
                    }
                    Result.success(buildPrepared(context, stagedFile, "text/plain", fileName))
                }

                ShareOption.IMAGE_PNG -> {
                    if (!isPdf) {
                        return@withContext Result.failure(IllegalArgumentException("Share as Image is available for PDF documents."))
                    }
                    val pageSuffix = if (pageIndex > 0) "_page_${pageIndex + 1}" else ""
                    val fileName = "${cleanBaseName}${pageSuffix}.png"
                    val stagedFile = File(stagingDir, fileName)
                    val renderSource: File
                    var tempExportedPdf: File? = null
                    val renderPass: String? = if (effectiveDerivedSource == sourceFile && isSourceEncrypted) sessionPassword else null
                    if (annotations.isNotEmpty() || activeWatermark != null) {
                        val tmp = File(context.noBackupFilesDir, "protected_session/.tmp_img_${System.nanoTime()}.pdf")
                        tmp.parentFile?.mkdirs()
                        val exported = writePdfForShare(context, effectiveDerivedSource, tmp, annotations, activeWatermark)
                        renderSource = if (exported && tmp.exists() && tmp.length() > 0L) tmp else effectiveDerivedSource
                        tempExportedPdf = tmp
                    } else {
                        renderSource = effectiveDerivedSource
                    }
                    val ok = try {
                        renderPdfPageToPng(renderSource, pageIndex, stagedFile, renderPass)
                    } finally {
                        PdfSecurityEngine.bestEffortOverwriteAndDelete(tempExportedPdf)
                    }
                    if (!ok || !stagedFile.exists() || stagedFile.length() == 0L) {
                        return@withContext Result.failure(IllegalStateException("Failed to render PDF page as PNG image."))
                    }
                    Result.success(buildPrepared(context, stagedFile, "image/png", fileName))
                }

                ShareOption.DOCX_WORD -> {
                    if (!isPdf) {
                        return@withContext Result.failure(IllegalArgumentException("Share as DOCX is available for PDF documents."))
                    }
                    val fileName = "$cleanBaseName.docx"
                    val stagedFile = File(stagingDir, fileName)
                    val ok = DocumentConverterEngine.convertPdfToWord(
                        context = context,
                        pdfFile = effectiveDerivedSource,
                        outputDocxFile = stagedFile,
                        docTitle = cleanBaseName
                    )
                    if (!ok || !stagedFile.exists() || stagedFile.length() == 0L) {
                        return@withContext Result.failure(IllegalStateException("Failed to generate Word (.docx) file from PDF."))
                    }
                    Result.success(
                        buildPrepared(
                            context,
                            stagedFile,
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            fileName
                        )
                    )
                }
            }
        } catch (e: Exception) {
            stagingDir.deleteRecursively()
            Result.failure(e)
        } finally {
            tempSourceCopy?.delete()
        }
    }

    fun buildShareIntent(context: Context, prepared: PreparedShare): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = prepared.mimeType
            putExtra(Intent.EXTRA_STREAM, prepared.contentUri)
            putExtra(Intent.EXTRA_SUBJECT, prepared.displayName)
            putExtra(Intent.EXTRA_TITLE, prepared.displayName)
            clipData = ClipData.newUri(context.contentResolver, prepared.displayName, prepared.contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share ${prepared.displayName}").apply {
            clipData = sendIntent.clipData
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun buildPrepared(
        context: Context,
        stagedFile: File,
        mimeType: String,
        displayName: String
    ): PreparedShare {
        val authority = "${context.packageName}.fileprovider"
        // Use the 4-argument overload so OpenableColumns.DISPLAY_NAME always reflects the exact
        // custom filename in WhatsApp, Telegram, Gmail, Drive, and Nearby Share.
        val contentUri = try {
            FileProvider.getUriForFile(context, authority, stagedFile, displayName)
        } catch (_: Throwable) {
            FileProvider.getUriForFile(context, authority, stagedFile)
        }
        return PreparedShare(
            stagedFile = stagedFile,
            contentUri = contentUri,
            mimeType = mimeType,
            displayName = displayName
        )
    }

    private fun stripKnownExtension(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.endsWith(".pdf", ignoreCase = true) -> trimmed.dropLast(4)
            trimmed.endsWith(".txt", ignoreCase = true) -> trimmed.dropLast(4)
            else -> trimmed
        }.trim()
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output)
            }
        }
    }

    private fun copyFromUriCandidates(
        context: Context,
        uriCandidates: List<String>,
        destination: File
    ): File? {
        for (raw in uriCandidates) {
            if (raw.isBlank()) continue
            val uri = try { Uri.parse(raw) } catch (_: Exception) { continue }
            val scheme = uri.scheme?.lowercase() ?: continue
            if (scheme != "content" && scheme != "file") continue
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destination).use { output ->
                        input.copyTo(output)
                    }
                }
                if (destination.exists() && destination.length() > 0L) {
                    return destination
                }
            } catch (_: Exception) {
                destination.delete()
            }
        }
        return null
    }

    private fun renderPdfPageToPng(
        pdfFile: File,
        pageIndex: Int,
        outputPngFile: File,
        password: String? = null
    ): Boolean {
        var adapter: PdfRendererAdapter? = null
        var bitmap: Bitmap? = null
        return try {
            adapter = PdfRendererAdapter.open(pdfFile, password = password)
            if (adapter.pageCount <= 0) return false
            val safeIndex = pageIndex.coerceIn(0, adapter.pageCount - 1)
            val (rawW, rawH) = adapter.getPageSize(safeIndex)
            val baseW = rawW.coerceAtLeast(1).toFloat()
            val baseH = rawH.coerceAtLeast(1).toFloat()
            val scale = 2.0f.coerceAtMost(
                minOf(MAX_IMAGE_SHARE_DIM_PX / baseW, MAX_IMAGE_SHARE_DIM_PX / baseH)
            )
            val outW = (baseW * scale).toInt().coerceAtLeast(1)
            val outH = (baseH * scale).toInt().coerceAtLeast(1)
            bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
            }
            adapter.renderPage(safeIndex, bitmap!!)
            FileOutputStream(outputPngFile).use { out ->
                bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            outputPngFile.exists() && outputPngFile.length() > 0L
        } catch (_: Exception) {
            outputPngFile.delete()
            false
        } finally {
            bitmap?.recycle()
            try { adapter?.close() } catch (_: Exception) {}
        }
    }

    private suspend fun writePdfForShare(
        context: Context,
        sourceFile: File,
        stagedFile: File,
        annotations: List<AnnotationEntity>,
        activeWatermark: DocumentConverterEngine.WatermarkOptions?
    ): Boolean {
        val hasAnnotations = annotations.isNotEmpty()
        val hasWatermark = activeWatermark != null

        // Fast path: unmodified document — preserve original PDF bytes cleanly without re-rasterizing
        if (!hasAnnotations && !hasWatermark) {
            copyFile(sourceFile, stagedFile)
            return stagedFile.exists() && stagedFile.length() > 0L
        }

        if (hasAnnotations && !hasWatermark) {
            return PdfExportEngine.exportAnnotatedPdf(context, sourceFile, annotations, stagedFile)
        }

        if (!hasAnnotations && hasWatermark) {
            return DocumentConverterEngine.stampWatermarkOnPdf(sourceFile, stagedFile, activeWatermark!!, context)
        }

        val tempAnnotated = File(stagedFile.parentFile, ".tmp_annotated.pdf")
        return try {
            val annOk = PdfExportEngine.exportAnnotatedPdf(context, sourceFile, annotations, tempAnnotated)
            if (!annOk) return false
            DocumentConverterEngine.stampWatermarkOnPdf(tempAnnotated, stagedFile, activeWatermark!!, context)
        } finally {
            tempAnnotated.delete()
        }
    }
}
