package com.example.data.pdf

import android.content.Context
import android.util.Xml
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 100% Local PDF Security (Granular AES-128 / AES-256 Owner & User Permissions,
 * Security Inspector) and Full Info + XMP Metadata Inspector / Privacy Scrubber.
 * Powered by Apache PDFBox on-device.
 */
object PdfSecurityEngine {

    data class PermissionOptions(
        val allowPrinting: Boolean = true,
        val allowPrintingFaithful: Boolean = true,
        val allowCopying: Boolean = false,
        val allowModifyingContent: Boolean = false,
        val allowModifyAnnotations: Boolean = false,
        val allowFillInForms: Boolean = false,
        val allowAssembleDocument: Boolean = false,
        val allowAccessibility: Boolean = true,
        val keyLengthBits: Int = 256
    )

    data class PdfMetadataInfo(
        val title: String,
        val author: String,
        val subject: String,
        val keywords: String,
        val creator: String,
        val producer: String,
        val pageCount: Int,
        val isEncrypted: Boolean,
        val creationDate: String = "",
        val modificationDate: String = "",
        val hasXmpMetadata: Boolean = false,
        val xmpByteCount: Int = 0
    )

    data class SecurityInspectionResult(
        val fileName: String,
        val pageCount: Int,
        val isEncrypted: Boolean,
        val unlockedWithPassword: Boolean,
        val requiresPasswordToOpen: Boolean,
        val encryptionKeyBits: Int?,
        val canPrint: Boolean,
        val canPrintFaithful: Boolean,
        val canExtractContent: Boolean,
        val canModify: Boolean,
        val canModifyAnnotations: Boolean,
        val canFillInForm: Boolean,
        val canAssembleDocument: Boolean,
        val canExtractForAccessibility: Boolean,
        val title: String,
        val author: String,
        val subject: String,
        val keywords: String,
        val creator: String,
        val producer: String,
        val creationDate: String,
        val modificationDate: String,
        val trapped: String,
        val hasXmpMetadata: Boolean,
        val xmpByteCount: Int,
        val xmpFields: Map<String, String>,
        val annotationCount: Int,
        val acroFormFieldCount: Int
    )

    data class ScrubResult(
        val outputFile: File,
        val infoCleared: Boolean,
        val xmpCleared: Boolean,
        val verifiedClean: Boolean
    )

    suspend fun encryptPdf(
        context: Context,
        sourceFile: File,
        outputFile: File,
        userPassword: String,
        ownerPassword: String = userPassword,
        allowPrinting: Boolean = true,
        allowCopying: Boolean = false,
        keyLengthBits: Int = 256
    ): Result<File> = encryptPdf(
        context = context,
        sourceFile = sourceFile,
        outputFile = outputFile,
        userPassword = userPassword,
        ownerPassword = ownerPassword,
        permissions = PermissionOptions(
            allowPrinting = allowPrinting,
            allowPrintingFaithful = allowPrinting,
            allowCopying = allowCopying,
            keyLengthBits = keyLengthBits
        )
    )

    suspend fun encryptPdf(
        context: Context,
        sourceFile: File,
        outputFile: File,
        userPassword: String,
        ownerPassword: String = userPassword,
        permissions: PermissionOptions
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("Source PDF file does not exist."))
        }
        if (userPassword.isBlank() && ownerPassword.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Enter an Open or Owner password."))
        }
        PdfBoxInitializer.ensureInitialized(context)
        val tmpFile = File(outputFile.parentFile ?: context.cacheDir, ".enc_tmp_${System.currentTimeMillis()}.pdf")
        return@withContext try {
            PDDocument.load(sourceFile).use { doc ->
                if (doc.isEncrypted) {
                    return@use Result.failure(IllegalStateException("PDF is already password-protected. Unlock it first."))
                }
                val accessPermission = AccessPermission().apply {
                    setCanPrint(permissions.allowPrinting)
                    setCanPrintDegraded(permissions.allowPrinting)
                    setCanPrintFaithful(permissions.allowPrinting && permissions.allowPrintingFaithful)
                    setCanExtractContent(permissions.allowCopying)
                    setCanExtractForAccessibility(permissions.allowAccessibility)
                    setCanModify(permissions.allowModifyingContent)
                    setCanModifyAnnotations(permissions.allowModifyAnnotations)
                    setCanFillInForm(permissions.allowFillInForms)
                    setCanAssembleDocument(permissions.allowAssembleDocument)
                }
                val validKeyLen = if (permissions.keyLengthBits == 128) 128 else 256
                val effectiveOwner = ownerPassword.ifBlank { userPassword }
                val policy = StandardProtectionPolicy(effectiveOwner, userPassword, accessPermission).apply {
                    encryptionKeyLength = validKeyLen
                }
                doc.protect(policy)
                doc.save(tmpFile)
                outputFile.parentFile?.mkdirs()
                if (outputFile.exists()) outputFile.delete()
                if (!tmpFile.renameTo(outputFile)) {
                    tmpFile.copyTo(outputFile, overwrite = true)
                    tmpFile.delete()
                }
                Result.success(outputFile)
            }
        } catch (e: Exception) {
            tmpFile.delete()
            Result.failure(e)
        }
    }

    suspend fun decryptPdf(
        context: Context,
        sourceFile: File,
        password: String,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("Source PDF file does not exist."))
        }
        PdfBoxInitializer.ensureInitialized(context)
        val tmpFile = File(outputFile.parentFile ?: context.cacheDir, ".dec_tmp_${System.currentTimeMillis()}.pdf")
        return@withContext try {
            PDDocument.load(sourceFile, password).use { doc ->
                doc.isAllSecurityToBeRemoved = true
                doc.save(tmpFile)
                outputFile.parentFile?.mkdirs()
                if (outputFile.exists()) outputFile.delete()
                if (!tmpFile.renameTo(outputFile)) {
                    tmpFile.copyTo(outputFile, overwrite = true)
                    tmpFile.delete()
                }
                Result.success(outputFile)
            }
        } catch (_: InvalidPasswordException) {
            tmpFile.delete()
            Result.failure(IllegalArgumentException("Incorrect password for this PDF."))
        } catch (e: Exception) {
            tmpFile.delete()
            Result.failure(e)
        }
    }

    suspend fun readMetadata(
        context: Context,
        file: File,
        password: String = ""
    ): Result<PdfMetadataInfo> = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("PDF file does not exist."))
        }
        PdfBoxInitializer.ensureInitialized(context)
        return@withContext try {
            PDDocument.load(file, password).use { doc ->
                val info = doc.documentInformation
                val xmpBytes = runCatching { doc.documentCatalog.metadata?.toByteArray() }.getOrNull()
                Result.success(
                    PdfMetadataInfo(
                        title = info.title.orEmpty(),
                        author = info.author.orEmpty(),
                        subject = info.subject.orEmpty(),
                        keywords = info.keywords.orEmpty(),
                        creator = info.creator.orEmpty(),
                        producer = info.producer.orEmpty(),
                        pageCount = doc.numberOfPages,
                        isEncrypted = doc.isEncrypted,
                        creationDate = formatPdfDate(info.creationDate),
                        modificationDate = formatPdfDate(info.modificationDate),
                        hasXmpMetadata = doc.documentCatalog.metadata != null,
                        xmpByteCount = xmpBytes?.size ?: 0
                    )
                )
            }
        } catch (_: InvalidPasswordException) {
            Result.success(
                PdfMetadataInfo(
                    title = file.nameWithoutExtension,
                    author = "",
                    subject = "",
                    keywords = "",
                    creator = "",
                    producer = "",
                    pageCount = 0,
                    isEncrypted = true
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun inspectPdfSecurity(
        context: Context,
        file: File,
        password: String = ""
    ): Result<SecurityInspectionResult> = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("PDF file does not exist."))
        }
        PdfBoxInitializer.ensureInitialized(context)
        return@withContext try {
            PDDocument.load(file, password).use { doc ->
                val ap = doc.currentAccessPermission ?: AccessPermission()
                val info = doc.documentInformation ?: PDDocumentInformation()
                val xmpStream = doc.documentCatalog.metadata
                val xmpBytes = runCatching { xmpStream?.toByteArray() }.getOrNull()
                val xmpFields = if (xmpBytes != null && xmpBytes.isNotEmpty()) {
                    parseXmpFieldsSafe(xmpBytes)
                } else {
                    emptyMap()
                }
                val keyBits = if (doc.isEncrypted) {
                    runCatching { doc.encryption?.length }.getOrNull()
                } else {
                    null
                }
                val annCount = (0 until doc.numberOfPages).sumOf { idx ->
                    runCatching { doc.getPage(idx).annotations.size }.getOrDefault(0)
                }
                val formCount = runCatching { doc.documentCatalog.acroForm?.fields?.size ?: 0 }.getOrDefault(0)

                Result.success(
                    SecurityInspectionResult(
                        fileName = file.name,
                        pageCount = doc.numberOfPages,
                        isEncrypted = doc.isEncrypted,
                        unlockedWithPassword = doc.isEncrypted,
                        requiresPasswordToOpen = false,
                        encryptionKeyBits = keyBits,
                        canPrint = ap.canPrint(),
                        canPrintFaithful = ap.canPrintFaithful(),
                        canExtractContent = ap.canExtractContent(),
                        canModify = ap.canModify(),
                        canModifyAnnotations = ap.canModifyAnnotations(),
                        canFillInForm = ap.canFillInForm(),
                        canAssembleDocument = ap.canAssembleDocument(),
                        canExtractForAccessibility = ap.canExtractForAccessibility(),
                        title = info.title.orEmpty(),
                        author = info.author.orEmpty(),
                        subject = info.subject.orEmpty(),
                        keywords = info.keywords.orEmpty(),
                        creator = info.creator.orEmpty(),
                        producer = info.producer.orEmpty(),
                        creationDate = formatPdfDate(info.creationDate),
                        modificationDate = formatPdfDate(info.modificationDate),
                        trapped = info.trapped.orEmpty(),
                        hasXmpMetadata = xmpStream != null,
                        xmpByteCount = xmpBytes?.size ?: 0,
                        xmpFields = xmpFields,
                        annotationCount = annCount,
                        acroFormFieldCount = formCount
                    )
                )
            }
        } catch (_: InvalidPasswordException) {
            Result.success(
                SecurityInspectionResult(
                    fileName = file.name,
                    pageCount = 0,
                    isEncrypted = true,
                    unlockedWithPassword = false,
                    requiresPasswordToOpen = true,
                    encryptionKeyBits = null,
                    canPrint = false,
                    canPrintFaithful = false,
                    canExtractContent = false,
                    canModify = false,
                    canModifyAnnotations = false,
                    canFillInForm = false,
                    canAssembleDocument = false,
                    canExtractForAccessibility = false,
                    title = "",
                    author = "",
                    subject = "",
                    keywords = "",
                    creator = "",
                    producer = "",
                    creationDate = "",
                    modificationDate = "",
                    trapped = "",
                    hasXmpMetadata = false,
                    xmpByteCount = 0,
                    xmpFields = emptyMap(),
                    annotationCount = 0,
                    acroFormFieldCount = 0
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateMetadata(
        context: Context,
        sourceFile: File,
        outputFile: File,
        title: String,
        author: String,
        subject: String,
        keywords: String
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("Source PDF file does not exist."))
        }
        PdfBoxInitializer.ensureInitialized(context)
        val tmpFile = File(outputFile.parentFile ?: context.cacheDir, ".meta_tmp_${System.currentTimeMillis()}.pdf")
        return@withContext try {
            PDDocument.load(sourceFile).use { doc ->
                if (doc.isEncrypted) {
                    return@use Result.failure(IllegalStateException("Unlock encrypted PDF before editing metadata."))
                }
                val info = doc.documentInformation ?: PDDocumentInformation()
                info.title = title.trim().ifEmpty { null }
                info.author = author.trim().ifEmpty { null }
                info.subject = subject.trim().ifEmpty { null }
                info.keywords = keywords.trim().ifEmpty { null }
                doc.documentInformation = info
                doc.save(tmpFile)

                outputFile.parentFile?.mkdirs()
                if (outputFile.exists()) outputFile.delete()
                if (!tmpFile.renameTo(outputFile)) {
                    tmpFile.copyTo(outputFile, overwrite = true)
                    tmpFile.delete()
                }
                Result.success(outputFile)
            }
        } catch (e: Exception) {
            tmpFile.delete()
            Result.failure(e)
        }
    }

    /**
     * One-tap lossless privacy scrubber: removes all Info dictionary keys (including Dates, Creator,
     * Producer, Trapped, custom keys) and strips the XMP catalog metadata stream while keeping
     * document pages, vector text, and layout completely untouched.
     */
    suspend fun scrubAllMetadata(
        context: Context,
        sourceFile: File,
        outputFile: File,
        password: String = ""
    ): Result<ScrubResult> = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext Result.failure(IllegalStateException("Source PDF file does not exist."))
        }
        PdfBoxInitializer.ensureInitialized(context)
        val tmpFile = File(outputFile.parentFile ?: context.cacheDir, ".scrub_tmp_${System.currentTimeMillis()}.pdf")
        return@withContext try {
            PDDocument.load(sourceFile, password).use { doc ->
                if (doc.isEncrypted && !doc.currentAccessPermission.canModify()) {
                    return@withContext Result.failure(IllegalStateException("Owner unlock required before scrubbing metadata."))
                }
                val emptyInfo = PDDocumentInformation()
                doc.documentInformation = emptyInfo
                doc.documentCatalog.metadata = null
                doc.save(tmpFile)
            }

            // Re-open scrubbed temp file to independently verify zero Info keys & zero XMP packet
            val verifiedClean = PDDocument.load(tmpFile, password).use { checkDoc ->
                val info = checkDoc.documentInformation
                val noInfo = info.title.isNullOrBlank() &&
                    info.author.isNullOrBlank() &&
                    info.subject.isNullOrBlank() &&
                    info.keywords.isNullOrBlank() &&
                    info.creator.isNullOrBlank() &&
                    info.producer.isNullOrBlank() &&
                    info.creationDate == null &&
                    info.modificationDate == null &&
                    info.metadataKeys.isEmpty()
                val noXmp = checkDoc.documentCatalog.metadata == null
                noInfo && noXmp
            }

            if (!verifiedClean) {
                tmpFile.delete()
                return@withContext Result.failure(IllegalStateException("Privacy scrub verification failed."))
            }

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            if (!tmpFile.renameTo(outputFile)) {
                tmpFile.copyTo(outputFile, overwrite = true)
                tmpFile.delete()
            }

            Result.success(
                ScrubResult(
                    outputFile = outputFile,
                    infoCleared = true,
                    xmpCleared = true,
                    verifiedClean = true
                )
            )
        } catch (_: InvalidPasswordException) {
            tmpFile.delete()
            Result.failure(IllegalArgumentException("Incorrect password for encrypted PDF."))
        } catch (e: Exception) {
            tmpFile.delete()
            Result.failure(e)
        }
    }

    private fun formatPdfDate(cal: Calendar?): String {
        if (cal == null) return ""
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(cal.time)
        }.getOrDefault("")
    }

    private fun parseXmpFieldsSafe(xmpBytes: ByteArray): Map<String, String> {
        val result = linkedMapOf<String, String>()
        runCatching {
            val parser = Xml.newPullParser().apply {
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                setInput(xmpBytes.inputStream(), "UTF-8")
            }
            var event = parser.eventType
            var currentTag = ""
            while (event != XmlPullParser.END_DOCUMENT && result.size < 20) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name.orEmpty()
                        if (name.isNotBlank() && name !in setOf("xmpmeta", "RDF", "Description", "Bag", "Seq", "Alt", "li")) {
                            currentTag = name
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text?.trim().orEmpty()
                        if (txt.isNotEmpty() && currentTag.isNotEmpty()) {
                            val existing = result[currentTag]
                            result[currentTag] = if (existing == null) txt else "$existing, $txt"
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == currentTag) currentTag = ""
                    }
                }
                event = parser.next()
            }
        }
        return result
    }
}
