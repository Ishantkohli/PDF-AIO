package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Universal High-Performance PDF Rendering Engine
 * Optimized for ALL Android OEMs (Samsung, OPPO, Realme, Xiaomi, Vivo, Motorola, etc.)
 * Provides double-checked LRU caching, O(1) page dimension cache, zero-extra-bitmap
 * in-place 4K micro-contrast sharpening, dynamic scale capping, and OOM recovery.
 */
class PdfRendererManager(val file: File) {

    private var fileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    val pageCount: Int

    // Detect device memory tier
    private val maxMemoryKb: Int = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    val isLowMemoryDevice: Boolean = maxMemoryKb < 192 * 1024 // e.g. 2GB/3GB RAM budget phones

    // O(1) lock-free cache of PDF page point dimensions to avoid repeated JNI openPage/close calls
    private val pageSizeCache = ConcurrentHashMap<Int, Pair<Int, Int>>()

    // Dynamic LRU bitmap cache keyed by packed Long (pageIndex, densityDpi, sharpenFlag)
    private val memoryCache: LruCache<Long, Bitmap>

    init {
        val cacheSize = if (isLowMemoryDevice) {
            (maxMemoryKb / 16).coerceAtLeast(8 * 1024)
        } else {
            (maxMemoryKb / 8).coerceAtMost(96 * 1024)
        }
        memoryCache = object : LruCache<Long, Bitmap>(cacheSize) {
            override fun sizeOf(key: Long, bitmap: Bitmap): Int {
                return (bitmap.byteCount / 1024).coerceAtLeast(1)
            }
        }

        try {
            fileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pdfRenderer = PdfRenderer(fileDescriptor!!)
            pageCount = pdfRenderer?.pageCount ?: 0
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            try { pdfRenderer?.close() } catch (_: Throwable) {}
            try { fileDescriptor?.close() } catch (_: Throwable) {}
            pdfRenderer = null
            fileDescriptor = null
            Log.e(TAG, "Error opening PDF document", t)
            throw t
        }
    }

    private fun packCacheKey(pageIndex: Int, densityDpi: Int, autoSharpen4K: Boolean): Long {
        return (pageIndex.toLong() shl 16) or ((densityDpi.toLong() and 0x7FFF) shl 1) or (if (autoSharpen4K) 1L else 0L)
    }

    /**
     * Renders a PDF page to a Bitmap with double-checked LRU caching, resilient memory scaling,
     * 4K Ultra-Clarity in-place contrast sharpening, and OOM fallback.
     */
    suspend fun renderPage(pageIndex: Int, densityDpi: Int = 2, autoSharpen4K: Boolean = false): Bitmap? = withContext(Dispatchers.IO) {
        if (pdfRenderer == null || pageIndex < 0 || pageIndex >= pageCount) {
            return@withContext null
        }

        val cacheKey = packCacheKey(pageIndex, densityDpi, autoSharpen4K)
        memoryCache.get(cacheKey)?.let { cached ->
            if (!cached.isRecycled) return@withContext cached
        }

        synchronized(this@PdfRendererManager) {
            // Double-check inside lock so concurrent callers never render the same page twice
            memoryCache.get(cacheKey)?.let { cached ->
                if (!cached.isRecycled) return@withContext cached
            }

            val renderer = pdfRenderer ?: return@withContext null
            var page: PdfRenderer.Page? = null
            try {
                page = renderer.openPage(pageIndex)
                val pageWidth = page.width.coerceAtLeast(1)
                val pageHeight = page.height.coerceAtLeast(1)
                pageSizeCache.putIfAbsent(pageIndex, pageWidth to pageHeight)

                // Cap maximum rendering dimension according to device capabilities & 4K request
                val maxDimension = when {
                    isLowMemoryDevice -> 2048
                    densityDpi >= 3 || autoSharpen4K -> 3840
                    else -> 2880
                }
                val rawW = (pageWidth * densityDpi).coerceAtLeast(1)
                val rawH = (pageHeight * densityDpi).coerceAtLeast(1)
                val downscale = if (rawW > maxDimension || rawH > maxDimension) {
                    minOf(maxDimension.toFloat() / rawW, maxDimension.toFloat() / rawH)
                } else {
                    1f
                }

                val finalW = (rawW * downscale).toInt().coerceIn(1, maxDimension)
                val finalH = (rawH * downscale).toInt().coerceIn(1, maxDimension)

                val config = if (isLowMemoryDevice && densityDpi < 3) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888

                val bitmap: Bitmap = try {
                    Bitmap.createBitmap(finalW, finalH, config)
                } catch (oom: OutOfMemoryError) {
                    Log.w(TAG, "OOM allocating ${finalW}x${finalH}, recovering...", oom)
                    memoryCache.evictAll()
                    val fallbackMax = 1200f
                    val fbScale = minOf(1.5f, fallbackMax / pageWidth, fallbackMax / pageHeight)
                    val fallbackW = (pageWidth * fbScale).toInt().coerceIn(1, 1200)
                    val fallbackH = (pageHeight * fbScale).toInt().coerceIn(1, 1200)
                    runCatching {
                        Bitmap.createBitmap(fallbackW, fallbackH, Bitmap.Config.RGB_565)
                    }.getOrNull() ?: return@withContext null
                }

                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                if (autoSharpen4K && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.isMutable) {
                    applyInPlaceContrastLut(bitmap)
                }
                memoryCache.put(cacheKey, bitmap)
                return@withContext bitmap
            } catch (t: Throwable) {
                Log.e(TAG, "Render failed for page $pageIndex", t)
                return@withContext null
            } finally {
                try {
                    page?.close()
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Deepens text & vector micro-contrast IN-PLACE using a precomputed 256-entry LUT in
     * small row strips. Eliminates the 64 MB duplicate 4K Bitmap allocation and improves
     * grayscale/black text legibility (which saturation-only ColorMatrix left untouched).
     */
    private fun applyInPlaceContrastLut(bitmap: Bitmap) {
        try {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return
            val stripH = 64.coerceAtMost(h)
            val rowBuf = IntArray(w * stripH)
            val lut = TEXT_CONTRAST_LUT
            var y = 0
            while (y < h) {
                val rows = minOf(stripH, h - y)
                val count = w * rows
                bitmap.getPixels(rowBuf, 0, w, 0, y, w, rows)
                var modified = false
                for (i in 0 until count) {
                    val p = rowBuf[i]
                    // Fast path: pure white paper pixels remain unchanged
                    if (p == -1) continue
                    val r = lut[(p ushr 16) and 0xFF]
                    val g = lut[(p ushr 8) and 0xFF]
                    val b = lut[p and 0xFF]
                    val np = (p and -0x1000000) or (r shl 16) or (g shl 8) or b
                    if (np != p) {
                        rowBuf[i] = np
                        modified = true
                    }
                }
                if (modified) {
                    bitmap.setPixels(rowBuf, 0, w, 0, y, w, rows)
                }
                y += rows
            }
        } catch (_: Throwable) {
            // Safe no-op on any non-standard bitmap backing
        }
    }

    fun getPageSize(pageIndex: Int): Pair<Int, Int> {
        if (pageIndex < 0 || pageIndex >= pageCount) {
            return DEFAULT_A4_SIZE
        }
        pageSizeCache[pageIndex]?.let { return it }
        if (pdfRenderer == null) return DEFAULT_A4_SIZE
        synchronized(this) {
            pageSizeCache[pageIndex]?.let { return it }
            val renderer = pdfRenderer ?: return DEFAULT_A4_SIZE
            var page: PdfRenderer.Page? = null
            return try {
                page = renderer.openPage(pageIndex)
                val size = page.width.coerceAtLeast(1) to page.height.coerceAtLeast(1)
                pageSizeCache[pageIndex] = size
                size
            } catch (_: Exception) {
                DEFAULT_A4_SIZE
            } finally {
                try { page?.close() } catch (_: Exception) {}
            }
        }
    }

    fun evictMemory() {
        memoryCache.evictAll()
    }

    fun close() {
        synchronized(this) {
            try {
                pdfRenderer?.close()
                pdfRenderer = null
            } catch (_: Exception) {}
            try {
                fileDescriptor?.close()
                fileDescriptor = null
            } catch (_: Exception) {}
            pageSizeCache.clear()
            memoryCache.evictAll()
        }
    }

    companion object {
        private const val TAG = "PdfRendererManager"
        private val DEFAULT_A4_SIZE = 595 to 842

        // Precomputed subtle S-curve / contrast LUT that deepens dark anti-aliased text
        // while keeping bright paper highlights clean white (255 -> 255).
        private val TEXT_CONTRAST_LUT = IntArray(256) { v ->
            if (v >= 248) 255
            else ((v - 128) * 1.12f + 124f).toInt().coerceIn(0, 255)
        }
    }
}
