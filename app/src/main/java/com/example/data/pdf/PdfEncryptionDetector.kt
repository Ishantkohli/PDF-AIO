package com.example.data.pdf

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Lazy, bounded-LRU PDF encryption detector.
 * Scans only header/trailer byte ranges first to avoid loading large PDFs into RAM
 * and confirms encryption status without mutating the source file.
 */
object PdfEncryptionDetector {

    enum class ProtectionStatus {
        UNENCRYPTED,
        OWNER_RESTRICTED_ONLY, // Opens with empty user password, enforces permission flags
        PASSWORD_REQUIRED,     // Requires user password to open
        CORRUPTED,
        UNSUPPORTED_ENCRYPTION,
        MISSING_FILE,
        PERMISSION_DENIED
    }

    private const val MAX_CACHE_ENTRIES = 256
    private const val TAIL_SCAN_BYTES = 128 * 1024
    private const val HEAD_SCAN_BYTES = 32 * 1024

    private val cache = object : LruCache<String, ProtectionStatus>(MAX_CACHE_ENTRIES) {}

    fun buildCacheKey(file: File): String =
        "${file.absolutePath}|${file.length()}|${file.lastModified()}"

    fun buildCacheKey(uri: Uri, size: Long = -1L, dateModified: Long = -1L): String =
        "$uri|$size|$dateModified"

    fun getCachedStatus(cacheKey: String): ProtectionStatus? = synchronized(cache) {
        cache.get(cacheKey)
    }

    fun markEncrypted(file: File) {
        synchronized(cache) {
            cache.put(buildCacheKey(file), ProtectionStatus.PASSWORD_REQUIRED)
        }
    }

    fun markUnencrypted(file: File) {
        synchronized(cache) {
            cache.put(buildCacheKey(file), ProtectionStatus.UNENCRYPTED)
        }
    }

    fun invalidate(file: File) {
        val prefix = "${file.absolutePath}|"
        synchronized(cache) {
            cache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { cache.remove(it) }
        }
    }

    fun clearCache() {
        synchronized(cache) {
            cache.evictAll()
        }
    }

    /**
     * Fast check suitable for lazy Library lock-badge probing.
     * Avoids full PDFBox parsing when the PDF trailer contains no `/Encrypt` token.
     */
    fun quickLooksEncrypted(file: File): Boolean {
        if (!file.exists() || !file.canRead() || file.length() < 8L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                // Read header slice
                val headLen = minOf(len, HEAD_SCAN_BYTES.toLong()).toInt()
                val headBuf = ByteArray(headLen)
                raf.readFully(headBuf)
                if (containsEncryptToken(headBuf)) return true

                // Read trailer slice (where /Encrypt lives in standard & linearized PDFs)
                if (len > headLen) {
                    val tailLen = minOf(len, TAIL_SCAN_BYTES.toLong()).toInt()
                    val tailOffset = (len - tailLen).coerceAtLeast(0L)
                    raf.seek(tailOffset)
                    val tailBuf = ByteArray(tailLen)
                    raf.readFully(tailBuf)
                    if (containsEncryptToken(tailBuf)) return true
                }
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Definitive on-device encryption classification for a local PDF file.
     * Uses fast byte-range pre-screen, then confirms with PDFBox when `/Encrypt` is present
     * (or returns cached status on repeated queries).
     */
    suspend fun detectProtection(
        context: Context,
        file: File,
        forceRefresh: Boolean = false
    ): ProtectionStatus = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext ProtectionStatus.MISSING_FILE
        if (!file.canRead()) return@withContext ProtectionStatus.PERMISSION_DENIED
        if (file.length() < 5L) return@withContext ProtectionStatus.CORRUPTED

        val key = buildCacheKey(file)
        if (!forceRefresh) {
            getCachedStatus(key)?.let { return@withContext it }
        }

        // Fast reject for obviously non-encrypted large PDFs
        val hasPdfMagic = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val probe = ByteArray(minOf(1024L, raf.length()).toInt())
                raf.readFully(probe)
                val header = String(probe, StandardCharsets.ISO_8859_1)
                header.contains("%PDF-")
            }
        }.getOrDefault(false)

        if (!hasPdfMagic) {
            return@withContext ProtectionStatus.CORRUPTED.also {
                synchronized(cache) { cache.put(key, it) }
            }
        }

        val maybeEncrypted = quickLooksEncrypted(file)
        if (!maybeEncrypted) {
            return@withContext ProtectionStatus.UNENCRYPTED.also {
                synchronized(cache) { cache.put(key, it) }
            }
        }

        // Confirm with PDFBox (handles owner-restricted empty-password PDFs cleanly)
        val confirmed = try {
            PdfBoxInitializer.ensureInitialized(context)
            PDDocument.load(file, "").use { doc ->
                if (doc.isEncrypted) {
                    ProtectionStatus.OWNER_RESTRICTED_ONLY
                } else {
                    ProtectionStatus.UNENCRYPTED
                }
            }
        } catch (_: InvalidPasswordException) {
            ProtectionStatus.PASSWORD_REQUIRED
        } catch (t: Throwable) {
            val msg = t.message.orEmpty().lowercase()
            when {
                msg.contains("unsupported") || msg.contains("security handler") || msg.contains("filter") ->
                    ProtectionStatus.UNSUPPORTED_ENCRYPTION
                msg.contains("password") || msg.contains("encrypted") || msg.contains("decrypt") ->
                    ProtectionStatus.PASSWORD_REQUIRED
                else -> ProtectionStatus.CORRUPTED
            }
        }

        synchronized(cache) { cache.put(key, confirmed) }
        confirmed
    }

    /**
     * Lightweight badge probe safe for visible LazyColumn items.
     * Returns true if the PDF likely requires a password (uses cache or fast byte scan).
     */
    suspend fun probeLockedBadge(
        context: Context,
        file: File
    ): Boolean = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.canRead() || file.length() < 8L) return@withContext false
        val key = buildCacheKey(file)
        getCachedStatus(key)?.let { cached ->
            return@withContext cached == ProtectionStatus.PASSWORD_REQUIRED
        }
        if (!quickLooksEncrypted(file)) {
            synchronized(cache) { cache.put(key, ProtectionStatus.UNENCRYPTED) }
            return@withContext false
        }
        // Only run PDFBox confirmation when /Encrypt token is actually present
        detectProtection(context, file) == ProtectionStatus.PASSWORD_REQUIRED
    }

    /**
     * Lightweight, non-mutating encryption probe for content:// URIs (e.g., SAF/MediaStore items).
     * Scans only bounded header/trailer slices via FileChannel and confirms with PDFBox only if `/Encrypt` appears.
     */
    suspend fun probeUri(
        context: Context,
        uri: Uri
    ): ProtectionStatus = withContext(Dispatchers.IO) {
        val cacheKey = buildCacheKey(uri)
        getCachedStatus(cacheKey)?.let { return@withContext it }

        val status = try {
            val maybeEncrypted = context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val fd = pfd.fileDescriptor
                val totalLen = pfd.statSize
                if (totalLen in 0..4L) return@withContext ProtectionStatus.CORRUPTED
                java.io.FileInputStream(fd).channel.use { channel ->
                    val len = if (totalLen > 0L) totalLen else runCatching { channel.size() }.getOrDefault(-1L)
                    if (len in 0..4L) return@withContext ProtectionStatus.CORRUPTED
                    val headSize = if (len > 0L) minOf(len, HEAD_SCAN_BYTES.toLong()).toInt() else HEAD_SCAN_BYTES
                    val headBuf = java.nio.ByteBuffer.allocate(headSize)
                    var read = channel.read(headBuf, 0L)
                    if (read <= 0) return@withContext ProtectionStatus.CORRUPTED
                    val headBytes = headBuf.array().copyOf(read)
                    if (!String(headBytes, StandardCharsets.ISO_8859_1).contains("%PDF-")) {
                        return@withContext ProtectionStatus.CORRUPTED
                    }
                    if (containsEncryptToken(headBytes)) return@use true
                    if (len > headSize.toLong()) {
                        val tailSize = minOf(len, TAIL_SCAN_BYTES.toLong()).toInt()
                        val tailOffset = (len - tailSize).coerceAtLeast(0L)
                        val tailBuf = java.nio.ByteBuffer.allocate(tailSize)
                        read = channel.read(tailBuf, tailOffset)
                        if (read > 0 && containsEncryptToken(tailBuf.array().copyOf(read))) {
                            return@use true
                        }
                    }
                    false
                }
            } ?: return@withContext ProtectionStatus.MISSING_FILE

            if (!maybeEncrypted) {
                ProtectionStatus.UNENCRYPTED
            } else {
                PdfBoxInitializer.ensureInitialized(context)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    PDDocument.load(input, "").use { doc ->
                        if (doc.isEncrypted) ProtectionStatus.OWNER_RESTRICTED_ONLY else ProtectionStatus.UNENCRYPTED
                    }
                } ?: ProtectionStatus.MISSING_FILE
            }
        } catch (_: SecurityException) {
            ProtectionStatus.PERMISSION_DENIED
        } catch (_: InvalidPasswordException) {
            ProtectionStatus.PASSWORD_REQUIRED
        } catch (t: Throwable) {
            val msg = t.message.orEmpty().lowercase()
            when {
                msg.contains("unsupported") || msg.contains("security handler") || msg.contains("filter") ->
                    ProtectionStatus.UNSUPPORTED_ENCRYPTION
                msg.contains("password") || msg.contains("encrypted") || msg.contains("decrypt") ->
                    ProtectionStatus.PASSWORD_REQUIRED
                else -> ProtectionStatus.CORRUPTED
            }
        }

        synchronized(cache) { cache.put(cacheKey, status) }
        status
    }

    private fun containsEncryptToken(bytes: ByteArray): Boolean {
        val text = String(bytes, StandardCharsets.ISO_8859_1)
        return text.contains("/Encrypt")
    }
}
