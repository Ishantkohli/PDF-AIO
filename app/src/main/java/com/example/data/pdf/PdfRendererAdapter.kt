package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import java.io.Closeable
import java.io.File

/**
 * Tiered native password-enabled PDF rendering adapter:
 * - Tier 1 (API 35+): android.graphics.pdf.PdfRenderer(pfd, LoadParams) [ZERO temp decrypted files]
 * - Tier 2 (API 31–34 with SDK Extension S >= 13): android.graphics.pdf.PdfRendererPreV(pfd, LoadParams) [ZERO temp decrypted files]
 * - Tier 3 (Legacy fallback): standard PdfRenderer over an isolated noBackupFilesDir decrypted file
 */
class PdfRendererAdapter private constructor(
    val pageCount: Int,
    val tier: RenderTier,
    private val fileDescriptor: ParcelFileDescriptor?,
    private val standardRenderer: PdfRenderer?,
    private val preVRenderer: Any?,
    private val closeImpl: () -> Unit,
    private val pageSizeImpl: (Int) -> Pair<Int, Int>,
    private val renderImpl: (Int, Bitmap) -> Unit
) : Closeable {

    enum class RenderTier {
        NATIVE_API_35,
        NATIVE_PRE_V_EXT_13,
        STANDARD_UNENCRYPTED,
        LEGACY_SESSION_FILE
    }

    fun getPageSize(pageIndex: Int): Pair<Int, Int> = pageSizeImpl(pageIndex)

    fun renderPage(pageIndex: Int, destination: Bitmap) = renderImpl(pageIndex, destination)

    override fun close() {
        closeImpl()
        try { standardRenderer?.close() } catch (_: Throwable) {}
        try { fileDescriptor?.close() } catch (_: Throwable) {}
    }

    companion object {
        private const val TAG = "PdfRendererAdapter"

        /**
         * True when the current Android OS supports native password-enabled PdfRenderer
         * without creating any decrypted temporary PDF file on disk.
         */
        fun supportsNativePasswordLoading(): Boolean {
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> true
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    runCatching {
                        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13
                    }.getOrDefault(false)
                }
                else -> false
            }
        }

        /**
         * Opens a PDF using the highest available secure tier.
         * When [password] is null, opens normally as unencrypted.
         * When [password] is non-null, prefers Tier 1 / Tier 2 native password loading.
         */
        fun open(
            file: File,
            password: String? = null,
            isLegacyDecryptedFallback: Boolean = false
        ): PdfRendererAdapter {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return openFromDescriptor(
                pfd = pfd,
                password = password,
                isLegacyDecryptedFallback = isLegacyDecryptedFallback
            )
        }

        fun openFromDescriptor(
            pfd: ParcelFileDescriptor,
            password: String? = null,
            isLegacyDecryptedFallback: Boolean = false
        ): PdfRendererAdapter {
            if (!password.isNullOrEmpty() && !isLegacyDecryptedFallback) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    return openApi35(pfd, password)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    runCatching { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 }.getOrDefault(false)
                ) {
                    return openPreVExt13(pfd, password)
                }
            }

            // Standard unencrypted or Tier 3 isolated decrypted fallback
            return try {
                val renderer = PdfRenderer(pfd)
                val tier = if (isLegacyDecryptedFallback) RenderTier.LEGACY_SESSION_FILE else RenderTier.STANDARD_UNENCRYPTED
                PdfRendererAdapter(
                    pageCount = renderer.pageCount,
                    tier = tier,
                    fileDescriptor = pfd,
                    standardRenderer = renderer,
                    preVRenderer = null,
                    closeImpl = {},
                    pageSizeImpl = { idx ->
                        renderer.openPage(idx).use { page ->
                            page.width.coerceAtLeast(1) to page.height.coerceAtLeast(1)
                        }
                    },
                    renderImpl = { idx, bmp ->
                        renderer.openPage(idx).use { page ->
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                )
            } catch (t: Throwable) {
                try { pfd.close() } catch (_: Throwable) {}
                throw t
            }
        }

        @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
        private fun openApi35(pfd: ParcelFileDescriptor, password: String): PdfRendererAdapter {
            return try {
                val params = LoadParams.Builder().setPassword(password).build()
                val renderer = PdfRenderer(pfd, params)
                PdfRendererAdapter(
                    pageCount = renderer.pageCount,
                    tier = RenderTier.NATIVE_API_35,
                    fileDescriptor = pfd,
                    standardRenderer = renderer,
                    preVRenderer = null,
                    closeImpl = {},
                    pageSizeImpl = { idx ->
                        renderer.openPage(idx).use { page ->
                            page.width.coerceAtLeast(1) to page.height.coerceAtLeast(1)
                        }
                    },
                    renderImpl = { idx, bmp ->
                        renderer.openPage(idx).use { page ->
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Tier 1 PdfRenderer(LoadParams) failed: ${t.javaClass.simpleName}")
                try { pfd.close() } catch (_: Throwable) {}
                throw t
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        @RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
        private fun openPreVExt13(pfd: ParcelFileDescriptor, password: String): PdfRendererAdapter {
            return try {
                val params = LoadParams.Builder().setPassword(password).build()
                val renderer = PdfRendererPreV(pfd, params)
                PdfRendererAdapter(
                    pageCount = renderer.pageCount,
                    tier = RenderTier.NATIVE_PRE_V_EXT_13,
                    fileDescriptor = pfd,
                    standardRenderer = null,
                    preVRenderer = renderer,
                    closeImpl = {
                        try { renderer.close() } catch (_: Throwable) {}
                    },
                    pageSizeImpl = { idx ->
                        renderer.openPage(idx).use { page ->
                            page.width.coerceAtLeast(1) to page.height.coerceAtLeast(1)
                        }
                    },
                    renderImpl = { idx, bmp ->
                        renderer.openPage(idx).use { page ->
                            page.render(
                                bmp,
                                null,
                                null,
                                android.graphics.pdf.RenderParams.Builder(
                                    android.graphics.pdf.RenderParams.RENDER_MODE_FOR_DISPLAY
                                ).build()
                            )
                        }
                    }
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Tier 2 PdfRendererPreV(LoadParams) failed: ${t.javaClass.simpleName}")
                try { pfd.close() } catch (_: Throwable) {}
                throw t
            }
        }
    }
}
