package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AnnotationEntity
import com.example.data.local.BookmarkEntity
import com.example.data.local.DocumentEntity
import com.example.data.local.PdfDatabase
import com.example.data.local.SignatureEntity
import com.example.data.local.StorageRenameCoordinator
import com.example.data.local.VaultDocumentEntity
import com.example.data.pdf.DocumentConverterEngine
import com.example.data.pdf.PdfAcroFormEngine
import com.example.data.pdf.PdfBoxVectorEngine
import com.example.data.pdf.PdfCompressorEngine
import com.example.data.pdf.PdfEncryptionDetector
import com.example.data.pdf.PdfExportEngine
import com.example.data.pdf.PdfPageNumberingEngine
import com.example.data.pdf.PdfRedactionEngine
import com.example.data.pdf.PdfRendererAdapter
import com.example.data.pdf.PdfRendererManager
import com.example.data.pdf.PdfSecurityEngine
import com.example.data.pdf.PdfTextLayoutEngine
import com.example.data.pdf.SampleDocumentGenerator
import com.example.data.pdf.ShareCoordinator
import com.example.data.security.ProtectedPdfKeystoreStore
import com.example.data.security.ProtectedPdfPreferences
import com.example.data.security.ProtectedSessionManager
import com.example.data.vault.VaultCryptoEngine
import com.example.data.vault.VaultPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class AppScreen {
    HOME,
    SCANNER,
    CONVERSION_HUB,
    READER,
    TOOLS,
    SIGNATURE_VAULT,
    PAGE_MANAGER,
    SUPPORT,
    CREDITS,
    PDF_DIFF,
    FEEDBACK,
    TXT_VIEWER,
    LEGAL_CENTER,
    PRIVATE_VAULT,
    SECURITY_PRIVACY
}

data class PendingUnlockRequest(
    val doc: DocumentEntity,
    val docKey: String,
    val docKeyHash: String,
    val fileName: String,
    val navigateAfter: AppScreen = AppScreen.READER,
    val isVerifying: Boolean = false,
    val errorMessage: String? = null,
    val hasSavedBiometricCredential: Boolean = false
)

enum class AnnotationTool {
    NONE,
    TEXT_SELECT,
    PEN,
    HIGHLIGHT,
    UNDERLINE,
    STRIKETHROUGH,
    RECTANGLE,
    CIRCLE,
    ARROW,
    STICKY_NOTE,
    STAMP,
    SIGNATURE,
    TEXT_BOX,
    WHITEOUT,
    REDACT,
    FORM_FIELD,
    WATERMARK,
    ERASER
}

enum class ConversionQualityMode(
    val label: String,
    val badgeText: String,
    val speedSummary: String,
    val detailSummary: String
) {
    FAST(
        label = "Fast",
        badgeText = "FAST MODE",
        speedSummary = "~2.5x Faster",
        detailSummary = "Balanced 72 DPI / compact stream"
    ),
    HIGH_QUALITY(
        label = "High-Quality",
        badgeText = "HIGH-QUALITY",
        speedSummary = "Max Fidelity",
        detailSummary = "Lossless / 216 DPI crisp output"
    )
}

class PdfViewModel(application: Application) : AndroidViewModel(application) {

    private val db = PdfDatabase.getInstance(application)
    private val dao = db.pdfDao()

    val documents: StateFlow<List<DocumentEntity>> = dao.getAllDocuments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val vaultDocuments: StateFlow<List<VaultDocumentEntity>> = dao.getAllVaultDocuments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val signatures: StateFlow<List<SignatureEntity>> = dao.getAllSignatures()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isVaultUnlocked = MutableStateFlow(false)
    val isVaultUnlocked: StateFlow<Boolean> = _isVaultUnlocked.asStateFlow()

    val vaultAutoLockSeconds: StateFlow<Int> = VaultPreferences.autoLockSeconds

    private val _activeVaultEphemeralFile = MutableStateFlow<File?>(null)
    private var vaultBackgroundTimestampMs: Long = 0L

    init {
        VaultPreferences.initialize(application)
    }

    private fun removeSampleFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                SampleDocumentGenerator.deleteSampleFiles(getApplication())
                dao.deleteSampleDocuments()
            } catch (_: Exception) {}
        }
    }

    // Navigation state
    private val _currentScreen = MutableStateFlow(AppScreen.HOME)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    fun navigateTo(screen: AppScreen) {
        if (screen != AppScreen.READER) {
            ttsManager.stop()
            wipeActiveVaultPreviewIfNeeded()
        }
        _currentScreen.value = screen
    }

    // FPS Telemetry HUD state
    private val _showFpsHud = MutableStateFlow(false)
    val showFpsHud: StateFlow<Boolean> = _showFpsHud.asStateFlow()

    fun setShowFpsHud(show: Boolean) {
        _showFpsHud.value = show
    }

    // Selected Tab in Tools Screen
    private val _selectedToolTab = MutableStateFlow(0)
    val selectedToolTab: StateFlow<Int> = _selectedToolTab.asStateFlow()

    fun setSelectedToolTab(tabIndex: Int) {
        _selectedToolTab.value = tabIndex
    }

    // Conversion Hub Quality Mode per Engine ID (Fast vs High-Quality)
    private val _conversionQualityModes = MutableStateFlow<Map<Int, ConversionQualityMode>>(
        (0..9).associateWith { ConversionQualityMode.HIGH_QUALITY }
    )
    val conversionQualityModes: StateFlow<Map<Int, ConversionQualityMode>> = _conversionQualityModes.asStateFlow()

    fun setConversionQualityMode(engineId: Int, mode: ConversionQualityMode) {
        _conversionQualityModes.value = _conversionQualityModes.value.toMutableMap().apply {
            put(engineId, mode)
        }
    }

    fun getConversionQualityMode(engineId: Int): ConversionQualityMode {
        return _conversionQualityModes.value[engineId] ?: ConversionQualityMode.HIGH_QUALITY
    }

    // Pure Viewer Mode (Zero annotation/edit toolbars clutter)
    private val _isPureViewerMode = MutableStateFlow(false)
    val isPureViewerMode: StateFlow<Boolean> = _isPureViewerMode.asStateFlow()

    fun setPureViewerMode(isViewerOnly: Boolean) {
        _isPureViewerMode.value = isViewerOnly
    }

    // TXT Viewer State
    data class TxtDocumentState(
        val title: String,
        val uri: Uri,
        val lines: List<String>,
        val fileSizeBytes: Long,
        val fullText: String
    )

    private val _currentTxtDocument = MutableStateFlow<TxtDocumentState?>(null)
    val currentTxtDocument: StateFlow<TxtDocumentState?> = _currentTxtDocument.asStateFlow()

    fun openTxtDocument(txtUri: Uri, title: String = "Text Document") {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            try {
                var resolvedTitle = title
                var resolvedSize = 0L
                context.contentResolver.query(txtUri, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst()) {
                        if (nameIdx != -1) resolvedTitle = cursor.getString(nameIdx) ?: resolvedTitle
                        if (sizeIdx != -1) resolvedSize = cursor.getLong(sizeIdx)
                    }
                }
                if (resolvedSize <= 0L && txtUri.scheme == "file") {
                    txtUri.path?.let { p ->
                        val f = File(p)
                        if (f.exists()) resolvedSize = f.length()
                    }
                }

                val rawBytes = context.contentResolver.openInputStream(txtUri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Unable to read text file")
                if (resolvedSize <= 0L) resolvedSize = rawBytes.size.toLong()

                val text = when {
                    rawBytes.size >= 3 && (rawBytes[0].toInt() and 0xFF) == 0xEF &&
                        (rawBytes[1].toInt() and 0xFF) == 0xBB && (rawBytes[2].toInt() and 0xFF) == 0xBF ->
                        String(rawBytes, 3, rawBytes.size - 3, Charsets.UTF_8)
                    rawBytes.size >= 2 && (rawBytes[0].toInt() and 0xFF) == 0xFF &&
                        (rawBytes[1].toInt() and 0xFF) == 0xFE ->
                        String(rawBytes, 2, rawBytes.size - 2, Charsets.UTF_16LE)
                    rawBytes.size >= 2 && (rawBytes[0].toInt() and 0xFF) == 0xFE &&
                        (rawBytes[1].toInt() and 0xFF) == 0xFF ->
                        String(rawBytes, 2, rawBytes.size - 2, Charsets.UTF_16BE)
                    else -> String(rawBytes, Charsets.UTF_8)
                }.replace("\r\n", "\n").replace('\r', '\n')

                val lines = text.split('\n')
                val state = TxtDocumentState(
                    title = resolvedTitle.ifBlank { "Document.txt" },
                    uri = txtUri,
                    lines = lines,
                    fileSizeBytes = resolvedSize,
                    fullText = text
                )
                withContext(Dispatchers.Main) {
                    _currentTxtDocument.value = state
                    _currentScreen.value = AppScreen.TXT_VIEWER
                }
            } catch (e: Exception) {
                android.util.Log.e("PdfViewModel", "Failed to open TXT file", e)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Could not open TXT file: ${e.localizedMessage ?: "Access denied"}"
                }
            }
        }
    }

    fun openSharedPlainText(sharedText: String, title: String = "Shared Text.txt") {
        val normalized = sharedText.replace("\r\n", "\n").replace('\r', '\n')
        val state = TxtDocumentState(
            title = title.ifBlank { "Shared Text.txt" },
            uri = Uri.EMPTY,
            lines = normalized.split('\n'),
            fileSizeBytes = normalized.toByteArray(Charsets.UTF_8).size.toLong(),
            fullText = normalized
        )
        _currentTxtDocument.value = state
        _currentScreen.value = AppScreen.TXT_VIEWER
    }

    fun closeTxtDocument() {
        _currentTxtDocument.value = null
        _currentScreen.value = AppScreen.HOME
    }

    fun convertTxtDocumentToPdf(
        txtState: TxtDocumentState,
        onDone: (DocumentEntity?) -> Unit = {}
    ) {
        if (txtState.uri == Uri.EMPTY) {
            viewModelScope.launch(Dispatchers.IO) {
                val context = getApplication<Application>()
                val docsDir = File(context.filesDir, "txt_converted_pdfs").apply { if (!exists()) mkdirs() }
                val rawBase = txtState.title.ifBlank { "Shared_Text" }.replace(".txt", "", ignoreCase = true)
                val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(rawBase, fallback = "Shared_Text")
                val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

                val success = DocumentConverterEngine.convertTextToPdf(
                    rawText = txtState.fullText,
                    outputFile = outFile,
                    docTitle = cleanTitle
                )

                if (success && outFile.exists() && outFile.length() > 0L) {
                    val pages = runCatching { countPdfPagesSafely(outFile) }.getOrDefault(1)
                    val newDoc = DocumentEntity(
                        uriString = Uri.fromFile(outFile).toString(),
                        title = cleanTitle,
                        filePath = outFile.absolutePath,
                        pageCount = pages,
                        fileSizeBytes = outFile.length()
                    )
                    val id = dao.insertDocument(newDoc)
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Converted TXT to $pages-page PDF!"
                        val inserted = newDoc.copy(id = id)
                        openDocument(inserted)
                        onDone(inserted)
                    }
                } else {
                    runCatching { if (outFile.exists()) outFile.delete() }
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Failed to convert text to PDF"
                        onDone(null)
                    }
                }
            }
        } else {
            convertTxtUriToPdf(txtState.uri, txtState.title, onDone)
        }
    }

    // Device Document Files (PDFs, Word .docx, .doc)
    private val _deviceFiles = MutableStateFlow<List<com.example.data.local.DeviceFileItem>>(emptyList())
    val deviceFiles: StateFlow<List<com.example.data.local.DeviceFileItem>> = _deviceFiles.asStateFlow()

    private val _isScanningDeviceFiles = MutableStateFlow(false)
    val isScanningDeviceFiles: StateFlow<Boolean> = _isScanningDeviceFiles.asStateFlow()

    fun scanDeviceDocuments() {
        viewModelScope.launch {
            _isScanningDeviceFiles.value = true
            try {
                val scanned = com.example.data.local.DeviceDocumentScanner.scanDeviceDocuments(getApplication())
                _deviceFiles.value = scanned
                _statusMessage.value = if (scanned.isNotEmpty()) "Found ${scanned.size} documents on device storage" else "Scan finished (0 documents found in standard folders)"
            } catch (e: Exception) {
                android.util.Log.e("PdfViewModel", "Failed to scan device documents", e)
                _statusMessage.value = "Storage scan encountered an issue: ${e.message}"
            } finally {
                _isScanningDeviceFiles.value = false
            }
        }
    }

    fun scanFolderTree(treeUri: Uri) {
        viewModelScope.launch {
            _isScanningDeviceFiles.value = true
            try {
                val scanned = com.example.data.local.DeviceDocumentScanner.scanDocumentTree(getApplication(), treeUri)
                val combined = (_deviceFiles.value + scanned).distinctBy {
                    com.example.data.local.DeviceDocumentScanner.dedupKey(it.path, it.uri)
                }
                _deviceFiles.value = combined
                _statusMessage.value = "Scanned ${scanned.size} documents from chosen folder!"
            } catch (e: Exception) {
                android.util.Log.e("PdfViewModel", "Failed to scan folder tree", e)
                _statusMessage.value = "Folder scan error: ${e.message}"
            } finally {
                _isScanningDeviceFiles.value = false
            }
        }
    }

    fun openDeviceFile(fileItem: com.example.data.local.DeviceFileItem, pureViewer: Boolean = false) {
        viewModelScope.launch {
            _isPureViewerMode.value = pureViewer
            when (fileItem.fileType) {
                com.example.data.local.DeviceFileType.PDF -> {
                    importPdfFromUri(fileItem.uri)
                }
                com.example.data.local.DeviceFileType.TEXT -> {
                    openTxtDocument(fileItem.uri, fileItem.title)
                }
                else -> {
                    _statusMessage.value = "Only PDF and TXT files open in the viewer. Use Converter for other formats."
                }
            }
        }
    }

    // Active Reader State
    private val _currentDocument = MutableStateFlow<DocumentEntity?>(null)
    val currentDocument: StateFlow<DocumentEntity?> = _currentDocument.asStateFlow()

    private var rendererManager: PdfRendererManager? = null

    private val _currentPage = MutableStateFlow(0)
    val currentPage: StateFlow<Int> = _currentPage.asStateFlow()

    private val _totalPages = MutableStateFlow(1)
    val totalPages: StateFlow<Int> = _totalPages.asStateFlow()

    private val _pageBitmaps = MutableStateFlow<Map<Int, Bitmap>>(emptyMap())
    val pageBitmaps: StateFlow<Map<Int, Bitmap>> = _pageBitmaps.asStateFlow()

    private val _colorFilter = MutableStateFlow("NORMAL") // NORMAL, NIGHT, SEPIA
    val colorFilter: StateFlow<String> = _colorFilter.asStateFlow()

    private val _readingMode = MutableStateFlow("VERTICAL") // VERTICAL, HORIZONTAL
    val readingMode: StateFlow<String> = _readingMode.asStateFlow()

    // Annotations & Undo/Redo history for active document
    private val _currentAnnotations = MutableStateFlow<List<AnnotationEntity>>(emptyList())
    val currentAnnotations: StateFlow<List<AnnotationEntity>> = _currentAnnotations.asStateFlow()

    private sealed class AnnotationAction {
        data class Added(val annotation: AnnotationEntity) : AnnotationAction()
        data class Deleted(val annotation: AnnotationEntity) : AnnotationAction()
        data class Updated(val previous: AnnotationEntity, val updated: AnnotationEntity) : AnnotationAction()
        data class ClearedPage(val removed: List<AnnotationEntity>) : AnnotationAction()
    }

    private val annotationMutex = Mutex()
    private val undoStack = ArrayDeque<AnnotationAction>()
    private val redoStack = ArrayDeque<AnnotationAction>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private fun syncUndoRedoFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    // Bookmarks for active document
    private val _currentBookmarks = MutableStateFlow<List<BookmarkEntity>>(emptyList())
    val currentBookmarks: StateFlow<List<BookmarkEntity>> = _currentBookmarks.asStateFlow()
    private var bookmarksJob: Job? = null

    // Per-page native PDF text selection layout cache
    private val _currentPageTextLayout = MutableStateFlow<PdfTextLayoutEngine.PageTextLayout?>(null)
    val currentPageTextLayout: StateFlow<PdfTextLayoutEngine.PageTextLayout?> = _currentPageTextLayout.asStateFlow()
    private var cachedLayoutFileKey: String = ""
    private val pageLayoutCache = mutableMapOf<Int, PdfTextLayoutEngine.PageTextLayout>()

    // Active Annotation Tool
    private val _activeTool = MutableStateFlow(AnnotationTool.NONE)
    val activeTool: StateFlow<AnnotationTool> = _activeTool.asStateFlow()

    private val _activeColor = MutableStateFlow(0xFFDC2626) // Crimson Red by default
    val activeColor: StateFlow<Long> = _activeColor.asStateFlow()

    private val _activeStrokeWidth = MutableStateFlow(4f)
    val activeStrokeWidth: StateFlow<Float> = _activeStrokeWidth.asStateFlow()

    private val _activeOpacity = MutableStateFlow(1.0f)
    val activeOpacity: StateFlow<Float> = _activeOpacity.asStateFlow()

    fun setActiveOpacity(opacity: Float) {
        _activeOpacity.value = opacity.coerceIn(0.15f, 1.0f)
    }

    // Digital Signature Modal State
    private val _isSignatureDialogVisible = MutableStateFlow(false)
    val isSignatureDialogVisible: StateFlow<Boolean> = _isSignatureDialogVisible.asStateFlow()

    fun showSignatureDialog(visible: Boolean = true) {
        _isSignatureDialogVisible.value = visible
    }

    // Status / Toast Messages
    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun postStatusMessage(message: String) {
        _statusMessage.value = message
    }

    // TTS Read Aloud Engine
    private val ttsManager = com.example.data.pdf.TtsManager(application)
    val ttsIsPlaying: StateFlow<Boolean> = ttsManager.isPlaying
    val ttsPlaybackSpeed: StateFlow<Float> = ttsManager.playbackSpeed
    val ttsCurrentSentence: StateFlow<String> = ttsManager.currentSentence

    // Liquid Mode Reflow State
    private val _isLiquidMode = MutableStateFlow(false)
    val isLiquidMode: StateFlow<Boolean> = _isLiquidMode.asStateFlow()

    // Continuous Vertical Scroll Mode
    private val _isContinuousScroll = MutableStateFlow(false)
    val isContinuousScroll: StateFlow<Boolean> = _isContinuousScroll.asStateFlow()

    fun toggleContinuousScroll() {
        _isContinuousScroll.value = !_isContinuousScroll.value
    }

    // 4K Auto Ultra-Clarity Zoom Engine State
    private val _is4KUltraClarityEnabled = MutableStateFlow(true)
    val is4KUltraClarityEnabled: StateFlow<Boolean> = _is4KUltraClarityEnabled.asStateFlow()

    private val _is4KActive = MutableStateFlow(false)
    val is4KActive: StateFlow<Boolean> = _is4KActive.asStateFlow()

    fun toggle4KUltraClarityEngine() {
        val next = !_is4KUltraClarityEnabled.value
        _is4KUltraClarityEnabled.value = next
        _statusMessage.value = if (next) "4K Auto Ultra-Clarity Engine Enabled (Crisp on Zoom)" else "4K Ultra-Clarity Disabled"
    }

    // Watermark Configuration State
    private val _activeWatermark = MutableStateFlow<DocumentConverterEngine.WatermarkOptions?>(null)
    val activeWatermark: StateFlow<DocumentConverterEngine.WatermarkOptions?> = _activeWatermark.asStateFlow()

    fun setWatermarkOptions(options: DocumentConverterEngine.WatermarkOptions?) {
        _activeWatermark.value = options
    }

    // Native PDF AcroForm State (Feature 4)
    private val _acroFormState = MutableStateFlow(PdfAcroFormEngine.AcroFormDocumentState())
    val acroFormState: StateFlow<PdfAcroFormEngine.AcroFormDocumentState> = _acroFormState.asStateFlow()

    private val _acroFormDraftValues = MutableStateFlow<Map<String, String>>(emptyMap())
    val acroFormDraftValues: StateFlow<Map<String, String>> = _acroFormDraftValues.asStateFlow()

    // --- Password-Protected PDF Unlock & Session State ---
    private val unlockMutex = Mutex()

    private val _pendingUnlockRequest = MutableStateFlow<PendingUnlockRequest?>(null)
    val pendingUnlockRequest: StateFlow<PendingUnlockRequest?> = _pendingUnlockRequest.asStateFlow()

    private val _lockedDocKeys = MutableStateFlow<Set<String>>(emptySet())
    val lockedDocKeys: StateFlow<Set<String>> = _lockedDocKeys.asStateFlow()

    val activeProtectedSession: StateFlow<ProtectedSessionManager.SessionSnapshot?> =
        ProtectedSessionManager.session

    private fun docKeyFor(doc: DocumentEntity): String =
        doc.filePath.ifBlank { doc.uriString }

    fun activeSessionPassword(doc: DocumentEntity?): String? {
        if (doc == null) return null
        return ProtectedSessionManager.getActivePasswordFor(docKeyFor(doc))
    }

    fun activeReadableFile(doc: DocumentEntity): File {
        val temp = ProtectedSessionManager.getActiveTempFileFor(docKeyFor(doc))
        return if (temp != null && temp.exists() && temp.length() > 0L) temp else File(doc.filePath)
    }

    fun probeDocumentLocked(key: String, filePath: String, uriString: String = "") {
        if (key.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val locked = if (filePath.isNotBlank()) {
                val f = File(filePath)
                if (f.exists() && f.canRead()) {
                    PdfEncryptionDetector.probeLockedBadge(context, f)
                } else {
                    false
                }
            } else if (uriString.startsWith("content://")) {
                runCatching {
                    PdfEncryptionDetector.probeUri(context, Uri.parse(uriString)) ==
                        PdfEncryptionDetector.ProtectionStatus.PASSWORD_REQUIRED
                }.getOrDefault(false)
            } else {
                false
            }
            _lockedDocKeys.update { current ->
                if (locked) current + key else current - key
            }
        }
    }

    private fun markDocumentLockedState(key: String, filePath: String?, isLocked: Boolean) {
        if (!filePath.isNullOrBlank()) {
            val f = File(filePath)
            if (isLocked) PdfEncryptionDetector.markEncrypted(f) else PdfEncryptionDetector.markUnencrypted(f)
        }
        _lockedDocKeys.update { current ->
            if (isLocked) current + key else current - key
        }
    }

    fun clearPendingUnlockError() {
        _pendingUnlockRequest.update { it?.copy(errorMessage = null) }
    }

    fun setPendingUnlockError(message: String) {
        _pendingUnlockRequest.update { it?.copy(isVerifying = false, errorMessage = message) }
    }

    fun dismissPendingUnlock() {
        _pendingUnlockRequest.value = null
    }

    fun forgetSavedCredentialForPending() {
        val req = _pendingUnlockRequest.value ?: return
        ProtectedPdfKeystoreStore.removeCredentialByHash(getApplication(), req.docKeyHash)
        _pendingUnlockRequest.update {
            it?.copy(hasSavedBiometricCredential = false, errorMessage = null)
        }
        _statusMessage.value = "Removed saved biometric unlock for \"${req.fileName}\"."
    }

    fun lockActiveProtectedDocument(message: String? = "Protected PDF locked.") {
        val wasActive = ProtectedSessionManager.isAnySessionActive()
        ProtectedSessionManager.lockNow()
        if (wasActive) {
            viewModelScope.launch {
                clearActiveDocumentSession()
                if (!message.isNullOrBlank()) {
                    _statusMessage.value = message
                }
            }
        }
    }

    fun verifyAndUnlockPending(
        exactPassword: String,
        onVerified: ((docKeyHash: String, displayLabel: String, verifiedPassword: String) -> Unit)? = null
    ) {
        val req = _pendingUnlockRequest.value ?: return
        if (req.isVerifying) return
        if (exactPassword.isEmpty()) {
            setPendingUnlockError("Enter the PDF password to continue.")
            return
        }
        viewModelScope.launch {
            unlockMutex.withLock {
                _pendingUnlockRequest.update { it?.copy(isVerifying = true, errorMessage = null) }
                val context = getApplication<Application>()
                val sourceFile = File(req.doc.filePath)
                val inspectRes = PdfSecurityEngine.verifyPasswordAndInspect(context, sourceFile, exactPassword)
                if (inspectRes.isFailure) {
                    val err = inspectRes.exceptionOrNull() as? PdfSecurityEngine.PdfUnlockError
                        ?: PdfSecurityEngine.PdfUnlockError.CorruptedPdf
                    _pendingUnlockRequest.update {
                        it?.copy(isVerifying = false, errorMessage = err.userMessage)
                    }
                    return@withLock
                }
                val verified = inspectRes.getOrThrow()
                val opened = openWithVerifiedPassword(
                    doc = req.doc,
                    exactPassword = exactPassword,
                    verifiedInfo = verified,
                    navigateAfter = req.navigateAfter
                )
                if (opened) {
                    _pendingUnlockRequest.value = null
                    onVerified?.invoke(req.docKeyHash, req.fileName, exactPassword)
                }
            }
        }
    }

    fun unlockPendingWithBiometricPassword(exactPassword: String) {
        val req = _pendingUnlockRequest.value ?: return
        if (req.isVerifying) return
        viewModelScope.launch {
            unlockMutex.withLock {
                _pendingUnlockRequest.update { it?.copy(isVerifying = true, errorMessage = null) }
                val context = getApplication<Application>()
                val sourceFile = File(req.doc.filePath)
                val inspectRes = PdfSecurityEngine.verifyPasswordAndInspect(context, sourceFile, exactPassword)
                if (inspectRes.isFailure) {
                    val rawErr = inspectRes.exceptionOrNull()
                    if (rawErr is PdfSecurityEngine.PdfUnlockError.IncorrectPassword) {
                        // Saved password no longer matches the PDF — invalidate unusable credential cleanly.
                        ProtectedPdfKeystoreStore.removeCredentialByHash(context, req.docKeyHash)
                        _pendingUnlockRequest.update {
                            it?.copy(
                                isVerifying = false,
                                hasSavedBiometricCredential = false,
                                errorMessage = PdfSecurityEngine.PdfUnlockError.PasswordChanged.userMessage
                            )
                        }
                    } else {
                        val mapped = PdfSecurityEngine.mapUnlockThrowable(rawErr ?: Exception())
                        _pendingUnlockRequest.update {
                            it?.copy(isVerifying = false, errorMessage = mapped.userMessage)
                        }
                    }
                    return@withLock
                }
                val verified = inspectRes.getOrThrow()
                val opened = openWithVerifiedPassword(
                    doc = req.doc,
                    exactPassword = exactPassword,
                    verifiedInfo = verified,
                    navigateAfter = req.navigateAfter
                )
                if (opened) {
                    _pendingUnlockRequest.value = null
                }
            }
        }
    }

    private suspend fun openWithVerifiedPassword(
        doc: DocumentEntity,
        exactPassword: String,
        verifiedInfo: PdfSecurityEngine.VerifiedPdfInfo,
        navigateAfter: AppScreen
    ): Boolean {
        val context = getApplication<Application>()
        val originalFile = File(doc.filePath)
        val docKey = docKeyFor(doc)
        var legacyTemp: File? = null
        val manager: PdfRendererManager? = withContext(Dispatchers.IO) {
            rendererManager?.close()
            rendererManager = null

            // Prefer Tier 1 / Tier 2 native password-enabled PdfRenderer (ZERO temp files on disk)
            val nativeAttempt = if (PdfRendererAdapter.supportsNativePasswordLoading()) {
                runCatching {
                    PdfRendererManager(
                        file = originalFile,
                        password = exactPassword,
                        isLegacyDecryptedFallback = false
                    )
                }.getOrNull()
            } else {
                null
            }

            if (nativeAttempt != null) {
                nativeAttempt
            } else {
                // Tier 3 isolated fallback inside noBackupFilesDir/protected_session/
                val sessionFile = ProtectedSessionManager.createIsolatedSessionFile(context, "open")
                val decRes = PdfSecurityEngine.decryptToSessionFile(
                    context = context,
                    sourceFile = originalFile,
                    exactPassword = exactPassword,
                    sessionFile = sessionFile
                )
                if (decRes.isFailure) {
                    val err = decRes.exceptionOrNull() as? PdfSecurityEngine.PdfUnlockError
                        ?: PdfSecurityEngine.PdfUnlockError.TempFileFailed
                    withContext(Dispatchers.Main) {
                        _pendingUnlockRequest.update {
                            it?.copy(isVerifying = false, errorMessage = err.userMessage)
                        }
                    }
                    return@withContext null
                }
                legacyTemp = sessionFile
                runCatching {
                    PdfRendererManager(
                        file = sessionFile,
                        password = null,
                        isLegacyDecryptedFallback = true
                    )
                }.onFailure {
                    PdfSecurityEngine.bestEffortOverwriteAndDelete(sessionFile)
                    legacyTemp = null
                }.getOrNull()
            }
        }

        if (manager == null) {
            _pendingUnlockRequest.update {
                if (it?.errorMessage != null) it.copy(isVerifying = false)
                else it?.copy(isVerifying = false, errorMessage = PdfSecurityEngine.PdfUnlockError.TempFileFailed.userMessage)
            }
            return false
        }

        ProtectedSessionManager.startSession(
            docKey = docKey,
            originalPath = originalFile.absolutePath,
            displayTitle = doc.title,
            exactPassword = exactPassword,
            permissions = verifiedInfo.permissions,
            renderTier = manager.renderTier,
            legacyTempFile = legacyTemp
        )
        ProtectedSessionManager.registerScreenOffReceiver(context)

        val updatedDoc = if (doc.pageCount != manager.pageCount && manager.pageCount > 0) {
            doc.copy(pageCount = manager.pageCount).also {
                withContext(Dispatchers.IO) { runCatching { dao.updateDocument(it) } }
            }
        } else doc

        rendererManager = manager
        _currentDocument.value = updatedDoc
        _totalPages.value = manager.pageCount
        _currentPage.value = updatedDoc.lastReadPage.coerceIn(0, (manager.pageCount - 1).coerceAtLeast(0))
        _colorFilter.value = updatedDoc.colorFilter
        _readingMode.value = updatedDoc.readingMode
        _currentScreen.value = navigateAfter
        _pageBitmaps.value = emptyMap()
        _currentPageTextLayout.value = null
        _acroFormState.value = PdfAcroFormEngine.AcroFormDocumentState()
        _acroFormDraftValues.value = emptyMap()
        pageLayoutCache.clear()
        cachedLayoutFileKey = "${originalFile.absolutePath}_${originalFile.lastModified()}_protected"
        annotationMutex.withLock {
            undoStack.clear()
            redoStack.clear()
            syncUndoRedoFlags()
        }

        loadAnnotationsForDoc(updatedDoc.id)
        observeBookmarksForDoc(updatedDoc.id)
        loadAcroFormFields(originalFile)
        withContext(Dispatchers.IO) {
            dao.updateProgress(updatedDoc.id, _currentPage.value)
        }

        renderPage(_currentPage.value)
        if (_currentPage.value + 1 < manager.pageCount) renderPage(_currentPage.value + 1)
        loadPageTextLayout(_currentPage.value)
        return true
    }

    fun loadAcroFormFields(file: File) {
        viewModelScope.launch(Dispatchers.IO) {
            val doc = _currentDocument.value
            val pwd = activeSessionPassword(doc).orEmpty()
            val readable = if (doc != null && File(doc.filePath).absolutePath == file.absolutePath) {
                activeReadableFile(doc)
            } else file
            val state = PdfAcroFormEngine.inspectAcroForm(getApplication(), readable, password = pwd)
            withContext(Dispatchers.Main) {
                if (_currentDocument.value?.filePath == file.absolutePath) {
                    _acroFormState.value = state
                    _acroFormDraftValues.value = state.fields.associate { it.qualifiedName to it.currentValue }
                }
            }
        }
    }

    fun updateAcroFormDraftValue(qualifiedName: String, value: String) {
        _acroFormDraftValues.update { current ->
            current.toMutableMap().apply { put(qualifiedName, value) }
        }
    }

    fun resetAcroForm(doc: DocumentEntity, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val pwd = activeSessionPassword(doc).orEmpty()
            val tempOut = File(context.cacheDir, "acro_reset_${doc.id}_${System.currentTimeMillis()}.pdf")
            val ok = PdfAcroFormEngine.resetAcroFormValues(context, sourceFile, tempOut, password = pwd)
            if (ok) {
                withContext(Dispatchers.Main) {
                    // Reload defaults cleanly into draft map
                }
                rendererManager?.close()
                rendererManager = null
                val committed = PdfBoxVectorEngine.commitTempFileAtomically(tempOut, sourceFile)
                if (committed) {
                    val freshState = PdfAcroFormEngine.inspectAcroForm(context, sourceFile, password = pwd)
                    val newManager = runCatching {
                        PdfRendererManager(sourceFile, password = pwd.ifEmpty { null })
                    }.getOrNull()
                    val updatedDoc = doc.copy(fileSizeBytes = sourceFile.length())
                    dao.updateDocument(updatedDoc)
                    withContext(Dispatchers.Main) {
                        rendererManager = newManager
                        _currentDocument.value = updatedDoc
                        _pageBitmaps.value = emptyMap()
                        _acroFormState.value = freshState
                        _acroFormDraftValues.value = freshState.fields.associate { it.qualifiedName to it.currentValue }
                        renderPage(_currentPage.value)
                        _statusMessage.value = "Form fields reset to default values"
                        onDone(true)
                    }
                } else {
                    runCatching { tempOut.delete() }
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Failed to commit reset form PDF"
                        onDone(false)
                    }
                }
            } else {
                runCatching { tempOut.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Could not reset form fields"
                    onDone(false)
                }
            }
        }
    }

    fun saveAcroForm(
        doc: DocumentEntity,
        flatten: Boolean = false,
        overwriteOriginal: Boolean = !flatten,
        onDone: (DocumentEntity?) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val draftValues = _acroFormDraftValues.value

            val targetOut = if (overwriteOriginal && !flatten) {
                File(context.cacheDir, "acro_save_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val outDir = File(context.filesDir, "filled_pdfs").apply { if (!exists()) mkdirs() }
                val base = StorageRenameCoordinator.sanitizeForStorageFileName(doc.title, fallback = "Form")
                val suffix = if (flatten) "flattened_form" else "filled"
                var candidate = File(outDir, "${base}_${suffix}.pdf")
                var idx = 1
                while (candidate.exists()) {
                    candidate = File(outDir, "${base}_${suffix}_$idx.pdf")
                    idx++
                }
                candidate
            }

            val ok = PdfAcroFormEngine.saveAcroFormValues(
                context = context,
                sourceFile = sourceFile,
                outputFile = targetOut,
                fieldValues = draftValues,
                flatten = flatten
            )

            if (!ok || !targetOut.exists() || targetOut.length() == 0L) {
                runCatching { targetOut.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = if (flatten) "Failed to flatten form PDF" else "Failed to save form values"
                    onDone(null)
                }
                return@launch
            }

            if (overwriteOriginal && !flatten) {
                rendererManager?.close()
                rendererManager = null
                val committed = PdfBoxVectorEngine.commitTempFileAtomically(targetOut, sourceFile)
                if (committed) {
                    val newManager = runCatching { PdfRendererManager(sourceFile) }.getOrNull()
                    val freshState = PdfAcroFormEngine.inspectAcroForm(context, sourceFile)
                    val updatedDoc = doc.copy(
                        fileSizeBytes = sourceFile.length(),
                        lastOpenedTimestamp = System.currentTimeMillis()
                    )
                    dao.updateDocument(updatedDoc)
                    withContext(Dispatchers.Main) {
                        rendererManager = newManager
                        _currentDocument.value = updatedDoc
                        _pageBitmaps.value = emptyMap()
                        _acroFormState.value = freshState
                        _acroFormDraftValues.value = freshState.fields.associate { it.qualifiedName to it.currentValue }
                        renderPage(_currentPage.value)
                        _statusMessage.value = "Interactive form saved (fields remain editable)"
                        onDone(updatedDoc)
                    }
                } else {
                    runCatching { targetOut.delete() }
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Failed to overwrite original PDF"
                        onDone(null)
                    }
                }
            } else {
                val pages = countPdfPagesSafely(targetOut)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(targetOut).toString(),
                    title = targetOut.nameWithoutExtension,
                    filePath = targetOut.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = targetOut.length(),
                    lastOpenedTimestamp = System.currentTimeMillis(),
                    folderCategory = doc.folderCategory
                )
                val newId = dao.insertDocument(newDoc)
                val saved = newDoc.copy(id = newId)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = if (flatten) {
                        "Flattened form PDF saved: ${saved.title}.pdf"
                    } else {
                        "Editable form copy saved: ${saved.title}.pdf"
                    }
                    openDocument(saved)
                    onDone(saved)
                }
            }
        }
    }

    // In-Document Search State
    private val _isSearchActive = MutableStateFlow(false)
    val isSearchActive: StateFlow<Boolean> = _isSearchActive.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<Int>>(emptyList())
    val searchResults: StateFlow<List<Int>> = _searchResults.asStateFlow()

    private val _currentSearchMatchIndex = MutableStateFlow(0)
    val currentSearchMatchIndex: StateFlow<Int> = _currentSearchMatchIndex.asStateFlow()

    fun toggleSearch(active: Boolean? = null) {
        val next = active ?: !_isSearchActive.value
        _isSearchActive.value = next
        if (!next) {
            _searchQuery.value = ""
            _searchResults.value = emptyList()
            _currentSearchMatchIndex.value = 0
        }
    }

    fun performSearch(query: String) {
        _searchQuery.value = query
        if (query.isBlank()) {
            _searchResults.value = emptyList()
            _currentSearchMatchIndex.value = 0
            return
        }
        val doc = _currentDocument.value ?: return
        val total = _totalPages.value
        val q = query.trim().lowercase()

        viewModelScope.launch(Dispatchers.IO) {
            val matches = mutableListOf<Int>()
            val pdfFile = File(doc.filePath)

            for (p in 0 until total) {
                var matched = false

                // 1. Full-text extraction from PDF page streams
                if (pdfFile.exists() && pdfFile.length() > 0L) {
                    val extractedText = extractPdfPageText(pdfFile, p)
                    if (extractedText.lowercase().contains(q)) {
                        matched = true
                    }
                }

                // 2. Search annotations on this page (text box, sticky note, typed signature)
                if (!matched) {
                    val pageAnn = _currentAnnotations.value.filter { it.pageIndex == p }
                    if (pageAnn.any { it.textContent.lowercase().contains(q) }) {
                        matched = true
                    }
                }

                // 3. Search document title or page number ("3", "page 3")
                if (!matched) {
                    if (doc.title.lowercase().contains(q) || q == "${p + 1}" || q == "page ${p + 1}") {
                        matched = true
                    }
                }

                if (matched) {
                    matches.add(p)
                }
            }

            withContext(Dispatchers.Main) {
                _searchResults.value = matches
                _currentSearchMatchIndex.value = 0
                if (matches.isNotEmpty()) {
                    setCurrentPage(matches[0])
                }
            }
        }
    }

    private var cachedExtractedPath: String? = null
    private var cachedExtractedPages: List<com.example.data.pdf.PdfTextExtractor.ExtractedPage> = emptyList()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cacheFiles = application.cacheDir.listFiles()
                cacheFiles?.forEach { file ->
                    if (file.name.startsWith("imp_ppt_") || file.name.startsWith("temp_ppt_") || file.name.startsWith("ppt_media_")) {
                        file.deleteRecursively()
                    }
                }
                ShareCoordinator.cleanupExpiredStaging(application)
            } catch (_: Exception) {}
        }
        removeSampleFiles()
        scanDeviceDocuments()
    }

    private fun countPdfPagesSafely(file: File): Int {
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                android.graphics.pdf.PdfRenderer(pfd).use { renderer ->
                    return renderer.pageCount
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
        }
        return PdfBoxVectorEngine.getPageCount(getApplication(), file).coerceAtLeast(1)
    }

    private fun extractPdfPageText(file: File, pageIndex: Int): String {
        return try {
            val doc = _currentDocument.value
            val pwd = activeSessionPassword(doc)
            val readable = if (doc != null && File(doc.filePath).absolutePath == file.absolutePath) {
                activeReadableFile(doc)
            } else file
            if (!pwd.isNullOrEmpty() && readable == file) {
                // Native PDFBox extraction when file is encrypted in-place
                return PdfTextLayoutEngine.extractPageLayout(getApplication(), file, pageIndex, password = pwd).fullText
            }
            val cacheKey = "${readable.absolutePath}_${readable.lastModified()}"
            if (cachedExtractedPath != cacheKey) {
                cachedExtractedPages = com.example.data.pdf.PdfTextExtractor.extractPages(readable)
                cachedExtractedPath = cacheKey
            }
            cachedExtractedPages.getOrNull(pageIndex)?.fullText ?: ""
        } catch (e: Exception) {
            android.util.Log.e("PdfViewModel", "Failed to extract text from page $pageIndex", e)
            ""
        }
    }

    fun nextSearchMatch() {
        val results = _searchResults.value
        if (results.isEmpty()) return
        val nextIdx = (_currentSearchMatchIndex.value + 1) % results.size
        _currentSearchMatchIndex.value = nextIdx
        setCurrentPage(results[nextIdx])
    }

    fun previousSearchMatch() {
        val results = _searchResults.value
        if (results.isEmpty()) return
        val prevIdx = if (_currentSearchMatchIndex.value - 1 < 0) results.size - 1 else _currentSearchMatchIndex.value - 1
        _currentSearchMatchIndex.value = prevIdx
        setCurrentPage(results[prevIdx])
    }

    fun openDocument(doc: DocumentEntity, navigateAfter: AppScreen = AppScreen.READER) {
        viewModelScope.launch {
            val file = File(doc.filePath)
            if (!file.exists()) {
                _statusMessage.value = "Document file not found"
                return@launch
            }

            val docKey = docKeyFor(doc)
            val encStatus = withContext(Dispatchers.IO) {
                PdfEncryptionDetector.detectProtection(getApplication(), file)
            }
            when (encStatus) {
                PdfEncryptionDetector.ProtectionStatus.MISSING_FILE -> {
                    _statusMessage.value = PdfSecurityEngine.PdfUnlockError.MissingFile.userMessage
                    return@launch
                }
                PdfEncryptionDetector.ProtectionStatus.CORRUPTED -> {
                    _statusMessage.value = PdfSecurityEngine.PdfUnlockError.CorruptedPdf.userMessage
                    return@launch
                }
                PdfEncryptionDetector.ProtectionStatus.UNSUPPORTED_ENCRYPTION -> {
                    _statusMessage.value = PdfSecurityEngine.PdfUnlockError.UnsupportedEncryption.userMessage
                    return@launch
                }
                PdfEncryptionDetector.ProtectionStatus.PASSWORD_REQUIRED -> {
                    markDocumentLockedState(docKey, doc.filePath, isLocked = true)
                    val activePwd = ProtectedSessionManager.getActivePasswordFor(docKey)
                    val activePerms = ProtectedSessionManager.getActivePermissionsFor(docKey)
                    if (activePwd == null || activePerms == null) {
                        // Terminate any prior protected session before prompting for a different PDF.
                        ProtectedSessionManager.lockNow()
                        val hash = ProtectedPdfKeystoreStore.computeDocKeyHash(docKey)
                        val hasSaved = ProtectedPdfKeystoreStore.hasCredentialByHash(getApplication(), hash)
                        _pendingUnlockRequest.value = PendingUnlockRequest(
                            doc = doc,
                            docKey = docKey,
                            docKeyHash = hash,
                            fileName = doc.title.ifBlank { file.nameWithoutExtension }.let {
                                if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf"
                            },
                            navigateAfter = navigateAfter,
                            isVerifying = false,
                            errorMessage = null,
                            hasSavedBiometricCredential = hasSaved
                        )
                        return@launch
                    }
                    // Already unlocked in memory for this exact document
                    openWithVerifiedPassword(
                        doc = doc,
                        exactPassword = activePwd,
                        verifiedInfo = PdfSecurityEngine.VerifiedPdfInfo(
                            pageCount = doc.pageCount,
                            isEncrypted = true,
                            permissions = activePerms
                        ),
                        navigateAfter = navigateAfter
                    )
                    return@launch
                }
                else -> {
                    // Unencrypted or owner-restricted-only PDF: lock any prior protected session.
                    markDocumentLockedState(docKey, doc.filePath, isLocked = false)
                    ProtectedSessionManager.lockNow()
                }
            }

            withContext(Dispatchers.IO) {
                rendererManager?.close()
                rendererManager = null
            }

            try {
                val manager = withContext(Dispatchers.IO) { PdfRendererManager(file) }
                rendererManager = manager
                _currentDocument.value = doc
                _totalPages.value = manager.pageCount
                _currentPage.value = doc.lastReadPage.coerceIn(0, (manager.pageCount - 1).coerceAtLeast(0))
                _colorFilter.value = doc.colorFilter
                _readingMode.value = doc.readingMode
                _currentScreen.value = navigateAfter
                _pageBitmaps.value = emptyMap()
                _currentPageTextLayout.value = null
                _acroFormState.value = PdfAcroFormEngine.AcroFormDocumentState()
                _acroFormDraftValues.value = emptyMap()
                pageLayoutCache.clear()
                cachedLayoutFileKey = "${file.absolutePath}_${file.lastModified()}"
                annotationMutex.withLock {
                    undoStack.clear()
                    redoStack.clear()
                    syncUndoRedoFlags()
                }

                loadAnnotationsForDoc(doc.id)
                observeBookmarksForDoc(doc.id)
                loadAcroFormFields(file)
                withContext(Dispatchers.IO) {
                    dao.updateProgress(doc.id, _currentPage.value)
                }

                renderPage(_currentPage.value)
                if (_currentPage.value + 1 < manager.pageCount) renderPage(_currentPage.value + 1)
                loadPageTextLayout(_currentPage.value)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val mapped = PdfSecurityEngine.mapUnlockThrowable(t)
                if (mapped == PdfSecurityEngine.PdfUnlockError.IncorrectPassword) {
                    markDocumentLockedState(docKey, doc.filePath, isLocked = true)
                    val hash = ProtectedPdfKeystoreStore.computeDocKeyHash(docKey)
                    val hasSaved = ProtectedPdfKeystoreStore.hasCredentialByHash(getApplication(), hash)
                    _pendingUnlockRequest.value = PendingUnlockRequest(
                        doc = doc,
                        docKey = docKey,
                        docKeyHash = hash,
                        fileName = doc.title.ifBlank { file.nameWithoutExtension }.let {
                            if (it.endsWith(".pdf", ignoreCase = true)) it else "$it.pdf"
                        },
                        navigateAfter = navigateAfter,
                        hasSavedBiometricCredential = hasSaved
                    )
                } else {
                    _statusMessage.value = mapped.userMessage
                }
            }
        }
    }

    fun loadPageTextLayout(pageIndex: Int) {
        val doc = _currentDocument.value ?: return
        val file = File(doc.filePath)
        if (!file.exists()) return
        val pwd = activeSessionPassword(doc).orEmpty()
        val readable = activeReadableFile(doc)
        val fileKey = "${file.absolutePath}_${file.lastModified()}"
        if (cachedLayoutFileKey != fileKey) {
            cachedLayoutFileKey = fileKey
            pageLayoutCache.clear()
        }
        pageLayoutCache[pageIndex]?.let { cached ->
            if (pageIndex == _currentPage.value) {
                _currentPageTextLayout.value = cached
            }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val layout = PdfTextLayoutEngine.extractPageLayout(
                context = getApplication(),
                pdfFile = readable,
                pageIndex = pageIndex,
                password = if (readable == file) pwd else ""
            )
            pageLayoutCache[pageIndex] = layout
            if (_currentPage.value == pageIndex) {
                _currentPageTextLayout.value = layout
            }
        }
    }

    fun importPdfFromUri(uri: Uri, explicitMimeType: String? = null, navigateAfter: AppScreen = AppScreen.READER) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            try {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: Exception) {
                    try {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {}
                }

                // Validate MIME + actual stream signature (scans 1024 bytes for %PDF- or validates UTF text)
                val inspection = com.example.data.local.DocumentSignatureValidator.inspectUri(
                    context = context,
                    uri = uri,
                    explicitMimeType = explicitMimeType
                )
                val title = when (inspection) {
                    is com.example.data.local.DocumentSignatureValidator.ValidationResult.ValidTxt -> {
                        openTxtDocument(uri, inspection.displayName)
                        return@launch
                    }
                    is com.example.data.local.DocumentSignatureValidator.ValidationResult.Rejected -> {
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = inspection.reason
                        }
                        return@launch
                    }
                    is com.example.data.local.DocumentSignatureValidator.ValidationResult.ValidPdf -> {
                        inspection.displayName
                    }
                }

                val docsDir = File(context.filesDir, "imported_pdfs").apply { if (!exists()) mkdirs() }
                val baseTitle = StorageRenameCoordinator.sanitizeForStorageFileName(title, fallback = "Document")
                var destFile = File(docsDir, "$baseTitle.pdf")
                if (destFile.exists()) {
                    var suffix = 1
                    while (destFile.exists()) {
                        destFile = File(docsDir, "${baseTitle}_$suffix.pdf")
                        suffix++
                    }
                }

                try {
                    val availableBytes = runCatching {
                        android.os.StatFs(docsDir.absolutePath).availableBytes
                    }.getOrDefault(Long.MAX_VALUE)
                    if (availableBytes < 16L * 1024L * 1024L) {
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = PdfSecurityEngine.PdfUnlockError.InsufficientStorage.userMessage
                        }
                        return@launch
                    }

                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                        }
                    }

                    if (destFile.exists() && destFile.length() > 0) {
                        val encStatus = PdfEncryptionDetector.detectProtection(context, destFile)
                        val isPasswordRequired = encStatus == PdfEncryptionDetector.ProtectionStatus.PASSWORD_REQUIRED
                        val pages = if (isPasswordRequired) {
                            0
                        } else {
                            countPdfPagesSafely(destFile)
                        }
                        if (!isPasswordRequired && pages <= 0) {
                            runCatching { destFile.delete() }
                            withContext(Dispatchers.Main) {
                                _statusMessage.value = "PDF contains no readable pages."
                            }
                            return@launch
                        }
                        val externalSourceUri = if (uri.scheme == "content") uri.toString() else ""
                        val newDoc = DocumentEntity(
                            uriString = Uri.fromFile(destFile).toString(),
                            title = baseTitle,
                            filePath = destFile.absolutePath,
                            pageCount = pages,
                            fileSizeBytes = destFile.length(),
                            sourceUri = externalSourceUri
                        )
                        val id = dao.insertDocument(newDoc)
                        if (isPasswordRequired) {
                            markDocumentLockedState(destFile.absolutePath, destFile.absolutePath, isLocked = true)
                        }
                        withContext(Dispatchers.Main) {
                            openDocument(newDoc.copy(id = id), navigateAfter = navigateAfter)
                        }
                    } else {
                        runCatching { if (destFile.exists()) destFile.delete() }
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Selected file is empty."
                        }
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    runCatching { if (destFile.exists()) destFile.delete() }
                    throw t
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val mapped = PdfSecurityEngine.mapUnlockThrowable(t)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = mapped.userMessage
                }
            }
        }
    }

    fun registerScannedPdf(pdfFile: File, title: String, onRegistered: (DocumentEntity) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pages = countPdfPagesSafely(pdfFile)
                val cleanBase = StorageRenameCoordinator.sanitizeForStorageFileName(title, fallback = "Scan")
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(pdfFile).toString(),
                    title = cleanBase,
                    filePath = pdfFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = pdfFile.length(),
                    lastOpenedTimestamp = System.currentTimeMillis(),
                    folderCategory = "Scanned"
                )
                val id = dao.insertDocument(newDoc)
                val savedDoc = newDoc.copy(id = id)
                scanDeviceDocuments()
                withContext(Dispatchers.Main) {
                    onRegistered(savedDoc)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to register scanned document: ${e.localizedMessage}"
                }
            }
        }
    }

    private val inFlightRenderPages = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private var highResRenderJob: kotlinx.coroutines.Job? = null
    private var progressSaveJob: kotlinx.coroutines.Job? = null

    fun renderPage(pageIndex: Int) {
        val manager = rendererManager ?: return
        if (pageIndex < 0 || pageIndex >= manager.pageCount) return
        if (_pageBitmaps.value.containsKey(pageIndex)) return
        if (!inFlightRenderPages.add(pageIndex)) return

        viewModelScope.launch {
            try {
                val activeManager = rendererManager ?: return@launch
                if (activeManager !== manager) return@launch
                val bmp = activeManager.renderPage(pageIndex, densityDpi = 2)
                if (bmp != null && rendererManager === activeManager) {
                    val maxActiveBitmaps = if (activeManager.isLowMemoryDevice) 8 else 18
                    val current = _currentPage.value
                    _pageBitmaps.update { existing ->
                        val updated = existing.toMutableMap()
                        updated[pageIndex] = bmp
                        // Bound active bitmap memory footprint for low-RAM devices
                        if (updated.size > maxActiveBitmaps) {
                            val keysToEvict = updated.keys.sortedByDescending { kotlin.math.abs(it - current) }
                            for (k in keysToEvict.take(updated.size - maxActiveBitmaps)) {
                                updated.remove(k)
                            }
                        }
                        updated
                    }
                }
            } finally {
                inFlightRenderPages.remove(pageIndex)
            }
        }
    }

    fun renderPageHighRes(pageIndex: Int, zoomScale: Float) {
        highResRenderJob?.cancel()
        highResRenderJob = viewModelScope.launch {
            val manager = rendererManager ?: return@launch
            if (pageIndex < 0 || pageIndex >= manager.pageCount) return@launch
            if (!_is4KUltraClarityEnabled.value) return@launch

            val targetDpi = (zoomScale * 2.2f).toInt().coerceIn(3, 5)
            val bmp = manager.renderPage(pageIndex, densityDpi = targetDpi, autoSharpen4K = true)
            if (bmp != null && rendererManager === manager) {
                _pageBitmaps.update { existing ->
                    existing.toMutableMap().apply { put(pageIndex, bmp) }
                }
                _is4KActive.value = true
            }
        }
    }

    fun setCurrentPage(page: Int) {
        val total = _totalPages.value
        val clamped = page.coerceIn(0, (total - 1).coerceAtLeast(0))
        _currentPage.value = clamped
        renderPage(clamped)
        if (clamped + 1 < total) renderPage(clamped + 1)
        if (clamped - 1 >= 0) renderPage(clamped - 1)
        loadPageTextLayout(clamped)

        val doc = _currentDocument.value
        if (doc != null) {
            progressSaveJob?.cancel()
            progressSaveJob = viewModelScope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(350L)
                dao.updateProgress(doc.id, clamped)
            }
        }
    }

    fun toggleReadingMode() {
        val newMode = if (_readingMode.value == "VERTICAL") "HORIZONTAL" else "VERTICAL"
        _readingMode.value = newMode
    }

    fun cycleColorFilter() {
        val next = when (_colorFilter.value) {
            "NORMAL" -> "NIGHT"
            "NIGHT" -> "SEPIA"
            else -> "NORMAL"
        }
        _colorFilter.value = next
    }

    fun toggleFavorite(doc: DocumentEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.setFavorite(doc.id, !doc.isFavorite)
            if (_currentDocument.value?.id == doc.id) {
                _currentDocument.value = _currentDocument.value?.copy(isFavorite = !doc.isFavorite)
            }
        }
    }

    fun togglePin(doc: DocumentEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.setPinned(doc.id, !doc.isPinned)
            if (_currentDocument.value?.id == doc.id) {
                _currentDocument.value = _currentDocument.value?.copy(isPinned = !doc.isPinned)
            }
        }
    }

    fun updateDocumentCategory(doc: DocumentEntity, category: String) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.setFolderCategory(doc.id, category)
            if (_currentDocument.value?.id == doc.id) {
                _currentDocument.value = _currentDocument.value?.copy(folderCategory = category)
            }
        }
    }

    fun deleteDocument(
        doc: DocumentEntity,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (_currentDocument.value?.id == doc.id) {
                clearActiveDocumentSession()
            }
            var storageError: String? = null
            if (!doc.isSample) {
                try {
                    val f = File(doc.filePath)
                    if (f.exists()) {
                        f.delete()
                    }
                } catch (se: SecurityException) {
                    storageError = se.localizedMessage
                } catch (_: Exception) {}
            }
            dao.clearAllAnnotationsForDoc(doc.id)
            dao.deleteDocument(doc)
            ProtectedPdfKeystoreStore.removeCredential(getApplication(), docKeyFor(doc))
            ProtectedSessionManager.lockIfActiveFor(docKeyFor(doc))
            markDocumentLockedState(docKeyFor(doc), doc.filePath, isLocked = false)
            _deviceFiles.update { list ->
                list.filterNot { item ->
                    (doc.filePath.isNotBlank() && item.path.equals(doc.filePath, ignoreCase = true)) ||
                        item.uri.toString() == doc.uriString ||
                        (doc.sourceUri.isNotBlank() && item.uri.toString() == doc.sourceUri)
                }
            }
            val msg = if (storageError != null) {
                "Removed \"${doc.title}\" from library (device file requires Files app to delete)."
            } else {
                "Deleted \"${doc.title}\""
            }
            withContext(Dispatchers.Main) {
                _statusMessage.value = msg
                onResult(true, msg)
            }
        }
    }

    fun deleteDeviceFile(
        fileItem: com.example.data.local.DeviceFileItem,
        onResult: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val uriStr = fileItem.uri.toString()
            val matchingDoc = documents.value.firstOrNull { doc ->
                (fileItem.path.isNotBlank() && doc.filePath.equals(fileItem.path, ignoreCase = true)) ||
                    doc.uriString == uriStr ||
                    (doc.sourceUri.isNotBlank() && doc.sourceUri == uriStr)
            }
            if (matchingDoc != null && _currentDocument.value?.id == matchingDoc.id) {
                clearActiveDocumentSession()
            }

            var deleted = false
            var permissionBlocked = false

            if (fileItem.path.isNotBlank()) {
                try {
                    val f = File(fileItem.path)
                    if (!f.exists()) {
                        deleted = true
                    } else if (f.delete() || !f.exists()) {
                        deleted = true
                    }
                } catch (_: SecurityException) {
                    permissionBlocked = true
                } catch (_: Exception) {}
            }

            if (!deleted && fileItem.uri.scheme.equals("content", ignoreCase = true)) {
                try {
                    deleted = if (DocumentsContract.isDocumentUri(context, fileItem.uri)) {
                        DocumentsContract.deleteDocument(context.contentResolver, fileItem.uri)
                    } else {
                        context.contentResolver.delete(fileItem.uri, null, null) > 0
                    }
                } catch (_: SecurityException) {
                    permissionBlocked = true
                } catch (_: Exception) {}
            }

            if (deleted) {
                if (matchingDoc != null) {
                    dao.clearAllAnnotationsForDoc(matchingDoc.id)
                    dao.deleteDocument(matchingDoc)
                    ProtectedPdfKeystoreStore.removeCredential(context, docKeyFor(matchingDoc))
                    ProtectedSessionManager.lockIfActiveFor(docKeyFor(matchingDoc))
                }
                if (fileItem.path.isNotBlank()) {
                    ProtectedPdfKeystoreStore.removeCredential(context, fileItem.path)
                    markDocumentLockedState(fileItem.path, fileItem.path, isLocked = false)
                }
                _deviceFiles.update { list ->
                    list.filterNot { item ->
                        item.uri == fileItem.uri ||
                            (fileItem.path.isNotBlank() && item.path.equals(fileItem.path, ignoreCase = true))
                    }
                }
                val msg = "Deleted \"${fileItem.title}\""
                withContext(Dispatchers.Main) {
                    _statusMessage.value = msg
                    onResult(true, msg)
                }
            } else {
                val msg = if (permissionBlocked) {
                    "Android blocked deleting \"${fileItem.title}\". Grant All Files Access or delete it from your Files app."
                } else {
                    "Could not delete \"${fileItem.title}\". File may be on read-only storage."
                }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = msg
                    onResult(false, msg)
                }
            }
        }
    }

    private suspend fun clearActiveDocumentSession() {
        rendererManager?.close()
        rendererManager = null
        ProtectedSessionManager.lockNow()
        annotationMutex.withLock {
            undoStack.clear()
            redoStack.clear()
            syncUndoRedoFlags()
        }
        bookmarksJob?.cancel()
        withContext(Dispatchers.Main) {
            _currentDocument.value = null
            _pageBitmaps.value = emptyMap()
            _currentAnnotations.value = emptyList()
            _currentBookmarks.value = emptyList()
            _currentPageTextLayout.value = null
            _acroFormState.value = PdfAcroFormEngine.AcroFormDocumentState()
            _acroFormDraftValues.value = emptyMap()
            if (_currentScreen.value == AppScreen.READER || _currentScreen.value == AppScreen.PAGE_MANAGER) {
                _currentScreen.value = AppScreen.HOME
            }
        }
    }

    // --- Bookmarks ---
    private fun observeBookmarksForDoc(docId: Long) {
        bookmarksJob?.cancel()
        bookmarksJob = viewModelScope.launch {
            dao.getBookmarksForDoc(docId).collect { list ->
                _currentBookmarks.value = list
            }
        }
    }

    fun addBookmark(pageIndex: Int, label: String) {
        val doc = _currentDocument.value ?: return
        val cleanLabel = label.trim().ifBlank { "Page ${pageIndex + 1}" }
        viewModelScope.launch(Dispatchers.IO) {
            dao.insertBookmark(
                BookmarkEntity(
                    documentId = doc.id,
                    pageIndex = pageIndex,
                    label = cleanLabel
                )
            )
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Bookmark added: $cleanLabel"
            }
        }
    }

    fun deleteBookmark(bookmarkId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteBookmarkById(bookmarkId)
        }
    }

    // --- Rename Active Document & Storage Sync ---
    fun renameActiveDocument(
        newName: String,
        onResult: (StorageRenameCoordinator.RenameResult) -> Unit
    ) {
        val doc = _currentDocument.value ?: return
        viewModelScope.launch {
            val result = StorageRenameCoordinator.renameDocument(
                context = getApplication(),
                dao = dao,
                doc = doc,
                rawNewName = newName
            )
            if (result is StorageRenameCoordinator.RenameResult.Success) {
                val updated = result.updatedDoc
                _currentDocument.value = updated
                // Re-bind PdfRendererManager cleanly to the renamed file without resetting page or annotations
                withContext(Dispatchers.IO) {
                    val file = File(updated.filePath)
                    if (file.exists()) {
                        rendererManager?.close()
                        rendererManager = runCatching { PdfRendererManager(file) }.getOrNull()
                        cachedLayoutFileKey = "${file.absolutePath}_${file.lastModified()}"
                    }
                }
                _statusMessage.value = "Renamed to ${updated.title}.pdf"
            }
            onResult(result)
        }
    }

    fun saveRenamedCopyToUri(
        destinationUri: Uri,
        onDone: (Boolean) -> Unit
    ) {
        val doc = _currentDocument.value ?: run {
            onDone(false)
            return
        }
        viewModelScope.launch {
            val ok = StorageRenameCoordinator.saveCopyToDestinationUri(
                context = getApplication(),
                sourceFile = File(doc.filePath),
                destinationUri = destinationUri
            )
            _statusMessage.value = if (ok) "Saved renamed copy to selected folder." else "Failed to write copy."
            onDone(ok)
        }
    }

    // --- Annotation Actions + Undo / Redo ---
    private fun loadAnnotationsForDoc(docId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val list = dao.getAllAnnotationsForDoc(docId)
            annotationMutex.withLock {
                _currentAnnotations.value = list
            }
        }
    }

    fun setActiveTool(tool: AnnotationTool) {
        _activeTool.value = if (_activeTool.value == tool) AnnotationTool.NONE else tool
    }

    fun setActiveColor(color: Long) {
        _activeColor.value = color
    }

    fun setActiveStrokeWidth(width: Float) {
        _activeStrokeWidth.value = width
    }

    fun addAnnotation(
        pageIndex: Int,
        type: String,
        pointsJson: String = "",
        colorHex: Long = _activeColor.value,
        strokeWidth: Float = _activeStrokeWidth.value,
        posX: Float = 0f,
        posY: Float = 0f,
        width: Float = 0f,
        height: Float = 0f,
        textContent: String = "",
        opacity: Float = _activeOpacity.value,
        extraData: String = ""
    ) {
        val doc = _currentDocument.value ?: return
        val annotation = AnnotationEntity(
            documentId = doc.id,
            pageIndex = pageIndex,
            type = type,
            pointsJson = pointsJson,
            colorHex = colorHex,
            strokeWidth = strokeWidth,
            posX = posX,
            posY = posY,
            width = width,
            height = height,
            textContent = textContent,
            opacity = opacity,
            extraData = extraData
        )
        viewModelScope.launch(Dispatchers.IO) {
            annotationMutex.withLock {
                val id = dao.insertAnnotation(annotation)
                val saved = annotation.copy(id = id)
                _currentAnnotations.update { it + saved }
                undoStack.addLast(AnnotationAction.Added(saved))
                redoStack.clear()
                syncUndoRedoFlags()
            }
        }
    }

    fun deleteAnnotation(annotationId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            annotationMutex.withLock {
                val existing = _currentAnnotations.value.firstOrNull { it.id == annotationId }
                dao.deleteAnnotationById(annotationId)
                _currentAnnotations.update { list -> list.filter { it.id != annotationId } }
                if (existing != null) {
                    undoStack.addLast(AnnotationAction.Deleted(existing))
                    redoStack.clear()
                    syncUndoRedoFlags()
                }
            }
        }
    }

    fun clearPageAnnotations(pageIndex: Int) {
        val doc = _currentDocument.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            annotationMutex.withLock {
                val removed = _currentAnnotations.value.filter { it.pageIndex == pageIndex }
                dao.clearPageAnnotations(doc.id, pageIndex)
                _currentAnnotations.update { list -> list.filter { it.pageIndex != pageIndex } }
                if (removed.isNotEmpty()) {
                    undoStack.addLast(AnnotationAction.ClearedPage(removed))
                    redoStack.clear()
                    syncUndoRedoFlags()
                }
            }
        }
    }

    fun updateAnnotation(annotation: AnnotationEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            annotationMutex.withLock {
                val previous = _currentAnnotations.value.firstOrNull { it.id == annotation.id }
                dao.updateAnnotation(annotation)
                _currentAnnotations.update { list -> list.map { if (it.id == annotation.id) annotation else it } }
                if (previous != null && previous != annotation) {
                    undoStack.addLast(AnnotationAction.Updated(previous, annotation))
                    redoStack.clear()
                    syncUndoRedoFlags()
                }
            }
        }
    }

    fun undoLastAnnotation() {
        viewModelScope.launch(Dispatchers.IO) {
            annotationMutex.withLock {
                val action = undoStack.removeLastOrNull() ?: run {
                    syncUndoRedoFlags()
                    return@withLock
                }
                when (action) {
                    is AnnotationAction.Added -> {
                        dao.deleteAnnotationById(action.annotation.id)
                        _currentAnnotations.update { list -> list.filter { it.id != action.annotation.id } }
                    }
                    is AnnotationAction.Deleted -> {
                        val newId = dao.insertAnnotation(action.annotation.copy(id = 0))
                        val restored = action.annotation.copy(id = newId)
                        _currentAnnotations.update { it + restored }
                    }
                    is AnnotationAction.Updated -> {
                        dao.updateAnnotation(action.previous)
                        _currentAnnotations.update { list ->
                            list.map { if (it.id == action.previous.id) action.previous else it }
                        }
                    }
                    is AnnotationAction.ClearedPage -> {
                        val restoredList = action.removed.map { item ->
                            val newId = dao.insertAnnotation(item.copy(id = 0))
                            item.copy(id = newId)
                        }
                        _currentAnnotations.update { it + restoredList }
                    }
                }
                redoStack.addLast(action)
                syncUndoRedoFlags()
            }
        }
    }

    fun redoLastAnnotation() {
        viewModelScope.launch(Dispatchers.IO) {
            annotationMutex.withLock {
                val action = redoStack.removeLastOrNull() ?: run {
                    syncUndoRedoFlags()
                    return@withLock
                }
                var actionForUndo: AnnotationAction = action
                when (action) {
                    is AnnotationAction.Added -> {
                        val newId = dao.insertAnnotation(action.annotation.copy(id = 0))
                        val restored = action.annotation.copy(id = newId)
                        _currentAnnotations.update { it + restored }
                        actionForUndo = AnnotationAction.Added(restored)
                    }
                    is AnnotationAction.Deleted -> {
                        dao.deleteAnnotationById(action.annotation.id)
                        _currentAnnotations.update { list -> list.filter { it.id != action.annotation.id } }
                    }
                    is AnnotationAction.Updated -> {
                        dao.updateAnnotation(action.updated)
                        _currentAnnotations.update { list ->
                            list.map { if (it.id == action.updated.id) action.updated else it }
                        }
                    }
                    is AnnotationAction.ClearedPage -> {
                        action.removed.firstOrNull()?.let { sample ->
                            dao.clearPageAnnotations(sample.documentId, sample.pageIndex)
                            _currentAnnotations.update { list -> list.filter { it.pageIndex != sample.pageIndex } }
                        }
                    }
                }
                undoStack.addLast(actionForUndo)
                syncUndoRedoFlags()
            }
        }
    }

    fun addWhiteout(
        pageIndex: Int,
        posX: Float,
        posY: Float,
        width: Float = 0.25f,
        height: Float = 0.04f,
        replacementText: String = "",
        colorHex: Long = 0xFFFFFFFFL,
        isRedaction: Boolean = false
    ) {
        addAnnotation(
            pageIndex = pageIndex,
            type = if (isRedaction) "REDACT" else "WHITEOUT",
            posX = posX,
            posY = posY,
            width = width,
            height = height,
            colorHex = if (isRedaction) 0xFF000000L else colorHex,
            textContent = replacementText
        )
        _statusMessage.value = when {
            isRedaction -> "Redaction box marked (apply permanent sanitization to strip data)"
            replacementText.isNotBlank() -> "Text edited & replaced"
            else -> "Whiteout applied"
        }
    }

    // --- 5-Option Share Subsystem ---
    fun prepareShare(
        option: ShareCoordinator.ShareOption,
        customPdfName: String? = null,
        onResult: (Result<ShareCoordinator.PreparedShare>) -> Unit
    ) {
        val doc = _currentDocument.value
        if (doc == null) {
            onResult(Result.failure(IllegalStateException("No document is currently open to share.")))
            return
        }
        val pageIdx = _currentPage.value
        viewModelScope.launch {
            val res = ShareCoordinator.prepareShare(
                context = getApplication(),
                doc = doc,
                option = option,
                annotations = _currentAnnotations.value,
                activeWatermark = _activeWatermark.value,
                customPdfName = customPdfName,
                pageIndex = pageIdx,
                sessionPassword = activeSessionPassword(doc),
                decryptedSessionFile = ProtectedSessionManager.getActiveTempFileFor(docKeyFor(doc))
            )
            onResult(res)
        }
    }

    fun prepareShareForUnifiedDoc(
        doc: DocumentEntity?,
        deviceFile: com.example.data.local.DeviceFileItem?,
        option: ShareCoordinator.ShareOption,
        customName: String? = null,
        onResult: (Result<ShareCoordinator.PreparedShare>) -> Unit
    ) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val res = when {
                doc != null -> {
                    val savedAnnotations = withContext(Dispatchers.IO) {
                        dao.getAllAnnotationsForDoc(doc.id)
                    }
                    ShareCoordinator.prepareShare(
                        context = context,
                        doc = doc,
                        option = option,
                        annotations = savedAnnotations,
                        activeWatermark = if (_currentDocument.value?.id == doc.id) _activeWatermark.value else null,
                        customPdfName = customName,
                        pageIndex = doc.lastReadPage.coerceAtLeast(0),
                        sessionPassword = activeSessionPassword(doc),
                        decryptedSessionFile = ProtectedSessionManager.getActiveTempFileFor(docKeyFor(doc))
                    )
                }
                deviceFile != null -> {
                    ShareCoordinator.prepareShareForFile(
                        context = context,
                        filePath = deviceFile.path,
                        uriCandidates = listOf(deviceFile.uri.toString()),
                        displayTitle = deviceFile.title,
                        isPdf = deviceFile.fileType == com.example.data.local.DeviceFileType.PDF,
                        option = option,
                        customName = customName,
                        pageIndex = 0,
                        sessionPassword = ProtectedSessionManager.getActivePasswordForPath(deviceFile.path)
                    )
                }
                else -> Result.failure(IllegalStateException("No document selected to share."))
            }
            onResult(res)
        }
    }

    fun exportAnnotatedDocument(onExported: (File?) -> Unit) {
        val doc = _currentDocument.value ?: return
        viewModelScope.launch {
            val res = ShareCoordinator.prepareShare(
                context = getApplication(),
                doc = doc,
                option = ShareCoordinator.ShareOption.PDF_ORIGINAL_NAME,
                annotations = _currentAnnotations.value,
                activeWatermark = _activeWatermark.value,
                sessionPassword = activeSessionPassword(doc),
                decryptedSessionFile = ProtectedSessionManager.getActiveTempFileFor(docKeyFor(doc))
            )
            res.onSuccess { prepared ->
                _statusMessage.value = "PDF ready: ${prepared.displayName}"
                onExported(prepared.stagedFile)
            }.onFailure {
                _statusMessage.value = "Failed to export PDF"
                onExported(null)
            }
        }
    }

    fun saveDocumentWithAnnotations(
        doc: DocumentEntity,
        overwriteOriginal: Boolean = false,
        flattenAnnotations: Boolean = false,
        onDone: (DocumentEntity?) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val allAnnotations = dao.getAllAnnotationsForDoc(doc.id)
            val wm = _activeWatermark.value

            val targetOut = if (overwriteOriginal) {
                File(context.cacheDir, "save_ann_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val outDir = File(context.filesDir, "annotated_pdfs").apply { if (!exists()) mkdirs() }
                val base = StorageRenameCoordinator.sanitizeForStorageFileName(doc.title, fallback = "Annotated")
                val suffix = if (flattenAnnotations) "flattened" else "annotated"
                var candidate = File(outDir, "${base}_${suffix}.pdf")
                var idx = 1
                while (candidate.exists()) {
                    candidate = File(outDir, "${base}_${suffix}_$idx.pdf")
                    idx++
                }
                candidate
            }

            val annOk = if (allAnnotations.isNotEmpty()) {
                PdfExportEngine.exportAnnotatedPdf(
                    context = context,
                    sourceFile = sourceFile,
                    annotations = allAnnotations,
                    outputFile = targetOut,
                    flattenToBitmap = flattenAnnotations
                )
            } else {
                runCatching { sourceFile.copyTo(targetOut, overwrite = true) }.isSuccess
            }

            val finalOk = if (annOk && wm != null && (wm.text.isNotBlank() || !wm.imagePath.isNullOrBlank())) {
                val wmTemp = File(context.cacheDir, "save_ann_wm_${System.currentTimeMillis()}.pdf")
                val wmOk = DocumentConverterEngine.stampWatermarkOnPdf(targetOut, wmTemp, wm, context = context)
                if (wmOk && wmTemp.exists() && wmTemp.length() > 0L) {
                    val replaced = PdfBoxVectorEngine.commitTempFileAtomically(wmTemp, targetOut)
                    if (!replaced) runCatching { wmTemp.delete() }
                    replaced
                } else {
                    runCatching { wmTemp.delete() }
                    false
                }
            } else {
                annOk
            }

            if (!finalOk || !targetOut.exists() || targetOut.length() == 0L) {
                runCatching { targetOut.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to save annotated PDF"
                    onDone(null)
                }
                return@launch
            }

            if (overwriteOriginal) {
                rendererManager?.close()
                rendererManager = null
                val committed = PdfBoxVectorEngine.commitTempFileAtomically(targetOut, sourceFile)
                if (committed) {
                    dao.clearAllAnnotationsForDoc(doc.id)
                    val pages = countPdfPagesSafely(sourceFile)
                    val updatedDoc = doc.copy(
                        pageCount = pages,
                        fileSizeBytes = sourceFile.length(),
                        lastOpenedTimestamp = System.currentTimeMillis()
                    )
                    dao.updateDocument(updatedDoc)
                    cachedExtractedPath = null
                    cachedLayoutFileKey = ""
                    pageLayoutCache.clear()
                    withContext(Dispatchers.Main) {
                        _currentAnnotations.value = emptyList()
                        _activeWatermark.value = null
                        _statusMessage.value = if (flattenAnnotations) {
                            "Flattened annotations directly into PDF"
                        } else {
                            "Vector annotations saved directly into PDF"
                        }
                        openDocument(updatedDoc)
                        onDone(updatedDoc)
                    }
                } else {
                    runCatching { targetOut.delete() }
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Failed to overwrite original PDF"
                        onDone(null)
                    }
                }
            } else {
                val pages = countPdfPagesSafely(targetOut)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(targetOut).toString(),
                    title = targetOut.nameWithoutExtension,
                    filePath = targetOut.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = targetOut.length(),
                    lastOpenedTimestamp = System.currentTimeMillis(),
                    folderCategory = doc.folderCategory
                )
                val newId = dao.insertDocument(newDoc)
                val saved = newDoc.copy(id = newId)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Saved ${saved.title}.pdf"
                    openDocument(saved)
                    onDone(saved)
                }
            }
        }
    }

    // --- Document Conversion Engine Integrations ---

    fun convertPdfToImages(
        doc: DocumentEntity,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        dpiScale: Int = 2,
        pageIndices: List<Int>? = null,
        onDone: (List<File>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val images = DocumentConverterEngine.convertPdfToImages(
                context = context,
                pdfFile = sourceFile,
                outputFormat = format,
                dpiScale = dpiScale,
                pageIndices = pageIndices
            )
            withContext(Dispatchers.Main) {
                if (images.isNotEmpty()) {
                    _statusMessage.value = "Converted ${images.size} pages to ${if (format == Bitmap.CompressFormat.PNG) "PNG" else "JPG"} images!"
                } else {
                    _statusMessage.value = "Failed to convert PDF pages"
                }
                onDone(images)
            }
        }
    }

    fun convertImagesToPdfAdvanced(
        imageUris: List<Uri>,
        title: String,
        pageSize: DocumentConverterEngine.PdfPageSize = DocumentConverterEngine.PdfPageSize.A4,
        fitMode: DocumentConverterEngine.ImageFitMode = DocumentConverterEngine.ImageFitMode.FIT_WITH_MARGINS,
        compressionQuality: Int = 90,
        onDone: (DocumentEntity?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "converted_pdfs").apply { if (!exists()) mkdirs() }
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(title, fallback = "Photos_Compilation")
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

            val success = DocumentConverterEngine.convertImagesToPdfAdvanced(
                context = context,
                imageUris = imageUris,
                outputFile = outFile,
                pageSize = pageSize,
                fitMode = fitMode,
                compressionQuality = compressionQuality
            )

            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Created PDF with $pages pages!"
                    val inserted = newDoc.copy(id = id)
                    openDocument(inserted)
                    onDone(inserted)
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to convert images to PDF"
                    onDone(null)
                }
            }
        }
    }

    fun convertWordToPdf(
        wordUri: Uri,
        docTitle: String,
        onDone: (DocumentEntity?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "word_converted_pdfs").apply { if (!exists()) mkdirs() }
            val stripped = docTitle.replace(".docx", "", ignoreCase = true).replace(".doc", "", ignoreCase = true)
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(stripped, fallback = "Word_Document")
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

            val success = DocumentConverterEngine.convertWordToPdf(
                context = context,
                wordUri = wordUri,
                outputFile = outFile,
                docTitle = cleanTitle
            )

            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Converted Word to $pages-page PDF!"
                    val inserted = newDoc.copy(id = id)
                    openDocument(inserted)
                    onDone(inserted)
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to convert Word document"
                    onDone(null)
                }
            }
        }
    }

    fun convertPdfToWord(
        doc: DocumentEntity,
        onDone: (File?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "word_exports").apply { if (!exists()) mkdirs() }
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                doc.title.replace(".pdf", "", ignoreCase = true),
                fallback = "Exported_Document"
            )
            val outFile = File(docsDir, "${cleanTitle}_converted.docx")
            val sourceFile = File(doc.filePath)

            val outcome = DocumentConverterEngine.convertPdfToWordDetailed(
                context = context,
                pdfFile = sourceFile,
                outputDocxFile = outFile,
                docTitle = cleanTitle
            )

            withContext(Dispatchers.Main) {
                if (outcome.success) {
                    _statusMessage.value = outcome.conversionNote ?: "Converted PDF to Word (.docx)!"
                    onDone(outFile)
                } else {
                    _statusMessage.value = outcome.errorMessage ?: "Failed to convert PDF to Word"
                    onDone(null)
                }
            }
        }
    }

    fun convertPdfToTxt(
        doc: DocumentEntity,
        onDone: (File?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "txt_exports").apply { if (!exists()) mkdirs() }
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                doc.title.replace(".pdf", "", ignoreCase = true),
                fallback = "Exported_Text"
            )
            val outFile = File(docsDir, "${cleanTitle}_converted.txt")
            val sourceFile = File(doc.filePath)

            val success = DocumentConverterEngine.convertPdfToTxt(
                pdfFile = sourceFile,
                outputTxtFile = outFile,
                docTitle = cleanTitle,
                context = context
            )

            withContext(Dispatchers.Main) {
                if (success) {
                    _statusMessage.value = "Converted PDF to TXT!"
                    onDone(outFile)
                } else {
                    runCatching { if (outFile.exists()) outFile.delete() }
                    _statusMessage.value = "Failed to convert PDF to TXT"
                    onDone(null)
                }
            }
        }
    }

    fun convertTxtUriToPdf(
        txtUri: Uri,
        docTitle: String,
        onDone: (DocumentEntity?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "txt_converted_pdfs").apply { if (!exists()) mkdirs() }
            val stripped = docTitle.replace(".txt", "", ignoreCase = true)
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(stripped, fallback = "Text_Document")
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

            val success = DocumentConverterEngine.convertTxtToPdf(
                context = context,
                txtUri = txtUri,
                outputFile = outFile,
                docTitle = cleanTitle
            )

            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Converted TXT to $pages-page PDF!"
                    val inserted = newDoc.copy(id = id)
                    openDocument(inserted)
                    onDone(inserted)
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to convert TXT to PDF"
                    onDone(null)
                }
            }
        }
    }

    fun stampWatermarkOnDocument(
        doc: DocumentEntity,
        options: DocumentConverterEngine.WatermarkOptions,
        overwriteOriginal: Boolean = false,
        onDone: (DocumentEntity?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val cleanBase = StorageRenameCoordinator.sanitizeForStorageFileName(doc.title.replace(".pdf", "", ignoreCase = true))
            val cleanTitle = "${cleanBase}_watermarked"
            val outFile = if (overwriteOriginal) {
                File(context.cacheDir, "wm_overwrite_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val docsDir = File(context.filesDir, "watermarked_pdfs").apply { if (!exists()) mkdirs() }
                File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")
            }

            val success = DocumentConverterEngine.stampWatermarkOnPdf(
                sourcePdf = sourceFile,
                outputPdf = outFile,
                options = options,
                context = context
            )

            if (success && outFile.exists() && outFile.length() > 0L) {
                if (overwriteOriginal) {
                    rendererManager?.close()
                    rendererManager = null
                    val committed = PdfBoxVectorEngine.commitTempFileAtomically(outFile, sourceFile)
                    if (committed) {
                        val pages = countPdfPagesSafely(sourceFile)
                        val updatedDoc = doc.copy(
                            pageCount = pages,
                            fileSizeBytes = sourceFile.length(),
                            lastOpenedTimestamp = System.currentTimeMillis()
                        )
                        dao.updateDocument(updatedDoc)
                        cachedExtractedPath = null
                        cachedLayoutFileKey = ""
                        pageLayoutCache.clear()
                        withContext(Dispatchers.Main) {
                            _activeWatermark.value = null
                            _statusMessage.value = "Vector watermark stamped on original PDF!"
                            openDocument(updatedDoc)
                            onDone(updatedDoc)
                        }
                    } else {
                        runCatching { outFile.delete() }
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Failed to overwrite original PDF"
                            onDone(null)
                        }
                    }
                } else {
                    val pages = countPdfPagesSafely(outFile)
                    val newDoc = DocumentEntity(
                        uriString = Uri.fromFile(outFile).toString(),
                        title = cleanTitle,
                        filePath = outFile.absolutePath,
                        pageCount = pages,
                        fileSizeBytes = outFile.length(),
                        folderCategory = doc.folderCategory
                    )
                    val id = dao.insertDocument(newDoc)
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Watermark stamped on $pages pages!"
                        val inserted = newDoc.copy(id = id)
                        openDocument(inserted)
                        onDone(inserted)
                    }
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to apply watermark"
                    onDone(null)
                }
            }
        }
    }

    fun applyPageNumbering(
        doc: DocumentEntity,
        options: PdfPageNumberingEngine.PageNumberingOptions,
        overwriteOriginal: Boolean = false,
        onDone: (DocumentEntity?) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val cleanBase = StorageRenameCoordinator.sanitizeForStorageFileName(doc.title.replace(".pdf", "", ignoreCase = true))
            val outFile = if (overwriteOriginal) {
                File(context.cacheDir, "pgnum_overwrite_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val outDir = File(context.filesDir, "numbered_pdfs").apply { if (!exists()) mkdirs() }
                var candidate = File(outDir, "${cleanBase}_numbered.pdf")
                var idx = 1
                while (candidate.exists()) {
                    candidate = File(outDir, "${cleanBase}_numbered_$idx.pdf")
                    idx++
                }
                candidate
            }

            val success = PdfPageNumberingEngine.stampPageNumbers(
                context = context,
                sourceFile = sourceFile,
                outputFile = outFile,
                options = options
            )

            if (!success || !outFile.exists() || outFile.length() == 0L) {
                runCatching { outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to apply page numbers (check range or encryption)"
                    onDone(null)
                }
                return@launch
            }

            if (overwriteOriginal) {
                rendererManager?.close()
                rendererManager = null
                val committed = PdfBoxVectorEngine.commitTempFileAtomically(outFile, sourceFile)
                if (committed) {
                    val pages = countPdfPagesSafely(sourceFile)
                    val updatedDoc = doc.copy(
                        pageCount = pages,
                        fileSizeBytes = sourceFile.length(),
                        lastOpenedTimestamp = System.currentTimeMillis()
                    )
                    dao.updateDocument(updatedDoc)
                    cachedExtractedPath = null
                    cachedLayoutFileKey = ""
                    pageLayoutCache.clear()
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Vector page numbers added to PDF!"
                        openDocument(updatedDoc)
                        onDone(updatedDoc)
                    }
                } else {
                    runCatching { outFile.delete() }
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Failed to overwrite original PDF"
                        onDone(null)
                    }
                }
            } else {
                val pages = countPdfPagesSafely(outFile)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = outFile.nameWithoutExtension,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length(),
                    folderCategory = doc.folderCategory
                )
                val id = dao.insertDocument(newDoc)
                val inserted = newDoc.copy(id = id)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Saved ${inserted.title}.pdf with vector page numbers!"
                    openDocument(inserted)
                    onDone(inserted)
                }
            }
        }
    }

    // --- Signatures Vault ---
    fun saveSignature(title: String, pathsJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.insertSignature(SignatureEntity(title = title, pathsJson = pathsJson))
            _statusMessage.value = "Signature saved to vault!"
        }
    }

    fun deleteSignature(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteSignatureById(id)
        }
    }

    // --- Tools Hub Actions ---
    fun createPdfFromImages(imageUris: List<Uri>, title: String, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "scanned_pdfs")
            if (!docsDir.exists()) docsDir.mkdirs()

            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                title,
                fallback = "Scan_${System.currentTimeMillis()}"
            )
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

            val success = PdfExportEngine.convertImagesToPdf(context, imageUris, outFile)
            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "PDF created with $pages pages!"
                    openDocument(newDoc.copy(id = id))
                    onDone()
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to convert images to PDF"
                    onDone()
                }
            }
        }
    }

    fun mergePdfs(docsToMerge: List<DocumentEntity>, mergedTitle: String, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "merged_pdfs")
            if (!docsDir.exists()) docsDir.mkdirs()

            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                mergedTitle,
                fallback = "Merged_${System.currentTimeMillis()}"
            )
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

            val files = docsToMerge.map { File(it.filePath) }
            val success = PdfExportEngine.mergePdfs(files, outFile)
            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Merged into $pages-page document!"
                    openDocument(newDoc.copy(id = id))
                    onDone()
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to merge PDF documents"
                    onDone()
                }
            }
        }
    }

    fun mergePdfsFromItems(
        pdfItems: List<com.example.data.pdf.PdfMergeItem>,
        mergedTitle: String,
        insertSeparators: Boolean,
        onDone: (DocumentEntity?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "merged_pdfs")
            if (!docsDir.exists()) docsDir.mkdirs()

            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                mergedTitle,
                fallback = "Merged_${java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())}"
            )
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")

            val success = PdfExportEngine.mergePdfsFromUris(context, pdfItems, outFile, insertSeparators)
            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                val insertedDoc = newDoc.copy(id = id)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Merged ${pdfItems.size} files into $pages-page PDF!"
                    onDone(insertedDoc)
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to merge PDF documents"
                    onDone(null)
                }
            }
        }
    }

    fun organizeDocumentPages(
        doc: DocumentEntity,
        includedIndices: List<Int>,
        rotations: Map<Int, Int>,
        newTitle: String,
        overwriteOriginal: Boolean = false,
        onDone: () -> Unit
    ) {
        organizeDocumentPagesWithRotations(
            doc = doc,
            orderedPages = includedIndices.map { idx -> idx to (rotations[idx] ?: 0) },
            newTitle = newTitle,
            overwriteOriginal = overwriteOriginal,
            onDone = onDone
        )
    }

    fun organizeDocumentPagesWithRotations(
        doc: DocumentEntity,
        orderedPages: List<Pair<Int, Int>>,
        newTitle: String,
        overwriteOriginal: Boolean = false,
        onDone: () -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val source = File(doc.filePath)
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                newTitle,
                fallback = "${doc.title}_organized"
            )
            val outFile = if (overwriteOriginal) {
                File(context.cacheDir, "org_overwrite_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val docsDir = File(context.filesDir, "organized_pdfs").apply { if (!exists()) mkdirs() }
                File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")
            }

            val success = PdfExportEngine.organizePagesWithRotations(
                sourceFile = source,
                orderedPages = orderedPages,
                outputFile = outFile,
                context = context
            )
            if (success && outFile.exists() && outFile.length() > 0L) {
                if (overwriteOriginal) {
                    rendererManager?.close()
                    rendererManager = null
                    val committed = PdfBoxVectorEngine.commitTempFileAtomically(outFile, source)
                    if (committed) {
                        val pages = countPdfPagesSafely(source)
                        val updatedDoc = doc.copy(
                            pageCount = pages,
                            fileSizeBytes = source.length(),
                            lastOpenedTimestamp = System.currentTimeMillis()
                        )
                        dao.updateDocument(updatedDoc)
                        cachedExtractedPath = null
                        cachedLayoutFileKey = ""
                        pageLayoutCache.clear()
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Updated original PDF ($pages pages) losslessly!"
                            openDocument(updatedDoc)
                            onDone()
                        }
                    } else {
                        runCatching { outFile.delete() }
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Failed to overwrite original PDF"
                            onDone()
                        }
                    }
                } else {
                    val pages = countPdfPagesSafely(outFile)
                    val newDoc = DocumentEntity(
                        uriString = Uri.fromFile(outFile).toString(),
                        title = cleanTitle,
                        filePath = outFile.absolutePath,
                        pageCount = pages,
                        fileSizeBytes = outFile.length(),
                        folderCategory = doc.folderCategory
                    )
                    val id = dao.insertDocument(newDoc)
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Pages organized into new PDF!"
                        openDocument(newDoc.copy(id = id))
                        onDone()
                    }
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to organize pages"
                    onDone()
                }
            }
        }
    }

    fun deleteCurrentPage(
        doc: DocumentEntity,
        pageIndex: Int,
        onDone: (Boolean) -> Unit = {}
    ) {
        if (doc.pageCount <= 1) {
            _statusMessage.value = "Cannot delete the only page in the document"
            onDone(false)
            return
        }
        val remaining = (0 until doc.pageCount).filter { it != pageIndex }
        val newTargetPage = pageIndex.coerceAtMost(remaining.size - 1)
        val cleanTitle = if (doc.title.endsWith("_edited")) doc.title else "${doc.title}_edited"
        organizeDocumentPages(
            doc = doc,
            includedIndices = remaining,
            rotations = emptyMap(),
            newTitle = cleanTitle
        ) {
            setCurrentPage(newTargetPage)
            _statusMessage.value = "Page ${pageIndex + 1} deleted successfully"
            onDone(true)
        }
    }

    fun rotateCurrentDocumentPage(
        doc: DocumentEntity,
        pageIndex: Int,
        degrees: Int = 90,
        onDone: () -> Unit = {}
    ) {
        organizeDocumentPages(
            doc = doc,
            includedIndices = (0 until doc.pageCount).toList(),
            rotations = mapOf(pageIndex to degrees),
            newTitle = "${doc.title}_rotated"
        ) {
            _statusMessage.value = "Page ${pageIndex + 1} rotated"
            onDone()
        }
    }

    fun extractPagesToNewDocument(
        doc: DocumentEntity,
        includedIndices: List<Int>,
        rotations: Map<Int, Int>,
        newTitle: String,
        onDone: () -> Unit
    ) {
        extractPagesWithRotations(
            doc = doc,
            orderedPages = includedIndices.map { idx -> idx to (rotations[idx] ?: 0) },
            newTitle = newTitle,
            onDone = onDone
        )
    }

    fun extractPagesWithRotations(
        doc: DocumentEntity,
        orderedPages: List<Pair<Int, Int>>,
        newTitle: String,
        onDone: () -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val docsDir = File(context.filesDir, "extracted_pdfs")
            if (!docsDir.exists()) docsDir.mkdirs()

            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                newTitle,
                fallback = "${doc.title}_extracted"
            )
            val outFile = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")
            val source = File(doc.filePath)

            val success = PdfExportEngine.organizePagesWithRotations(
                sourceFile = source,
                orderedPages = orderedPages,
                outputFile = outFile,
                context = context
            )
            if (success && outFile.exists() && outFile.length() > 0L) {
                val pages = countPdfPagesSafely(outFile)

                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = cleanTitle,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length()
                )
                val id = dao.insertDocument(newDoc)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Extracted $pages pages into new PDF!"
                    openDocument(newDoc.copy(id = id))
                    onDone()
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to extract pages"
                    onDone()
                }
            }
        }
    }

    fun organizeDocumentPagesAdvanced(
        doc: DocumentEntity,
        slots: List<PdfExportEngine.PageSlotSpec>,
        newTitle: String,
        overwriteOriginal: Boolean = false,
        onDone: () -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val source = File(doc.filePath)
            val cleanTitle = StorageRenameCoordinator.sanitizeForStorageFileName(
                newTitle,
                fallback = "${doc.title}_organized"
            )
            val outFile = if (overwriteOriginal) {
                File(context.cacheDir, "org_adv_overwrite_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val docsDir = File(context.filesDir, "organized_pdfs").apply { if (!exists()) mkdirs() }
                File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.pdf")
            }
            val success = PdfExportEngine.organizePagesAdvanced(
                context = context,
                sourceFile = source,
                slots = slots,
                outputFile = outFile
            )
            if (success && outFile.exists() && outFile.length() > 0L) {
                if (overwriteOriginal) {
                    rendererManager?.close()
                    rendererManager = null
                    val committed = PdfBoxVectorEngine.commitTempFileAtomically(outFile, source)
                    if (committed) {
                        val pages = countPdfPagesSafely(source)
                        val updatedDoc = doc.copy(
                            pageCount = pages,
                            fileSizeBytes = source.length(),
                            lastOpenedTimestamp = System.currentTimeMillis()
                        )
                        dao.updateDocument(updatedDoc)
                        cachedExtractedPath = null
                        cachedLayoutFileKey = ""
                        pageLayoutCache.clear()
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Updated original document ($pages pages) losslessly!"
                            openDocument(updatedDoc)
                            onDone()
                        }
                    } else {
                        runCatching { outFile.delete() }
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Failed to overwrite original PDF"
                            onDone()
                        }
                    }
                } else {
                    val pages = countPdfPagesSafely(outFile)
                    val newDoc = DocumentEntity(
                        uriString = Uri.fromFile(outFile).toString(),
                        title = cleanTitle,
                        filePath = outFile.absolutePath,
                        pageCount = pages,
                        fileSizeBytes = outFile.length(),
                        folderCategory = doc.folderCategory
                    )
                    val id = dao.insertDocument(newDoc)
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Updated document ($pages pages) saved!"
                        openDocument(newDoc.copy(id = id))
                        onDone()
                    }
                }
            } else {
                runCatching { if (outFile.exists()) outFile.delete() }
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Failed to organize pages"
                    onDone()
                }
            }
        }
    }

    fun splitPdfDocument(
        doc: DocumentEntity,
        pageGroups: List<List<Int>>,
        baseTitle: String,
        onDone: (List<DocumentEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val splitDir = File(context.filesDir, "split_pdfs").apply { if (!exists()) mkdirs() }
            val createdFiles = PdfExportEngine.splitPdf(
                context = context,
                sourceFile = File(doc.filePath),
                outputDir = splitDir,
                baseTitle = baseTitle,
                pageGroups = pageGroups
            )
            val createdDocs = mutableListOf<DocumentEntity>()
            for (file in createdFiles) {
                val pages = runCatching { countPdfPagesSafely(file) }.getOrDefault(1)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(file).toString(),
                    title = file.nameWithoutExtension,
                    filePath = file.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = file.length(),
                    folderCategory = doc.folderCategory
                )
                val id = dao.insertDocument(newDoc)
                createdDocs.add(newDoc.copy(id = id))
            }
            withContext(Dispatchers.Main) {
                _statusMessage.value = if (createdDocs.isNotEmpty()) {
                    "Split into ${createdDocs.size} PDF files in your library!"
                } else {
                    "Unable to split PDF (verify page range or encryption)"
                }
                onDone(createdDocs)
            }
        }
    }

    fun detectDuplicatePages(
        doc: DocumentEntity,
        onResult: (List<PdfExportEngine.DuplicatePageMatch>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val matches = PdfExportEngine.detectDuplicatePages(getApplication(), File(doc.filePath))
            withContext(Dispatchers.Main) {
                _statusMessage.value = if (matches.isEmpty()) {
                    "No duplicate pages detected."
                } else {
                    "Found ${matches.size} likely duplicate page pair(s)."
                }
                onResult(matches)
            }
        }
    }

    fun batchRenameDocuments(
        docs: List<DocumentEntity>,
        prefix: String,
        startNumber: Int = 1,
        onDone: (Int, Int) -> Unit = { _, _ -> }
    ) {
        viewModelScope.launch {
            val cleanPrefix = StorageRenameCoordinator.sanitizeForStorageFileName(prefix, fallback = "Doc")
            var succeeded = 0
            var failed = 0
            docs.forEachIndexed { index, doc ->
                val num = (startNumber + index).toString().padStart(2, '0')
                val targetName = "${cleanPrefix}_$num"
                val result = StorageRenameCoordinator.renameDocument(
                    context = getApplication(),
                    dao = dao,
                    doc = doc,
                    rawNewName = targetName
                )
                if (result is StorageRenameCoordinator.RenameResult.Success) {
                    succeeded++
                    if (_currentDocument.value?.id == doc.id) {
                        _currentDocument.value = result.updatedDoc
                    }
                } else {
                    failed++
                }
            }
            _statusMessage.value = if (failed == 0) {
                "Renamed $succeeded document(s) cleanly."
            } else {
                "Renamed $succeeded document(s); $failed skipped/denied by storage."
            }
            onDone(succeeded, failed)
        }
    }

    fun batchUpdateCategory(docs: List<DocumentEntity>, category: String) {
        val cleanCategory = category.trim().ifBlank { "General" }
        viewModelScope.launch(Dispatchers.IO) {
            docs.forEach { dao.setFolderCategory(it.id, cleanCategory) }
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Assigned ${docs.size} document(s) to $cleanCategory"
            }
        }
    }

    fun batchDeleteDocuments(docs: List<DocumentEntity>) {
        viewModelScope.launch(Dispatchers.IO) {
            val activeId = _currentDocument.value?.id
            if (activeId != null && docs.any { it.id == activeId }) {
                clearActiveDocumentSession()
            }
            docs.forEach { doc ->
                dao.clearAllAnnotationsForDoc(doc.id)
                dao.deleteDocument(doc)
                try {
                    val f = File(doc.filePath)
                    if (f.exists() && !doc.isSample) f.delete()
                } catch (_: Exception) {}
            }
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Deleted ${docs.size} document(s)"
            }
        }
    }

    fun protectPdfWithPassword(
        sourceFile: File,
        baseTitle: String,
        userPassword: String,
        ownerPassword: String,
        allowPrinting: Boolean,
        allowCopying: Boolean,
        keyLengthBits: Int,
        onDone: (Result<DocumentEntity>) -> Unit
    ) {
        protectPdfWithPassword(
            sourceFile = sourceFile,
            baseTitle = baseTitle,
            userPassword = userPassword,
            ownerPassword = ownerPassword,
            permissions = PdfSecurityEngine.PermissionOptions(
                allowPrinting = allowPrinting,
                allowPrintingFaithful = allowPrinting,
                allowCopying = allowCopying,
                keyLengthBits = keyLengthBits
            ),
            onDone = onDone
        )
    }

    fun protectPdfWithPassword(
        sourceFile: File,
        baseTitle: String,
        userPassword: String,
        ownerPassword: String,
        permissions: PdfSecurityEngine.PermissionOptions,
        onDone: (Result<DocumentEntity>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val secDir = File(context.filesDir, "secured_pdfs").apply { if (!exists()) mkdirs() }
            val cleanBase = StorageRenameCoordinator.sanitizeForStorageFileName(baseTitle, fallback = "Document")
            var outFile = File(secDir, "${cleanBase}_protected.pdf")
            var suffix = 1
            while (outFile.exists()) {
                outFile = File(secDir, "${cleanBase}_protected_$suffix.pdf")
                suffix++
            }
            val res = PdfSecurityEngine.encryptPdf(
                context = context,
                sourceFile = sourceFile,
                outputFile = outFile,
                userPassword = userPassword,
                ownerPassword = ownerPassword,
                permissions = permissions
            )
            if (res.isSuccess) {
                val pages = runCatching { countPdfPagesSafely(outFile) }.getOrDefault(0)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = outFile.nameWithoutExtension,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length(),
                    lastOpenedTimestamp = System.currentTimeMillis()
                )
                val id = dao.insertDocument(newDoc)
                val saved = newDoc.copy(id = id)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "PDF encrypted (AES-${permissions.keyLengthBits}) -> ${saved.title}.pdf"
                    onDone(Result.success(saved))
                }
            } else {
                val err = res.exceptionOrNull() ?: IllegalStateException("Encryption failed.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Encryption failed."
                    onDone(Result.failure(err))
                }
            }
        }
    }

    fun protectUnifiedPdfWithPassword(
        doc: DocumentEntity?,
        deviceFile: com.example.data.local.DeviceFileItem?,
        userPassword: String,
        replaceOriginal: Boolean,
        allowPrinting: Boolean,
        allowCopying: Boolean,
        onDone: (Result<DocumentEntity>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            if (userPassword.isBlank()) {
                withContext(Dispatchers.Main) {
                    onDone(Result.failure(IllegalArgumentException("Password cannot be empty.")))
                }
                return@launch
            }

            val rawTitle = (doc?.title ?: deviceFile?.title ?: "Document")
                .trim()
                .let { if (it.endsWith(".pdf", ignoreCase = true)) it.dropLast(4) else it }
                .ifBlank { "Document" }
            val rawPath = doc?.filePath?.takeIf { it.isNotBlank() } ?: deviceFile?.path.orEmpty()
            val directFile = rawPath.takeIf { it.isNotBlank() }?.let { File(it) }
            var tempSource: File? = null

            val sourceFile: File? = if (directFile != null && directFile.exists() && directFile.length() > 0L && directFile.canRead()) {
                directFile
            } else {
                val uriList = listOfNotNull(
                    doc?.uriString?.takeIf { it.isNotBlank() },
                    doc?.sourceUri?.takeIf { it.isNotBlank() },
                    deviceFile?.uri?.toString()?.takeIf { it.isNotBlank() }
                )
                var copied: File? = null
                val candidate = File(context.cacheDir, "pwd_src_${System.currentTimeMillis()}.pdf")
                for (rawUri in uriList) {
                    try {
                        val u = Uri.parse(rawUri)
                        context.contentResolver.openInputStream(u)?.use { input ->
                            FileOutputStream(candidate).use { out -> input.copyTo(out) }
                        }
                        if (candidate.exists() && candidate.length() > 0L) {
                            copied = candidate
                            break
                        }
                    } catch (_: Exception) {
                        candidate.delete()
                    }
                }
                tempSource = copied
                copied
            }

            if (sourceFile == null || !sourceFile.exists() || sourceFile.length() == 0L) {
                val err = IllegalStateException("Could not read the source PDF file.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.message
                    onDone(Result.failure(err))
                }
                return@launch
            }

            val tempEncrypted = File(context.cacheDir, "pwd_out_${System.currentTimeMillis()}.pdf")
            try {
                val permissions = PdfSecurityEngine.PermissionOptions(
                    allowPrinting = allowPrinting,
                    allowPrintingFaithful = allowPrinting,
                    allowCopying = allowCopying,
                    keyLengthBits = 256
                )
                val encRes = PdfSecurityEngine.encryptPdf(
                    context = context,
                    sourceFile = sourceFile,
                    outputFile = tempEncrypted,
                    userPassword = userPassword,
                    ownerPassword = userPassword,
                    permissions = permissions
                )
                if (encRes.isFailure) {
                    val err = encRes.exceptionOrNull() ?: IllegalStateException("Failed to encrypt PDF.")
                    withContext(Dispatchers.Main) {
                        _statusMessage.value = err.localizedMessage ?: "Failed to encrypt PDF."
                        onDone(Result.failure(err))
                    }
                    return@launch
                }

                val canOverwrite = replaceOriginal &&
                    doc?.isSample != true &&
                    directFile != null &&
                    directFile.exists() &&
                    directFile.canWrite()

                if (canOverwrite && directFile != null) {
                    try {
                        tempEncrypted.inputStream().use { input ->
                            FileOutputStream(directFile, false).use { output -> input.copyTo(output) }
                        }
                        val updatedDoc = if (doc != null) {
                            val updated = doc.copy(
                                fileSizeBytes = directFile.length(),
                                lastOpenedTimestamp = System.currentTimeMillis()
                            )
                            dao.updateDocument(updated)
                            if (_currentDocument.value?.id == doc.id) {
                                clearActiveDocumentSession()
                            }
                            updated
                        } else {
                            val pages = runCatching { countPdfPagesSafely(directFile) }.getOrDefault(0)
                            val inserted = DocumentEntity(
                                uriString = Uri.fromFile(directFile).toString(),
                                title = directFile.nameWithoutExtension,
                                filePath = directFile.absolutePath,
                                pageCount = pages,
                                fileSizeBytes = directFile.length(),
                                lastOpenedTimestamp = System.currentTimeMillis()
                            )
                            inserted.copy(id = dao.insertDocument(inserted))
                        }
                        markDocumentLockedState(directFile.absolutePath, directFile.absolutePath, isLocked = true)
                        withContext(Dispatchers.Main) {
                            _statusMessage.value = "Password set (AES-256) on \"${updatedDoc.title}.pdf\""
                            onDone(Result.success(updatedDoc))
                        }
                        return@launch
                    } catch (_: Exception) {
                        // Fall through safely to creating a protected copy
                    }
                }

                val secDir = File(context.filesDir, "secured_pdfs").apply { if (!exists()) mkdirs() }
                val cleanBase = StorageRenameCoordinator.sanitizeForStorageFileName(rawTitle, fallback = "Document")
                var outFile = File(secDir, "${cleanBase}_protected.pdf")
                var suffix = 1
                while (outFile.exists()) {
                    outFile = File(secDir, "${cleanBase}_protected_$suffix.pdf")
                    suffix++
                }
                tempEncrypted.inputStream().use { input ->
                    FileOutputStream(outFile).use { output -> input.copyTo(output) }
                }
                val pages = runCatching { countPdfPagesSafely(outFile) }.getOrDefault(doc?.pageCount ?: 0)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = outFile.nameWithoutExtension,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length(),
                    lastOpenedTimestamp = System.currentTimeMillis()
                )
                val id = dao.insertDocument(newDoc)
                val saved = newDoc.copy(id = id)
                markDocumentLockedState(outFile.absolutePath, outFile.absolutePath, isLocked = true)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Password-protected PDF saved: ${saved.title}.pdf"
                    onDone(Result.success(saved))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _statusMessage.value = e.localizedMessage ?: "Failed to set password on PDF."
                    onDone(Result.failure(e))
                }
            } finally {
                tempEncrypted.delete()
                tempSource?.delete()
            }
        }
    }

    fun unlockProtectedPdf(
        sourceFile: File,
        baseTitle: String,
        password: String,
        onDone: (Result<DocumentEntity>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val secDir = File(context.filesDir, "secured_pdfs").apply { if (!exists()) mkdirs() }
            val cleanBase = StorageRenameCoordinator.sanitizeForStorageFileName(baseTitle, fallback = "Document")
            var outFile = File(secDir, "${cleanBase}_unlocked.pdf")
            var suffix = 1
            while (outFile.exists()) {
                outFile = File(secDir, "${cleanBase}_unlocked_$suffix.pdf")
                suffix++
            }
            val res = PdfSecurityEngine.decryptPdf(
                context = context,
                sourceFile = sourceFile,
                password = password,
                outputFile = outFile
            )
            if (res.isSuccess) {
                val pages = runCatching { countPdfPagesSafely(outFile) }.getOrDefault(1)
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(outFile).toString(),
                    title = outFile.nameWithoutExtension,
                    filePath = outFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = outFile.length(),
                    lastOpenedTimestamp = System.currentTimeMillis()
                )
                val id = dao.insertDocument(newDoc)
                val saved = newDoc.copy(id = id)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Unlocked PDF saved: ${saved.title}.pdf"
                    onDone(Result.success(saved))
                }
            } else {
                val err = res.exceptionOrNull() ?: IllegalStateException("Unlock failed.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Unlock failed."
                    onDone(Result.failure(err))
                }
            }
        }
    }

    fun updatePdfMetadata(
        doc: DocumentEntity?,
        sourceFile: File,
        title: String,
        author: String,
        subject: String,
        keywords: String,
        onDone: (Result<String>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val outFile = if (doc != null) {
                sourceFile
            } else {
                val dir = File(context.filesDir, "edited_metadata").apply { if (!exists()) mkdirs() }
                File(dir, "${StorageRenameCoordinator.sanitizeForStorageFileName(title, "Document")}_meta.pdf")
            }
            val res = PdfSecurityEngine.updateMetadata(
                context = context,
                sourceFile = sourceFile,
                outputFile = outFile,
                title = title,
                author = author,
                subject = subject,
                keywords = keywords
            )
            if (res.isSuccess) {
                if (doc != null) {
                    dao.updateDocumentMetadata(
                        id = doc.id,
                        author = author.trim(),
                        subject = subject.trim(),
                        keywords = keywords.trim(),
                        fileSizeBytes = outFile.length()
                    )
                }
                withContext(Dispatchers.Main) {
                    val msg = "Updated PDF metadata on ${outFile.name}"
                    _statusMessage.value = msg
                    onDone(Result.success(msg))
                }
            } else {
                val err = res.exceptionOrNull() ?: IllegalStateException("Metadata update failed.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Metadata update failed."
                    onDone(Result.failure(err))
                }
            }
        }
    }

    fun batchCompressDocuments(
        docs: List<DocumentEntity>,
        preset: PdfCompressorEngine.CompressionPreset,
        onProgress: (Int, Int) -> Unit,
        onDone: (Int) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val outDir = File(context.filesDir, "compressed_pdfs").apply { if (!exists()) mkdirs() }
            var succeeded = 0
            docs.forEachIndexed { idx, doc ->
                val res = PdfCompressorEngine.compressPdf(
                    context = context,
                    inputFile = File(doc.filePath),
                    options = PdfCompressorEngine.CompressionOptions(preset = preset)
                )
                val produced = res.outputFile
                if (res.isSuccess && produced != null && produced.exists()) {
                    val dest = File(outDir, "${StorageRenameCoordinator.sanitizeForStorageFileName(doc.title)}_compressed_${System.currentTimeMillis()}.pdf")
                    produced.copyTo(dest, overwrite = true)
                    produced.delete()
                    val newDoc = DocumentEntity(
                        uriString = Uri.fromFile(dest).toString(),
                        title = "${doc.title}_compressed",
                        filePath = dest.absolutePath,
                        pageCount = res.pageCount.coerceAtLeast(1),
                        fileSizeBytes = dest.length(),
                        folderCategory = doc.folderCategory
                    )
                    dao.insertDocument(newDoc)
                    succeeded++
                }
                withContext(Dispatchers.Main) { onProgress(idx + 1, docs.size) }
            }
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Batch compressed $succeeded of ${docs.size} PDFs."
                onDone(succeeded)
            }
        }
    }

    fun batchWatermarkDocuments(
        docs: List<DocumentEntity>,
        options: DocumentConverterEngine.WatermarkOptions,
        onProgress: (Int, Int) -> Unit,
        onDone: (Int) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val outDir = File(context.filesDir, "watermarked_pdfs").apply { if (!exists()) mkdirs() }
            var succeeded = 0
            docs.forEachIndexed { idx, doc ->
                val dest = File(outDir, "${StorageRenameCoordinator.sanitizeForStorageFileName(doc.title)}_watermarked_${System.currentTimeMillis()}.pdf")
                val ok = DocumentConverterEngine.stampWatermarkOnPdf(File(doc.filePath), dest, options, context = context)
                if (ok && dest.exists() && dest.length() > 0L) {
                    val pages = runCatching { countPdfPagesSafely(dest) }.getOrDefault(doc.pageCount)
                    val newDoc = DocumentEntity(
                        uriString = Uri.fromFile(dest).toString(),
                        title = "${doc.title}_watermarked",
                        filePath = dest.absolutePath,
                        pageCount = pages,
                        fileSizeBytes = dest.length(),
                        folderCategory = doc.folderCategory
                    )
                    dao.insertDocument(newDoc)
                    succeeded++
                } else {
                    dest.delete()
                }
                withContext(Dispatchers.Main) { onProgress(idx + 1, docs.size) }
            }
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Batch watermarked $succeeded of ${docs.size} PDFs."
                onDone(succeeded)
            }
        }
    }

    fun applyPermanentRedaction(
        doc: DocumentEntity,
        overwriteOriginal: Boolean,
        onResult: (PdfRedactionEngine.RedactionResult) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            val allAnnotations = dao.getAllAnnotationsForDoc(doc.id)
            val targetOutFile = if (overwriteOriginal) {
                File(context.cacheDir, "redact_overwrite_${doc.id}_${System.currentTimeMillis()}.pdf")
            } else {
                val redactedDir = File(context.filesDir, "redacted_pdfs").apply { if (!exists()) mkdirs() }
                val base = StorageRenameCoordinator.sanitizeForStorageFileName(doc.title, fallback = "Document")
                var candidate = File(redactedDir, "${base}_redacted.pdf")
                var idx = 1
                while (candidate.exists()) {
                    candidate = File(redactedDir, "${base}_redacted_$idx.pdf")
                    idx++
                }
                candidate
            }

            val result = PdfRedactionEngine.applyPermanentRedaction(
                context = context,
                sourceFile = sourceFile,
                outputFile = targetOutFile,
                annotations = allAnnotations
            )

            if (!result.success || !result.verifiedUnrecoverable) {
                if (overwriteOriginal && targetOutFile.exists()) targetOutFile.delete()
                withContext(Dispatchers.Main) {
                    _statusMessage.value = result.errorMessage ?: "Permanent redaction verification failed."
                    onResult(result)
                }
                return@launch
            }

            if (overwriteOriginal) {
                try {
                    rendererManager?.close()
                    rendererManager = null
                    targetOutFile.copyTo(sourceFile, overwrite = true)
                    targetOutFile.delete()

                    // Scrub metadata columns & remove applied REDACT boxes from Room DB
                    allAnnotations.filter { it.type == "REDACT" }.forEach { dao.deleteAnnotationById(it.id) }
                    val updatedDoc = doc.copy(
                        fileSizeBytes = sourceFile.length(),
                        lastOpenedTimestamp = System.currentTimeMillis(),
                        author = "",
                        subject = "",
                        keywords = ""
                    )
                    dao.updateDocument(updatedDoc)
                    cachedExtractedPath = null
                    cachedLayoutFileKey = ""
                    pageLayoutCache.clear()

                    withContext(Dispatchers.Main) {
                        _statusMessage.value = "Permanent redaction verified & applied (${result.boxesApplied} box(es))."
                        openDocument(updatedDoc)
                        onResult(result.copy(outputFile = sourceFile))
                    }
                } catch (e: Exception) {
                    targetOutFile.delete()
                    withContext(Dispatchers.Main) {
                        val err = result.copy(
                            success = false,
                            verifiedUnrecoverable = false,
                            errorMessage = e.localizedMessage ?: "Failed to overwrite original PDF."
                        )
                        _statusMessage.value = err.errorMessage
                        onResult(err)
                    }
                }
            } else {
                val pages = runCatching { countPdfPagesSafely(targetOutFile) }.getOrDefault(doc.pageCount)
                val cleanTitle = targetOutFile.nameWithoutExtension
                val newDoc = DocumentEntity(
                    uriString = Uri.fromFile(targetOutFile).toString(),
                    title = cleanTitle,
                    filePath = targetOutFile.absolutePath,
                    pageCount = pages,
                    fileSizeBytes = targetOutFile.length(),
                    lastOpenedTimestamp = System.currentTimeMillis(),
                    folderCategory = doc.folderCategory
                )
                val newId = dao.insertDocument(newDoc)
                val savedDoc = newDoc.copy(id = newId)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Verified sanitized copy saved: $cleanTitle.pdf"
                    openDocument(savedDoc)
                    onResult(result)
                }
            }
        }
    }

    // --- Digital Signature Stamping onto Active or Target Document ---
    fun stampSignature(
        pageIndex: Int,
        isTyped: Boolean,
        typedText: String = "",
        strokePathsJson: String = "",
        colorHex: Long = 0xFF1E3A8AL,
        posX: Float = 0.60f,
        posY: Float = 0.80f,
        saveToVault: Boolean = false,
        vaultTitle: String = "My Signature",
        targetDoc: DocumentEntity? = null,
        rotationDegrees: Float = 0f,
        printedName: String = "",
        dateStamp: String = "",
        extraDataOverride: String? = null
    ) {
        val doc = targetDoc ?: _currentDocument.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (saveToVault) {
                val pathsToStore = if (isTyped) {
                    val typedObj = org.json.JSONObject()
                    typedObj.put("type", "TYPED")
                    typedObj.put("text", typedText)
                    typedObj.put("colorHex", colorHex)
                    typedObj.toString()
                } else {
                    strokePathsJson
                }
                dao.insertSignature(
                    SignatureEntity(
                        title = vaultTitle.ifBlank { if (isTyped) typedText else "Drawn Signature" },
                        pathsJson = pathsToStore
                    )
                )
            }

            val encodedMeta = extraDataOverride ?: PdfBoxVectorEngine.encodeSignatureMetadata(
                PdfBoxVectorEngine.SignatureMetadata(
                    rotationDegrees = rotationDegrees,
                    printedName = printedName,
                    dateStamp = dateStamp
                )
            )

            val annotation = AnnotationEntity(
                documentId = doc.id,
                pageIndex = pageIndex,
                type = if (isTyped) "TYPED_SIGNATURE" else "SIGNATURE",
                pointsJson = if (isTyped) "" else strokePathsJson,
                textContent = if (isTyped) typedText else "",
                colorHex = colorHex,
                strokeWidth = 26f,
                posX = posX,
                posY = posY,
                width = if (isTyped) 0f else 0.30f,
                height = if (isTyped) 0f else 0.12f,
                extraData = encodedMeta
            )
            annotationMutex.withLock {
                val id = dao.insertAnnotation(annotation)
                val saved = annotation.copy(id = id)
                if (_currentDocument.value?.id == doc.id) {
                    _currentAnnotations.update { it + saved }
                    undoStack.addLast(AnnotationAction.Added(saved))
                    redoStack.clear()
                    syncUndoRedoFlags()
                }
            }

            withContext(Dispatchers.Main) {
                if (_currentDocument.value?.id == doc.id) {
                    setCurrentPage(pageIndex)
                } else {
                    val updatedTarget = doc.copy(lastReadPage = pageIndex)
                    openDocument(updatedTarget)
                }
                _statusMessage.value = "Signature stamped on Page ${pageIndex + 1}!"
                _isSignatureDialogVisible.value = false
            }
        }
    }

    fun scrubPdfMetadata(
        doc: DocumentEntity?,
        sourceFile: File,
        password: String = "",
        saveAsNewCopy: Boolean = false,
        onDone: (Result<String>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val outFile = if (doc != null && !saveAsNewCopy) {
                sourceFile
            } else {
                val dir = File(context.filesDir, "scrubbed_pdfs").apply { if (!exists()) mkdirs() }
                val base = StorageRenameCoordinator.sanitizeForStorageFileName(
                    doc?.title ?: sourceFile.nameWithoutExtension,
                    "Document"
                )
                var candidate = File(dir, "${base}_clean.pdf")
                var idx = 1
                while (candidate.exists()) {
                    candidate = File(dir, "${base}_clean_$idx.pdf")
                    idx++
                }
                candidate
            }

            val res = PdfSecurityEngine.scrubAllMetadata(
                context = context,
                sourceFile = sourceFile,
                outputFile = outFile,
                password = password
            )
            if (res.isSuccess) {
                if (doc != null && !saveAsNewCopy) {
                    dao.updateDocumentMetadata(
                        id = doc.id,
                        author = "",
                        subject = "",
                        keywords = "",
                        fileSizeBytes = outFile.length()
                    )
                } else if (saveAsNewCopy) {
                    val pages = runCatching { countPdfPagesSafely(outFile) }.getOrDefault(doc?.pageCount ?: 1)
                    dao.insertDocument(
                        DocumentEntity(
                            uriString = Uri.fromFile(outFile).toString(),
                            title = outFile.nameWithoutExtension,
                            filePath = outFile.absolutePath,
                            pageCount = pages,
                            fileSizeBytes = outFile.length(),
                            lastOpenedTimestamp = System.currentTimeMillis()
                        )
                    )
                }
                withContext(Dispatchers.Main) {
                    val msg = "Privacy scrubber verified: Info & XMP metadata stripped from ${outFile.name}"
                    _statusMessage.value = msg
                    onDone(Result.success(msg))
                }
            } else {
                val err = res.exceptionOrNull() ?: IllegalStateException("Privacy scrub failed.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Privacy scrub failed."
                    onDone(Result.failure(err))
                }
            }
        }
    }

    fun findRedactionMatches(
        query: String,
        preset: PdfRedactionEngine.SensitivePatternPreset,
        currentPageOnly: Boolean,
        onResult: (Result<List<PdfRedactionEngine.SearchRedactMatch>>) -> Unit
    ) {
        val doc = _currentDocument.value ?: run {
            onResult(Result.failure(IllegalStateException("Open a PDF first.")))
            return
        }
        val pageFilter = if (currentPageOnly) _currentPage.value else null
        viewModelScope.launch(Dispatchers.IO) {
            val res = PdfRedactionEngine.findRedactionMatches(
                context = getApplication(),
                pdfFile = File(doc.filePath),
                query = query,
                preset = preset,
                pageIndexFilter = pageFilter
            )
            withContext(Dispatchers.Main) {
                onResult(res)
            }
        }
    }

    fun queueSearchRedactionMatches(
        matches: List<PdfRedactionEngine.SearchRedactMatch>,
        onDone: (Int) -> Unit = {}
    ) {
        val doc = _currentDocument.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            var count = 0
            annotationMutex.withLock {
                for (match in matches) {
                    for (box in match.boxes) {
                        val ann = AnnotationEntity(
                            documentId = doc.id,
                            pageIndex = match.pageIndex,
                            type = "REDACT",
                            posX = box.left,
                            posY = box.top,
                            width = box.width,
                            height = box.height,
                            colorHex = 0xFF000000L,
                            textContent = match.matchedText
                        )
                        val id = dao.insertAnnotation(ann)
                        val saved = ann.copy(id = id)
                        if (_currentDocument.value?.id == doc.id) {
                            _currentAnnotations.update { it + saved }
                        }
                        count++
                    }
                }
            }
            withContext(Dispatchers.Main) {
                if (count > 0) {
                    _statusMessage.value = "Queued $count redaction box(es) across ${matches.map { it.pageIndex }.distinct().size} page(s)."
                }
                onDone(count)
            }
        }
    }

    fun auditPendingRedactions(
        doc: DocumentEntity,
        onResult: (PdfRedactionEngine.RedactionAuditSummary) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val allAnns = dao.getAllAnnotationsForDoc(doc.id)
            val summary = PdfRedactionEngine.auditPendingRedactions(
                context = getApplication(),
                pdfFile = File(doc.filePath),
                annotations = allAnns
            )
            withContext(Dispatchers.Main) {
                onResult(summary)
            }
        }
    }

    // --- Private Document Vault (Feature 16) ---
    fun setVaultUnlocked(unlocked: Boolean) {
        _isVaultUnlocked.value = unlocked
        if (!unlocked) {
            lockVaultAndWipeDecrypted()
        } else {
            vaultBackgroundTimestampMs = 0L
        }
    }

    fun lockVaultAndWipeDecrypted() {
        _isVaultUnlocked.value = false
        wipeActiveVaultPreviewIfNeeded()
        viewModelScope.launch(Dispatchers.IO) {
            VaultCryptoEngine.wipeEphemeralDirectory(getApplication())
        }
    }

    fun onAppBackgrounded(isChangingConfigurations: Boolean = false) {
        ProtectedSessionManager.onAppBackgrounded(getApplication(), isChangingConfigurations)
        if (!_isVaultUnlocked.value) return
        val timeoutSec = VaultPreferences.getAutoLockSeconds(getApplication())
        if (timeoutSec == VaultPreferences.AUTO_LOCK_IMMEDIATE) {
            lockVaultAndWipeDecrypted()
        } else {
            vaultBackgroundTimestampMs = System.currentTimeMillis()
        }
    }

    fun onAppForegrounded() {
        val protectedExpired = ProtectedSessionManager.onAppForegrounded(getApplication())
        if (protectedExpired) {
            viewModelScope.launch {
                clearActiveDocumentSession()
                _statusMessage.value = "Protected PDF locked automatically."
            }
        }
        if (!_isVaultUnlocked.value) return
        val bgAt = vaultBackgroundTimestampMs
        if (bgAt > 0L) {
            val timeoutMs = VaultPreferences.getAutoLockSeconds(getApplication()) * 1000L
            if (System.currentTimeMillis() - bgAt >= timeoutMs) {
                lockVaultAndWipeDecrypted()
            }
            vaultBackgroundTimestampMs = 0L
        }
    }

    fun setVaultAutoLockSeconds(seconds: Int) {
        VaultPreferences.setAutoLockSeconds(getApplication(), seconds)
    }

    private fun wipeActiveVaultPreviewIfNeeded() {
        val activeEphemeral = _activeVaultEphemeralFile.value ?: return
        _activeVaultEphemeralFile.value = null
        val curDoc = _currentDocument.value
        if (curDoc != null && curDoc.filePath == activeEphemeral.absolutePath) {
            rendererManager?.close()
            rendererManager = null
            _currentDocument.value = null
            _pageBitmaps.value = emptyMap()
        }
        VaultCryptoEngine.wipeFileSecurely(activeEphemeral)
    }

    fun moveDocumentToVault(
        doc: DocumentEntity,
        onDone: (Result<VaultDocumentEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val sourceFile = File(doc.filePath)
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                val err = IllegalStateException("Document file does not exist.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.message
                    onDone(Result.failure(err))
                }
                return@launch
            }

            val vaultDir = VaultCryptoEngine.getVaultStorageDir(context)
            val safeName = StorageRenameCoordinator.sanitizeForStorageFileName(doc.title, fallback = "VaultDoc")
            val encFile = File(vaultDir, "${safeName}_${System.currentTimeMillis()}.vault")
            val encResult = VaultCryptoEngine.encryptFile(sourceFile, encFile)
            if (encResult.isFailure) {
                val err = encResult.exceptionOrNull() ?: IllegalStateException("Vault encryption failed.")
                encFile.delete()
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Vault encryption failed."
                    onDone(Result.failure(err))
                }
                return@launch
            }

            val entity = VaultDocumentEntity(
                title = doc.title,
                encryptedFilePath = encFile.absolutePath,
                originalFileSizeBytes = sourceFile.length(),
                pageCount = doc.pageCount,
                folderCategory = doc.folderCategory,
                author = doc.author,
                subject = doc.subject,
                keywords = doc.keywords
            )
            val newId = dao.insertVaultDocument(entity)
            val savedEntity = entity.copy(id = newId)

            // Remove unencrypted copy from main library & internal managed storage if local
            dao.clearAllAnnotationsForDoc(doc.id)
            dao.deleteDocument(doc)
            if (sourceFile.absolutePath.startsWith(context.filesDir.absolutePath)) {
                VaultCryptoEngine.wipeFileSecurely(sourceFile)
            }

            withContext(Dispatchers.Main) {
                _statusMessage.value = "Moved \"${doc.title}\" to encrypted Private Vault."
                onDone(Result.success(savedEntity))
            }
        }
    }

    fun importPdfToVault(
        uri: Uri,
        onDone: (Result<VaultDocumentEntity>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val ephemDir = VaultCryptoEngine.getEphemeralCacheDir(context)
            val tmpPlain = File(ephemDir, ".import_tmp_${System.nanoTime()}.pdf")
            try {
                var displayName = uri.lastPathSegment?.substringAfterLast('/')?.removeSuffix(".pdf") ?: "Vault Document"
                try {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) {
                            displayName = c.getString(idx)?.removeSuffix(".pdf") ?: displayName
                        }
                    }
                } catch (_: Exception) {}

                val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmpPlain).use { out -> input.copyTo(out) }
                    true
                } ?: false
                if (!copied || !tmpPlain.exists() || tmpPlain.length() == 0L) {
                    throw IllegalStateException("Could not read selected PDF.")
                }

                val pages = runCatching { countPdfPagesSafely(tmpPlain) }.getOrDefault(0)
                val vaultDir = VaultCryptoEngine.getVaultStorageDir(context)
                val safeName = StorageRenameCoordinator.sanitizeForStorageFileName(displayName, fallback = "VaultDoc")
                val encFile = File(vaultDir, "${safeName}_${System.currentTimeMillis()}.vault")
                VaultCryptoEngine.encryptFile(tmpPlain, encFile).getOrThrow()

                val entity = VaultDocumentEntity(
                    title = displayName,
                    encryptedFilePath = encFile.absolutePath,
                    originalFileSizeBytes = tmpPlain.length(),
                    pageCount = pages
                )
                val newId = dao.insertVaultDocument(entity)
                val saved = entity.copy(id = newId)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = "Imported \"$displayName\" into encrypted Private Vault."
                    onDone(Result.success(saved))
                }
            } catch (t: Throwable) {
                val err = if (t is Exception) t else RuntimeException(t)
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Vault import failed."
                    onDone(Result.failure(err))
                }
            } finally {
                VaultCryptoEngine.wipeFileSecurely(tmpPlain)
            }
        }
    }

    fun openVaultDocumentTemporarily(vaultDoc: VaultDocumentEntity) {
        if (!_isVaultUnlocked.value) {
            _statusMessage.value = "Unlock Private Vault first."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val encFile = File(vaultDoc.encryptedFilePath)
            val ephemDir = VaultCryptoEngine.getEphemeralCacheDir(context)
            val safeName = StorageRenameCoordinator.sanitizeForStorageFileName(vaultDoc.title, "VaultDoc")
            val tempPlain = File(ephemDir, "${safeName}_preview_${System.currentTimeMillis()}.pdf")

            val res = VaultCryptoEngine.decryptFileToTarget(encFile, tempPlain)
            if (res.isFailure) {
                withContext(Dispatchers.Main) {
                    _statusMessage.value = res.exceptionOrNull()?.localizedMessage ?: "Failed to decrypt vault document."
                }
                return@launch
            }

            dao.updateVaultLastAccessed(vaultDoc.id)
            val pageCount = runCatching { countPdfPagesSafely(tempPlain) }.getOrDefault(vaultDoc.pageCount.coerceAtLeast(1))
            val ephemeralDoc = DocumentEntity(
                id = -vaultDoc.id.coerceAtLeast(1L),
                uriString = Uri.fromFile(tempPlain).toString(),
                title = "${vaultDoc.title} (Vault)",
                filePath = tempPlain.absolutePath,
                pageCount = pageCount,
                fileSizeBytes = tempPlain.length(),
                folderCategory = "Vault"
            )
            withContext(Dispatchers.Main) {
                wipeActiveVaultPreviewIfNeeded()
                _activeVaultEphemeralFile.value = tempPlain
                openDocument(ephemeralDoc)
            }
        }
    }

    fun restoreVaultDocumentToLibrary(
        vaultDoc: VaultDocumentEntity,
        onDone: (Result<DocumentEntity>) -> Unit = {}
    ) {
        if (!_isVaultUnlocked.value) {
            onDone(Result.failure(IllegalStateException("Unlock Private Vault first.")))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val restoreDir = File(context.filesDir, "restored_pdfs").apply { if (!exists()) mkdirs() }
            val safeName = StorageRenameCoordinator.sanitizeForStorageFileName(vaultDoc.title, "Restored")
            var outFile = File(restoreDir, "$safeName.pdf")
            var idx = 1
            while (outFile.exists()) {
                outFile = File(restoreDir, "${safeName}_$idx.pdf")
                idx++
            }
            val encFile = File(vaultDoc.encryptedFilePath)
            val decRes = VaultCryptoEngine.decryptFileToTarget(encFile, outFile)
            if (decRes.isFailure) {
                val err = decRes.exceptionOrNull() ?: IllegalStateException("Decryption failed.")
                withContext(Dispatchers.Main) {
                    _statusMessage.value = err.localizedMessage ?: "Restore failed."
                    onDone(Result.failure(err))
                }
                return@launch
            }

            val pages = runCatching { countPdfPagesSafely(outFile) }.getOrDefault(vaultDoc.pageCount.coerceAtLeast(1))
            val restoredDoc = DocumentEntity(
                uriString = Uri.fromFile(outFile).toString(),
                title = vaultDoc.title,
                filePath = outFile.absolutePath,
                pageCount = pages,
                fileSizeBytes = outFile.length(),
                folderCategory = if (vaultDoc.folderCategory == "Vault") "General" else vaultDoc.folderCategory,
                author = vaultDoc.author,
                subject = vaultDoc.subject,
                keywords = vaultDoc.keywords,
                lastOpenedTimestamp = System.currentTimeMillis()
            )
            val newDocId = dao.insertDocument(restoredDoc)
            dao.deleteVaultDocument(vaultDoc)
            VaultCryptoEngine.wipeFileSecurely(encFile)

            val savedDoc = restoredDoc.copy(id = newDocId)
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Restored \"${vaultDoc.title}\" back to Library."
                onDone(Result.success(savedDoc))
            }
        }
    }

    fun deleteVaultDocument(vaultDoc: VaultDocumentEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteVaultDocument(vaultDoc)
            VaultCryptoEngine.wipeFileSecurely(File(vaultDoc.encryptedFilePath))
            VaultCryptoEngine.wipeFileSecurely(File(vaultDoc.encryptedThumbPath))
            withContext(Dispatchers.Main) {
                _statusMessage.value = "Deleted \"${vaultDoc.title}\" permanently from Vault."
            }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun toggleLiquidMode() {
        _isLiquidMode.value = !_isLiquidMode.value
    }

    fun startReadAloud(customText: String? = null) {
        val doc = _currentDocument.value ?: return
        val pageIdx = _currentPage.value
        val total = _totalPages.value
        if (!customText.isNullOrBlank()) {
            ttsManager.speak(customText)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val pdfFile = File(doc.filePath)
            val extracted = if (pdfFile.exists() && pdfFile.length() > 0L) {
                extractPdfPageText(pdfFile, pageIdx).trim()
            } else ""
            val textToSpeak = extracted.ifBlank {
                "Reading document: ${doc.title}. Page ${pageIdx + 1} of $total. This page appears to be an image or scanned sheet without embedded text."
            }
            withContext(Dispatchers.Main) {
                ttsManager.speak(textToSpeak)
            }
        }
    }

    fun stopReadAloud() {
        ttsManager.stop()
    }

    fun setTtsSpeed(speed: Float) {
        ttsManager.setSpeed(speed)
    }

    override fun onCleared() {
        super.onCleared()
        rendererManager?.close()
        ttsManager.shutdown()
        ProtectedSessionManager.lockNow()
        ProtectedSessionManager.unregisterScreenOffReceiver(getApplication())
        VaultCryptoEngine.wipeFileSecurely(_activeVaultEphemeralFile.value)
        VaultCryptoEngine.wipeEphemeralDirectory(getApplication())
    }
}
