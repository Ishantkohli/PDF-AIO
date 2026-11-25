package com.example.data.local

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import kotlin.math.min

/**
 * Validates incoming external documents via MIME metadata AND binary stream inspection.
 *
 * Strictly permits genuine PDFs (tolerant `%PDF-` signature scan across the first 1024 bytes to
 * accommodate UTF-8 BOM or leading offset headers) and genuine UTF-8 / UTF-16 plain text files,
 * while safely rejecting APKs, ZIP/Office archives (`PK`), media, executables, and unknown formats.
 */
object DocumentSignatureValidator {

    private const val HEADER_SCAN_WINDOW = 1024
    private const val TXT_SAMPLE_WINDOW = 2048

    sealed interface ValidationResult {
        data class ValidPdf(val displayName: String) : ValidationResult
        data class ValidTxt(val displayName: String) : ValidationResult
        data class Rejected(val reason: String) : ValidationResult
    }

    /**
     * Scans up to the first 1024 bytes for the `%PDF-` magic sequence (`25 50 44 46 2D`).
     * Does NOT demand `%PDF-` strictly at byte 0 so valid real-world PDFs with leading UTF-8 BOMs
     * or offset junk bytes before the header are still accepted.
     */
    fun hasPdfSignatureInHeader(prefixBytes: ByteArray): Boolean {
        if (prefixBytes.size < 5) return false
        val limit = min(prefixBytes.size, HEADER_SCAN_WINDOW) - 5
        for (i in 0..limit) {
            if (prefixBytes[i] == 0x25.toByte() && // '%'
                prefixBytes[i + 1] == 0x50.toByte() && // 'P'
                prefixBytes[i + 2] == 0x44.toByte() && // 'D'
                prefixBytes[i + 3] == 0x46.toByte() && // 'F'
                prefixBytes[i + 4] == 0x2D.toByte() // '-'
            ) {
                return true
            }
        }
        return false
    }

    fun hasZipOrApkSignature(prefixBytes: ByteArray): Boolean {
        if (prefixBytes.size < 4) return false
        val b0 = prefixBytes[0].toInt() and 0xFF
        val b1 = prefixBytes[1].toInt() and 0xFF
        val b2 = prefixBytes[2].toInt() and 0xFF
        val b3 = prefixBytes[3].toInt() and 0xFF
        return b0 == 0x50 && b1 == 0x4B && (
            (b2 == 0x03 && b3 == 0x04) ||
                (b2 == 0x05 && b3 == 0x06) ||
                (b2 == 0x07 && b3 == 0x08)
            )
    }

    fun hasDisallowedBinaryMagic(prefixBytes: ByteArray): Boolean {
        if (hasZipOrApkSignature(prefixBytes)) return true
        if (prefixBytes.size >= 4) {
            val b0 = prefixBytes[0].toInt() and 0xFF
            val b1 = prefixBytes[1].toInt() and 0xFF
            val b2 = prefixBytes[2].toInt() and 0xFF
            val b3 = prefixBytes[3].toInt() and 0xFF
            // PNG, JPEG, GIF, ELF executable, Android DEX, SQLite
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true
            if (b0 == 0x7F && b1 == 0x45 && b2 == 0x4C && b3 == 0x46) return true
            if (b0 == 0x64 && b1 == 0x65 && b2 == 0x78 && b3 == 0x0A) return true
        }
        return false
    }

    fun isLikelyPlainText(sampleBytes: ByteArray): Boolean {
        if (sampleBytes.isEmpty()) return true
        if (hasPdfSignatureInHeader(sampleBytes)) return false
        if (hasDisallowedBinaryMagic(sampleBytes)) return false

        // UTF-16LE / UTF-16BE BOMs are valid plain text encodings
        if (sampleBytes.size >= 2) {
            val b0 = sampleBytes[0].toInt() and 0xFF
            val b1 = sampleBytes[1].toInt() and 0xFF
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) {
                return true
            }
        }

        val len = min(sampleBytes.size, TXT_SAMPLE_WINDOW)
        var offset = 0
        if (len >= 3 &&
            (sampleBytes[0].toInt() and 0xFF) == 0xEF &&
            (sampleBytes[1].toInt() and 0xFF) == 0xBB &&
            (sampleBytes[2].toInt() and 0xFF) == 0xBF
        ) {
            offset = 3
        }

        var controlViolations = 0
        var checked = 0
        for (i in offset until len) {
            val u = sampleBytes[i].toInt() and 0xFF
            checked++
            if (u == 0x00) return false
            val allowedAsciiCtrl = (u == 0x09 || u == 0x0A || u == 0x0D)
            if (u < 0x20 && !allowedAsciiCtrl) {
                controlViolations++
            }
        }
        return checked == 0 || (controlViolations.toFloat() / checked.toFloat()) <= 0.03f
    }

    fun inspectUri(
        context: Context,
        uri: Uri,
        explicitMimeType: String? = null,
        fallbackName: String = "Document"
    ): ValidationResult {
        var displayName = fallbackName
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && idx != -1) {
                    cursor.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
        } catch (_: Exception) {}

        if (displayName == fallbackName && uri.scheme == "file") {
            uri.path?.let { path -> File(path).name.takeIf { it.isNotBlank() }?.let { displayName = it } }
        }

        val mime = (explicitMimeType ?: context.contentResolver.getType(uri) ?: "").lowercase().trim()
        val lowerName = displayName.lowercase()

        if (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/") ||
            mime == "application/vnd.android.package-archive" ||
            mime == "application/zip" ||
            mime.contains("wordprocessingml") || mime == "application/msword" ||
            mime.contains("spreadsheetml") || mime.contains("presentationml")
        ) {
            return ValidationResult.Rejected("Unsupported file type ($mime). ADF AIO opens only PDF and TXT files.")
        }

        if (lowerName.endsWith(".apk") || lowerName.endsWith(".zip") || lowerName.endsWith(".docx") ||
            lowerName.endsWith(".doc") || lowerName.endsWith(".pptx") || lowerName.endsWith(".xlsx") ||
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") ||
            lowerName.endsWith(".mp4") || lowerName.endsWith(".mp3")
        ) {
            return ValidationResult.Rejected("ADF AIO viewer opens only PDF and TXT files. Use Converter Tools for Word or images.")
        }

        val sampleBytes = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                readHeaderSample(stream, TXT_SAMPLE_WINDOW)
            } ?: ByteArray(0)
        } catch (e: Exception) {
            return ValidationResult.Rejected("Could not read file stream: ${e.localizedMessage ?: "Permission denied"}")
        }

        if (sampleBytes.isEmpty()) {
            // Allow explicitly declared empty .txt file, reject empty unknown files unless clearly .txt
            return if (mime == "text/plain" || lowerName.endsWith(".txt")) {
                ValidationResult.ValidTxt(displayName)
            } else {
                ValidationResult.Rejected("Selected file is empty.")
            }
        }

        if (hasDisallowedBinaryMagic(sampleBytes)) {
            return ValidationResult.Rejected("Rejected non-PDF binary/archive file. ADF AIO opens only PDF and TXT documents.")
        }

        if (hasPdfSignatureInHeader(sampleBytes)) {
            return ValidationResult.ValidPdf(displayName)
        }

        if ((mime == "text/plain" || mime.startsWith("text/") || lowerName.endsWith(".txt") || lowerName.endsWith(".log")) &&
            isLikelyPlainText(sampleBytes)
        ) {
            return ValidationResult.ValidTxt(displayName)
        }

        return ValidationResult.Rejected("File header is neither a valid PDF (%PDF-) nor plain UTF text (.txt).")
    }

    private fun readHeaderSample(stream: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val read = stream.read(buf, total, maxBytes - total)
            if (read <= 0) break
            total += read
        }
        return if (total == buf.size) buf else buf.copyOf(total)
    }
}
