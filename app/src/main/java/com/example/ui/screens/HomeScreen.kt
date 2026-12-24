package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.fps.DisplayRefreshRateManager
import com.example.data.local.DeviceDocumentScanner
import com.example.data.local.DeviceFileItem
import com.example.data.local.DeviceFileType
import com.example.data.local.DocumentEntity
import com.example.data.pdf.ShareCoordinator
import com.example.ui.AppScreen
import com.example.ui.PdfViewModel
import com.example.ui.components.AdfIcon
import com.example.ui.components.CoreSuiteMenuSheet
import com.example.ui.components.DeleteDocumentConfirmDialog
import com.example.ui.components.PDFViewer
import com.example.ui.components.PDFViewerDialog
import com.example.ui.components.RefreshRateDialog
import com.example.ui.components.SetDocumentPasswordDialog
import com.example.ui.components.ShareAppCard
import com.example.ui.components.ThemeSelectorDialog
import com.example.ui.screens.reader.ShareOptionsBottomSheet
import com.example.ui.theme.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import androidx.compose.foundation.BorderStroke

private val SelectedCardBorder = BorderStroke(2.dp, Brush.linearGradient(listOf(AdfElectricCyan, AdfVibrantBlue)))
private val LiquidCardBorder = BorderStroke(1.dp, LiquidGlassBorderGradient)
private val PdfCardBorder = BorderStroke(1.dp, Brush.linearGradient(listOf(AdfBorderSubtle, AdfCoral.copy(alpha = 0.25f))))
private val TextCardBorder = BorderStroke(1.dp, Brush.linearGradient(listOf(AdfBorderSubtle, Color(0xFF8B5CF6).copy(alpha = 0.25f))))
private val DefaultCardBorder = BorderStroke(1.dp, Brush.linearGradient(listOf(AdfBorderSubtle, AdfElectricCyan.copy(alpha = 0.25f))))
private val CardCornerShape = RoundedCornerShape(16.dp)
private val DocThumbShape = RoundedCornerShape(12.dp)
private val BadgeCornerShape = RoundedCornerShape(4.dp)

/**
 * Unified representation of a document for PDF (AIO) home list
 */
@Immutable
data class UnifiedDocItem(
    val id: String,
    val title: String,
    val isPdf: Boolean,
    val sizeBytes: Long,
    val dateModified: Long,
    val pageCount: Int = 0,
    val isFavorite: Boolean = false,
    val isPinned: Boolean = false,
    val folderCategory: String = "General",
    val isSample: Boolean = false,
    val fileType: DeviceFileType = DeviceFileType.PDF,
    val originalDoc: DocumentEntity? = null,
    val deviceFile: DeviceFileItem? = null,
    val formattedSize: String = "",
    val formattedDate: String = "",
    val isPasswordProtected: Boolean = false
)

private enum class LibrarySortOption(val label: String) {
    RECENT("Recent"),
    NAME_ASC("Name A-Z"),
    NAME_DESC("Name Z-A"),
    LARGEST("Largest"),
    MOST_PAGES("Most Pages")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: PdfViewModel,
    updateViewModel: com.example.update.UpdateViewModel? = null
) {
    val documents by viewModel.documents.collectAsStateWithLifecycle()
    val deviceFiles by viewModel.deviceFiles.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanningDeviceFiles.collectAsStateWithLifecycle()
    val showFpsHud by viewModel.showFpsHud.collectAsStateWithLifecycle()
    val lockedDocKeys by viewModel.lockedDocKeys.collectAsStateWithLifecycle()
    val securityPrefs by com.example.data.security.ProtectedPdfPreferences.state.collectAsStateWithLifecycle()
    val activeThemeStyle by ThemeManager.currentTheme.collectAsStateWithLifecycle()
    val isLiquidTheme = activeThemeStyle == AppThemeStyle.LIQUID_GLASS || activeThemeStyle == AppThemeStyle.FROSTED_CRYSTAL

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var searchQuery by remember { mutableStateOf("") }
    var selectedFilterTab by remember { mutableIntStateOf(0) }
    var selectedCategory by remember { mutableStateOf("All") }
    var sortOption by remember { mutableStateOf(LibrarySortOption.RECENT) }
    var showSortMenu by remember { mutableStateOf(false) }

    // Smart Library Multi-Select & Batch Operations
    var isSelectionMode by remember { mutableStateOf(false) }
    val selectedDocIds = remember { mutableStateListOf<Long>() }
    var showBatchRenameDialog by remember { mutableStateOf(false) }
    var showCategoryAssignDialog by remember { mutableStateOf<List<DocumentEntity>?>(null) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    var showRefreshRateDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showCoreSuiteMenu by remember { mutableStateOf(false) }
    var showStoragePermissionDialog by remember { mutableStateOf(false) }
    var previewDoc by remember { mutableStateOf<UnifiedDocItem?>(null) }

    // Per-document actions (Delete, Set Password, Share) for both Library and Device Storage items
    var deleteConfirmDoc by remember { mutableStateOf<UnifiedDocItem?>(null) }
    var isDeletingDoc by remember { mutableStateOf(false) }
    var passwordTargetDoc by remember { mutableStateOf<UnifiedDocItem?>(null) }
    var isEncryptingDoc by remember { mutableStateOf(false) }
    var passwordErrorMessage by remember { mutableStateOf<String?>(null) }
    var shareTargetDoc by remember { mutableStateOf<UnifiedDocItem?>(null) }
    var isPreparingHomeShare by remember { mutableStateOf(false) }
    var homeShareErrorMessage by remember { mutableStateOf<String?>(null) }

    var hasStoragePerm by remember {
        mutableStateOf(DeviceDocumentScanner.hasStoragePermission(context))
    }

    val activity = context as? Activity

    // Auto re-check permission, unlock hardware refresh rate & ensure 60+ FPS on resume
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (activity != null) {
                    DisplayRefreshRateManager.applyPreferredOrNative(activity)
                }
                val currentPerm = DeviceDocumentScanner.hasStoragePermission(context)
                if (currentPerm != hasStoragePerm) {
                    hasStoragePerm = currentPerm
                    if (currentPerm) {
                        viewModel.scanDeviceDocuments()
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = isSelectionMode) {
        isSelectionMode = false
        selectedDocIds.clear()
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            try {
                context.contentResolver.takePersistableUriPermission(
                    it,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (ignored: Exception) {}
            DeviceDocumentScanner.recordStoragePermissionGranted(context)
            hasStoragePerm = true
            viewModel.importPdfFromUri(it)
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        treeUri?.let { uri ->
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (ignored: Exception) {}
            DeviceDocumentScanner.savePersistedTreeUri(context, uri)
            hasStoragePerm = true
            viewModel.scanFolderTree(uri)
        }
    }

    val manageStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        DeviceDocumentScanner.recordStoragePermissionGranted(context)
        hasStoragePerm = true
        viewModel.scanDeviceDocuments()
    }

    val multiplePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        DeviceDocumentScanner.recordStoragePermissionGranted(context)
        hasStoragePerm = true
        viewModel.scanDeviceDocuments()
    }

    fun triggerFullScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                showStoragePermissionDialog = true
            } else {
                hasStoragePerm = true
                viewModel.scanDeviceDocuments()
            }
        } else {
            val readGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_EXTERNAL_STORAGE
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!readGranted) {
                multiplePermissionLauncher.launch(
                    arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                )
            } else {
                hasStoragePerm = true
                viewModel.scanDeviceDocuments()
            }
        }
    }

    LaunchedEffect(Unit) {
        if (activity != null) {
            DisplayRefreshRateManager.applyPreferredOrNative(activity)
        }
        val savedFolder = DeviceDocumentScanner.getPersistedTreeUri(context)
        if (savedFolder != null) {
            viewModel.scanFolderTree(savedFolder)
        }
        viewModel.scanDeviceDocuments()

        // Auto-prompt user for storage permissions on startup for fresh app installations
        if (!hasStoragePerm) {
            triggerFullScan()
        }
    }

    val availableCategories = remember(documents) {
        val base = linkedSetOf("All", "General", "Scanned", "Signed", "Work", "Receipts")
        documents.map { it.folderCategory.trim() }.filter { it.isNotBlank() }.forEach { base.add(it) }
        base.toList()
    }

    val unifiedDocs = remember(documents, deviceFiles, lockedDocKeys) {
        val dateFormatter = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
        val list = ArrayList<UnifiedDocItem>(documents.size + deviceFiles.size)
        val seenTitles = HashSet<String>(documents.size * 2 + 16)
        // DB documents
        documents.forEach { doc ->
            seenTitles.add(doc.title.lowercase(Locale.ROOT))
            val fmtSize = if (doc.fileSizeBytes > 0L) Formatter.formatShortFileSize(context, doc.fileSizeBytes) else ""
            val fmtDate = if (doc.lastOpenedTimestamp > 0L) dateFormatter.format(Date(doc.lastOpenedTimestamp)) else ""
            val docIsPdf = !doc.filePath.endsWith(".txt", ignoreCase = true) &&
                !doc.title.endsWith(".txt", ignoreCase = true)
            val lockKey = doc.filePath.ifBlank { doc.uriString }
            list.add(
                UnifiedDocItem(
                    id = "db_${doc.id}",
                    title = doc.title,
                    isPdf = docIsPdf,
                    sizeBytes = doc.fileSizeBytes,
                    dateModified = doc.lastOpenedTimestamp,
                    pageCount = doc.pageCount,
                    isFavorite = doc.isFavorite,
                    isPinned = doc.isPinned,
                    folderCategory = doc.folderCategory.ifBlank { "General" },
                    isSample = doc.isSample,
                    fileType = if (docIsPdf) DeviceFileType.PDF else DeviceFileType.TEXT,
                    originalDoc = doc,
                    formattedSize = fmtSize,
                    formattedDate = fmtDate,
                    isPasswordProtected = docIsPdf && lockedDocKeys.contains(lockKey)
                )
            )
        }
        // Scanned device files (PDF, TXT) — O(1) dedup via HashSet
        deviceFiles.forEach { file ->
            if (seenTitles.add(file.title.lowercase(Locale.ROOT))) {
                val fmtSize = if (file.sizeBytes > 0L) Formatter.formatShortFileSize(context, file.sizeBytes) else ""
                val fmtDate = if (file.dateModified > 0L) dateFormatter.format(Date(file.dateModified)) else ""
                val lockKey = file.path.ifBlank { file.uri.toString() }
                list.add(
                    UnifiedDocItem(
                        id = "dev_${file.id}",
                        title = file.title,
                        isPdf = file.fileType == DeviceFileType.PDF,
                        sizeBytes = file.sizeBytes,
                        dateModified = file.dateModified,
                        pageCount = if (file.fileType == DeviceFileType.PDF) 1 else 0,
                        isFavorite = false,
                        isPinned = false,
                        folderCategory = "Storage",
                        isSample = false,
                        fileType = file.fileType,
                        deviceFile = file,
                        formattedSize = fmtSize,
                        formattedDate = fmtDate,
                        isPasswordProtected = file.fileType == DeviceFileType.PDF && lockedDocKeys.contains(lockKey)
                    )
                )
            }
        }
        list
    }

    val filteredDocs = remember(unifiedDocs, searchQuery, selectedFilterTab, selectedCategory, sortOption) {
        val query = searchQuery.trim().lowercase()
        val filtered = unifiedDocs.filter { doc ->
            val matchesQuery = if (query.isEmpty()) {
                true
            } else {
                val ext = when {
                    doc.deviceFile != null -> {
                        val p = doc.deviceFile.path
                        if (p.isNotEmpty() && p.contains(".")) p.substringAfterLast('.').lowercase()
                        else doc.deviceFile.title.substringAfterLast('.', "").lowercase()
                    }
                    doc.originalDoc != null -> {
                        doc.originalDoc.filePath.substringAfterLast('.', "").lowercase().ifEmpty { "pdf" }
                    }
                    doc.isPdf -> "pdf"
                    else -> ""
                }
                val typeBadge = when (doc.fileType) {
                    DeviceFileType.PDF -> "pdf"
                    DeviceFileType.TEXT -> "txt"
                    else -> "file"
                }
                val cleanQuery = if (query.startsWith(".")) query.removePrefix(".") else query
                doc.title.contains(query, ignoreCase = true) ||
                    "${doc.title}.$ext".contains(query, ignoreCase = true) ||
                    ext == cleanQuery ||
                    ".$ext" == query ||
                    ext.startsWith(cleanQuery) ||
                    typeBadge.equals(cleanQuery, ignoreCase = true) ||
                    doc.folderCategory.contains(query, ignoreCase = true) ||
                    doc.deviceFile?.path?.contains(query, ignoreCase = true) == true ||
                    doc.originalDoc?.filePath?.contains(query, ignoreCase = true) == true
            }

            val matchesTab = when (selectedFilterTab) {
                1 -> doc.isPdf
                2 -> !doc.isPdf
                3 -> doc.isFavorite
                4 -> doc.isPinned
                else -> true
            }
            val matchesCategory = selectedCategory == "All" ||
                doc.folderCategory.equals(selectedCategory, ignoreCase = true)
            matchesQuery && matchesTab && matchesCategory
        }

        val comparator = when (sortOption) {
            LibrarySortOption.RECENT -> compareByDescending<UnifiedDocItem> { it.isPinned }
                .thenByDescending { it.dateModified }
            LibrarySortOption.NAME_ASC -> compareByDescending<UnifiedDocItem> { it.isPinned }
                .thenBy { it.title.lowercase() }
            LibrarySortOption.NAME_DESC -> compareByDescending<UnifiedDocItem> { it.isPinned }
                .thenByDescending { it.title.lowercase() }
            LibrarySortOption.LARGEST -> compareByDescending<UnifiedDocItem> { it.isPinned }
                .thenByDescending { it.sizeBytes }
            LibrarySortOption.MOST_PAGES -> compareByDescending<UnifiedDocItem> { it.isPinned }
                .thenByDescending { it.pageCount }
        }
        filtered.sortedWith(comparator)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(Brush.linearGradient(listOf(AdfElectricCyan.copy(alpha = 0.25f), AdfVibrantBlue.copy(alpha = 0.25f))))
                                .border(1.dp, Brush.linearGradient(listOf(AdfElectricCyan, AdfVibrantBlue)), RoundedCornerShape(9.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.pdf_aio_logo),
                                contentDescription = "PDF (AIO) Emblem",
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "PDF (AIO)",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                                    color = AdfTextPrimary
                                )
                            }
                            Text(
                                text = "All Documents & Files",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = AdfTextSecondary
                            )
                        }
                    }
                },
                actions = {
                    // Rescan Device Storage Button
                    IconButton(
                        onClick = { triggerFullScan() },
                        modifier = Modifier.testTag("rescan_storage_button")
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = AdfElectricCyan
                            )
                        } else {
                            AdfIcon.Refresh(size = 20.dp, color = AdfElectricCyan)
                        }
                    }

                    // Custom Theme Selector Switcher
                    IconButton(
                        onClick = { showThemeDialog = true },
                        modifier = Modifier.testTag("theme_selector_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Palette,
                            contentDescription = "Themes",
                            tint = AdfElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // Developer Website Link (IK Logo -> https://ishantkohli.vercel.app)
                    IconButton(
                        onClick = {
                            try {
                                val intent = Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://ishantkohli.vercel.app")
                                ).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                Toast.makeText(
                                    context,
                                    "Could not open browser for ishantkohli.vercel.app",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier
                            .testTag("developer_website_header_button")
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF0A0A0A))
                                .border(1.dp, Color(0xFFE5C158), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_ik_logo),
                                contentDescription = "Visit Ishant Kohli website",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }



                    // 3 Lines Core Suite Menu Button
                    IconButton(
                        onClick = { showCoreSuiteMenu = true },
                        modifier = Modifier
                            .testTag("core_suite_menu_button")
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(AdfElectricCyan.copy(alpha = 0.15f))
                                .border(1.dp, Brush.linearGradient(listOf(AdfElectricCyan, AdfVibrantBlue)), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            AdfIcon.MenuThreeLines(size = 18.dp, color = AdfElectricCyan)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = if (isLiquidTheme) Color.Transparent else AdfMidnightBackground)
            )
        },
        floatingActionButton = {
            if (!isSelectionMode) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.navigationBarsPadding()
                ) {
                    FloatingActionButton(
                        onClick = {
                            documentPickerLauncher.launch(
                                arrayOf(
                                    "application/pdf",
                                    "text/plain"
                                )
                            )
                        },
                        containerColor = if (isLiquidTheme) GlassSurfaceDark else AdfSurfaceCard,
                        contentColor = AdfElectricCyan,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("open_file_fab")
                    ) {
                        AdfIcon.FileOpen(size = 20.dp, primaryColor = AdfElectricCyan, accentColor = AdfVibrantBlue)
                    }

                    ExtendedFloatingActionButton(
                        onClick = { viewModel.navigateTo(AppScreen.SCANNER) },
                        containerColor = AdfElectricCyan,
                        contentColor = AdfMidnightBackground,
                        shape = RoundedCornerShape(16.dp),
                        icon = { AdfIcon.Camera(size = 20.dp, primaryColor = AdfMidnightBackground, accentColor = AdfCoral) },
                        text = { Text("Scan Document", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp) },
                        modifier = Modifier.testTag("scan_document_fab")
                    )
                }
            }
        },
        bottomBar = {
            if (isSelectionMode) {
                val selectedEntities = documents.filter { selectedDocIds.contains(it.id) }
                Surface(
                    color = AdfObsidianSurface,
                    tonalElevation = 8.dp,
                    border = CardDefaults.outlinedCardBorder().copy(
                        brush = Brush.horizontalGradient(listOf(AdfElectricCyan, AdfVibrantBlue))
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            IconButton(
                                onClick = {
                                    isSelectionMode = false
                                    selectedDocIds.clear()
                                },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Exit Selection", tint = AdfTextPrimary)
                            }
                            Text(
                                text = "${selectedEntities.size} selected",
                                color = AdfElectricCyan,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { showBatchRenameDialog = true },
                                enabled = selectedEntities.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("batch_rename_button")
                            ) {
                                Text("Rename", fontSize = 11.5.sp, color = AdfTextPrimary)
                            }
                            OutlinedButton(
                                onClick = { showCategoryAssignDialog = selectedEntities },
                                enabled = selectedEntities.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("batch_category_button")
                            ) {
                                Text("Folder", fontSize = 11.5.sp, color = AdfElectricCyan)
                            }
                            Button(
                                onClick = { showBatchDeleteConfirm = true },
                                enabled = selectedEntities.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = AdfCoral),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("batch_delete_button")
                            ) {
                                Text("Delete", fontSize = 11.5.sp, color = Color.White)
                            }
                        }
                    }
                }
            }
        },
        containerColor = if (isLiquidTheme) Color.Transparent else AdfMidnightBackground
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp), // Responsive adaptive layout for all screens globally
                contentPadding = PaddingValues(bottom = 96.dp)
            ) {
                // Storage Access Permission Interactive Card (when needed)
                if (!hasStoragePerm) {
                    item {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = AdfObsidianSurface),
                            border = CardDefaults.outlinedCardBorder().copy(
                                brush = Brush.horizontalGradient(
                                    listOf(AdfElectricCyan.copy(alpha = 0.6f), AdfCyberViolet.copy(alpha = 0.6f))
                                )
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("storage_permission_banner")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(AdfElectricCyan.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    AdfIcon.FileOpen(size = 20.dp, primaryColor = AdfElectricCyan, accentColor = AdfVibrantBlue)
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Scan Entire Phone Storage",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = AdfTextPrimary
                                    )
                                    Text(
                                        text = "Allow All Files Access to discover all PDF and TXT files across storage",
                                        fontSize = 11.sp,
                                        color = AdfTextSecondary
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(
                                    onClick = { triggerFullScan() },
                                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("Grant", color = AdfMidnightBackground, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                IconButton(
                                    onClick = {
                                        DeviceDocumentScanner.recordStoragePermissionGranted(context)
                                        hasStoragePerm = true
                                    },
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = AdfTextMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }



                // Section 2: Storage Document Library Header & Search
                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "DEVICE STORAGE FILES",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                                    color = AdfTextSecondary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = AdfSurfaceVariant,
                                    border = CardDefaults.outlinedCardBorder().copy(brush = Brush.horizontalGradient(listOf(AdfBorderSubtle, AdfBorderGlow)))
                                ) {
                                    Text(
                                        text = "${filteredDocs.size}",
                                        color = AdfElectricCyan,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
                                    )
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box {
                                    Surface(
                                        onClick = { showSortMenu = true },
                                        shape = RoundedCornerShape(8.dp),
                                        color = AdfSurfaceVariant,
                                        modifier = Modifier.testTag("sort_library_chip")
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort", tint = AdfElectricCyan, modifier = Modifier.size(13.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(text = sortOption.label, color = AdfTextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = showSortMenu,
                                        onDismissRequest = { showSortMenu = false },
                                        modifier = Modifier.background(AcrobatDarkSurfaceElevated)
                                    ) {
                                        LibrarySortOption.values().forEach { opt ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        opt.label,
                                                        color = if (sortOption == opt) AdfElectricCyan else AdfTextPrimary,
                                                        fontWeight = if (sortOption == opt) FontWeight.Bold else FontWeight.Normal
                                                    )
                                                },
                                                onClick = {
                                                    sortOption = opt
                                                    showSortMenu = false
                                                }
                                            )
                                        }
                                    }
                                }

                                Surface(
                                    onClick = {
                                        isSelectionMode = !isSelectionMode
                                        if (!isSelectionMode) selectedDocIds.clear()
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isSelectionMode) AdfElectricCyan.copy(alpha = 0.22f) else AdfSurfaceVariant,
                                    modifier = Modifier.testTag("library_select_mode_chip")
                                ) {
                                    Text(
                                        text = if (isSelectionMode) "Done" else "Select",
                                        color = if (isSelectionMode) AdfElectricCyan else AdfTextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }

                                Surface(
                                    onClick = { folderPickerLauncher.launch(null) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = AdfElectricCyan.copy(alpha = 0.12f),
                                    border = CardDefaults.outlinedCardBorder().copy(
                                        brush = Brush.horizontalGradient(listOf(AdfElectricCyan, AdfVibrantBlue))
                                    ),
                                    modifier = Modifier.testTag("scan_folder_chip")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        AdfIcon.FileOpen(size = 12.dp, primaryColor = AdfElectricCyan, accentColor = AdfElectricCyan)
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(text = "Folder", color = AdfElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }

                                if (isScanning) {
                                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = AdfElectricCyan)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Search Input filtering by filename or extension
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = {
                                Text(
                                    text = "Search PDF or TXT files (.pdf, .txt, name)...",
                                    color = AdfTextMuted,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = { AdfIcon.Search(size = 20.dp, primaryColor = AdfElectricCyan, accentColor = AdfVibrantBlue) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.testTag("clear_search_button")
                                    ) {
                                        AdfIcon.Close(size = 18.dp, color = AdfTextSecondary)
                                    }
                                }
                            },
                            singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
                                unfocusedContainerColor = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
                                focusedBorderColor = if (isLiquidTheme) Color(0xFF38BDF8) else AdfElectricCyan,
                                unfocusedBorderColor = if (isLiquidTheme) Color(0x38FFFFFF) else AdfBorderSubtle,
                                focusedTextColor = AdfTextPrimary,
                                unfocusedTextColor = AdfTextPrimary
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search_device_documents_input")
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        // Category & Extension Quick Filter Pills
                        val filterCategories = remember {
                            listOf("All Files", "PDFs Only", "TXT Files", "Starred ⭐", "Pinned 📌")
                        }
                        val activeChipBorder = remember {
                            androidx.compose.foundation.BorderStroke(
                                1.dp,
                                Brush.horizontalGradient(listOf(AdfElectricCyan, AdfVibrantBlue))
                            )
                        }
                        val inactiveChipBorder = remember {
                            androidx.compose.foundation.BorderStroke(1.dp, AdfBorderSubtle)
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(filterCategories.size, key = { it }) { index ->
                                val isSelected = selectedFilterTab == index
                                Surface(
                                    onClick = { selectedFilterTab = index },
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (isSelected) AdfElectricCyan.copy(alpha = 0.15f) else AdfObsidianSurface,
                                    border = if (isSelected) activeChipBorder else inactiveChipBorder,
                                    modifier = Modifier.testTag("filter_tab_$index")
                                ) {
                                    Text(
                                        text = filterCategories[index],
                                        color = if (isSelected) AdfElectricCyan else AdfTextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }

                        // Folder / Category Chips Row
                        Spacer(modifier = Modifier.height(8.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            item(key = "folders_label") {
                                Text(
                                    text = "Folders:",
                                    color = AdfTextMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(end = 2.dp)
                                )
                            }
                            items(availableCategories, key = { it }) { category ->
                                val isCatSelected = selectedCategory.equals(category, ignoreCase = true)
                                Surface(
                                    onClick = { selectedCategory = category },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isCatSelected) AdfElectricCyan.copy(alpha = 0.2f) else AdfSurfaceCard,
                                    border = if (isCatSelected) activeChipBorder else inactiveChipBorder,
                                    modifier = Modifier.testTag("filter_folder_$category")
                                ) {
                                    Text(
                                        text = category,
                                        color = if (isCatSelected) AdfElectricCyan else AdfTextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = if (isCatSelected) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (searchQuery.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Found ${filteredDocs.size} matching \"$searchQuery\"",
                                    fontSize = 11.5.sp,
                                    color = AdfElectricCyan,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Clear filter",
                                    fontSize = 11.5.sp,
                                    color = AdfTextSecondary,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable { searchQuery = "" }
                                        .padding(4.dp)
                                )
                            }
                        }
                    }
                }

                // Section 3: List of Phone Documents
                if (filteredDocs.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 40.dp, bottom = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            AdfIcon.FolderEmpty(size = 54.dp, primaryColor = AdfTextMuted, accentColor = AdfElectricCyan)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = if (searchQuery.isNotEmpty()) "No files match \"$searchQuery\"" else "No documents found on storage",
                                color = AdfTextSecondary,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (searchQuery.isNotEmpty()) "Try searching by another filename or extension" else "Scan whole storage or pick a folder to display your files",
                                color = AdfTextMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            if (searchQuery.isNotEmpty()) {
                                Button(
                                    onClick = { searchQuery = "" },
                                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    AdfIcon.Close(size = 14.dp, color = AdfMidnightBackground)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Clear Search Filter", color = AdfMidnightBackground, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = { triggerFullScan() },
                                        colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        AdfIcon.Refresh(size = 14.dp, color = AdfMidnightBackground)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Scan Storage", color = AdfMidnightBackground, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }

                                    Button(
                                        onClick = { folderPickerLauncher.launch(null) },
                                        colors = ButtonDefaults.buttonColors(containerColor = AdfSurfaceVariant),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        AdfIcon.FileOpen(size = 14.dp, primaryColor = AdfElectricCyan, accentColor = AdfElectricCyan)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Pick Folder", color = AdfElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(
                        items = filteredDocs,
                        key = { it.id },
                        contentType = { it.fileType }
                    ) { item ->
                        val docId = item.originalDoc?.id
                        val isCardSelected = docId != null && selectedDocIds.contains(docId)
                        if (item.isPdf) {
                            val probeKey = item.originalDoc?.let { it.filePath.ifBlank { it.uriString } }
                                ?: item.deviceFile?.let { it.path.ifBlank { it.uri.toString() } }
                                ?: ""
                            val probePath = item.originalDoc?.filePath ?: item.deviceFile?.path.orEmpty()
                            val probeUri = item.originalDoc?.uriString ?: item.deviceFile?.uri?.toString().orEmpty()
                            LaunchedEffect(probeKey, item.sizeBytes, item.dateModified) {
                                viewModel.probeDocumentLocked(probeKey, probePath, probeUri)
                            }
                        }
                        UnifiedDocumentCard(
                            doc = item,
                            context = context,
                            isLiquidTheme = isLiquidTheme,
                            isSelectionMode = isSelectionMode,
                            isSelected = isCardSelected,
                            onLongPress = {
                                if (docId != null) {
                                    isSelectionMode = true
                                    if (!selectedDocIds.contains(docId)) {
                                        selectedDocIds.add(docId)
                                    }
                                }
                            },
                            onOpenStandard = {
                                if (isSelectionMode && docId != null) {
                                    if (isCardSelected) selectedDocIds.remove(docId) else selectedDocIds.add(docId)
                                } else {
                                    viewModel.setPureViewerMode(false)
                                    if (item.originalDoc != null) {
                                        viewModel.openDocument(item.originalDoc)
                                    } else if (item.deviceFile != null) {
                                        viewModel.openDeviceFile(item.deviceFile, pureViewer = false)
                                    }
                                }
                            },
                            onOpenPureViewer = {
                                viewModel.setPureViewerMode(true)
                                if (item.originalDoc != null) {
                                    viewModel.openDocument(item.originalDoc)
                                } else if (item.deviceFile != null) {
                                    viewModel.openDeviceFile(item.deviceFile, pureViewer = true)
                                }
                            },
                            onOrganize = {
                                if (item.originalDoc != null) {
                                    viewModel.openDocument(item.originalDoc)
                                    viewModel.navigateTo(AppScreen.PAGE_MANAGER)
                                } else if (item.deviceFile != null) {
                                    viewModel.openDeviceFile(item.deviceFile, pureViewer = false)
                                }
                            },
                            onConvertToOther = {
                                if (!item.isPdf && item.deviceFile != null) {
                                    viewModel.convertTxtUriToPdf(item.deviceFile.uri, item.title) {}
                                } else {
                                    viewModel.setSelectedToolTab(3)
                                    viewModel.navigateTo(AppScreen.TOOLS)
                                }
                            },
                            onToggleFavorite = {
                                if (item.originalDoc != null) {
                                    viewModel.toggleFavorite(item.originalDoc)
                                }
                            },
                            onTogglePin = {
                                if (item.originalDoc != null) {
                                    viewModel.togglePin(item.originalDoc)
                                }
                            },
                            onAssignCategory = {
                                if (item.originalDoc != null) {
                                    showCategoryAssignDialog = listOf(item.originalDoc)
                                }
                            },
                            onMoveToVault = {
                                if (item.originalDoc != null) {
                                    viewModel.moveDocumentToVault(item.originalDoc)
                                }
                            },
                            onShare = {
                                homeShareErrorMessage = null
                                shareTargetDoc = item
                            },
                            onSetPassword = {
                                passwordErrorMessage = null
                                passwordTargetDoc = item
                            },
                            onDelete = {
                                deleteConfirmDoc = item
                            },
                            onPreviewFirstPage = {
                                if (item.isPasswordProtected && securityPrefs.hideProtectedThumbnailsEnabled) {
                                    viewModel.postStatusMessage("Thumbnail hidden for password-protected PDF. Tap to unlock.")
                                } else {
                                    previewDoc = item
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    // Storage Permission Explanation Dialog
    if (showStoragePermissionDialog) {
        AlertDialog(
            onDismissRequest = {
                showStoragePermissionDialog = false
                DeviceDocumentScanner.recordStoragePermissionGranted(context)
                hasStoragePerm = true
            },
            containerColor = AdfSurfaceCard,
            shape = RoundedCornerShape(18.dp),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AdfIcon.FileOpen(size = 22.dp, primaryColor = AdfElectricCyan, accentColor = AdfVibrantBlue)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Storage Permission",
                        color = AdfTextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                }
            },
            text = {
                Text(
                    text = "To scan and display all PDF and TXT files stored across your entire internal storage and SD cards, PDF (AIO) needs All Files Access permission in Android Settings.\n\nYou can also select any specific folder via Storage Access Framework (one-time grant).",
                    color = AdfTextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showStoragePermissionDialog = false
                        try {
                            manageStorageLauncher.launch(DeviceDocumentScanner.getManageStorageIntent(context))
                        } catch (_: Exception) {
                            Toast.makeText(
                                context,
                                "Unable to open All Files Access settings; use Select Folder (SAF) instead.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Grant All Files Access", color = AdfMidnightBackground, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            showStoragePermissionDialog = false
                            DeviceDocumentScanner.recordStoragePermissionGranted(context)
                            hasStoragePerm = true
                        }
                    ) {
                        Text("Don't Ask Again", color = AdfTextMuted, fontSize = 11.5.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            showStoragePermissionDialog = false
                            folderPickerLauncher.launch(null)
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Select Folder (SAF)", color = AdfElectricCyan, fontSize = 12.sp)
                    }
                }
            }
        )
    }

    if (showRefreshRateDialog) {
        RefreshRateDialog(
            showFpsHud = showFpsHud,
            onToggleFpsHud = { viewModel.setShowFpsHud(it) },
            onDismiss = { showRefreshRateDialog = false }
        )
    }

    if (showThemeDialog) {
        ThemeSelectorDialog(
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showCoreSuiteMenu) {
        CoreSuiteMenuSheet(
            onDismiss = { showCoreSuiteMenu = false },
            onNavigate = { screen -> viewModel.navigateTo(screen) },
            onOpenToolTab = { tab ->
                viewModel.setSelectedToolTab(tab)
                viewModel.navigateTo(AppScreen.TOOLS)
            },
            onOpenFpsDialog = { showRefreshRateDialog = true },
            onOpenPureViewer = {
                viewModel.setPureViewerMode(true)
                val firstDoc = documents.firstOrNull()
                if (firstDoc != null) {
                    viewModel.openDocument(firstDoc)
                } else {
                    documentPickerLauncher.launch(arrayOf("application/pdf"))
                }
            },
            onOpenFile = {
                documentPickerLauncher.launch(
                    arrayOf(
                        "application/pdf",
                        "text/plain"
                    )
                )
            },
            onCheckUpdates = {
                updateViewModel?.checkForUpdates(context, manual = true)
            }
        )
    }

    // Delete Document Confirmation Dialog (supports both Library DB docs and scanned Device Storage files)
    deleteConfirmDoc?.let { target ->
        DeleteDocumentConfirmDialog(
            title = target.title,
            isDeviceStorageFile = target.originalDoc == null && target.deviceFile != null,
            isSample = target.isSample,
            isDeleting = isDeletingDoc,
            onDismiss = { if (!isDeletingDoc) deleteConfirmDoc = null },
            onConfirm = {
                isDeletingDoc = true
                val dbDoc = target.originalDoc
                val devFile = target.deviceFile
                if (dbDoc != null) {
                    viewModel.deleteDocument(dbDoc) { _, msg ->
                        isDeletingDoc = false
                        deleteConfirmDoc = null
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                } else if (devFile != null) {
                    viewModel.deleteDeviceFile(devFile) { _, msg ->
                        isDeletingDoc = false
                        deleteConfirmDoc = null
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    }
                } else {
                    isDeletingDoc = false
                    deleteConfirmDoc = null
                }
            }
        )
    }

    // Set PDF Password Dialog (real AES-256 via PdfSecurityEngine)
    passwordTargetDoc?.let { target ->
        val writablePath = target.originalDoc?.filePath?.takeIf { it.isNotBlank() }
            ?: target.deviceFile?.path.orEmpty()
        val canReplace = remember(target.id, writablePath) {
            !target.isSample && writablePath.isNotBlank() && runCatching {
                val f = File(writablePath)
                f.exists() && f.canWrite()
            }.getOrDefault(false)
        }
        SetDocumentPasswordDialog(
            title = target.title,
            canReplaceOriginal = canReplace,
            isEncrypting = isEncryptingDoc,
            errorMessage = passwordErrorMessage,
            onDismiss = {
                if (!isEncryptingDoc) {
                    passwordErrorMessage = null
                    passwordTargetDoc = null
                }
            },
            onConfirm = { password, allowPrinting, allowCopying, replaceOriginal ->
                isEncryptingDoc = true
                passwordErrorMessage = null
                viewModel.protectUnifiedPdfWithPassword(
                    doc = target.originalDoc,
                    deviceFile = target.deviceFile,
                    userPassword = password,
                    replaceOriginal = replaceOriginal,
                    allowPrinting = allowPrinting,
                    allowCopying = allowCopying
                ) { res ->
                    isEncryptingDoc = false
                    res.onSuccess { saved ->
                        passwordTargetDoc = null
                        val notice = if (replaceOriginal && canReplace) {
                            "Password set on ${saved.title}.pdf"
                        } else {
                            "Saved protected PDF: ${saved.title}.pdf"
                        }
                        Toast.makeText(context, notice, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        passwordErrorMessage = err.localizedMessage ?: "Failed to set password on PDF."
                    }
                }
            }
        )
    }

    // Share Options Bottom Sheet (supports Original Name, TXT, Image PNG, DOCX, and Change Name & Share)
    shareTargetDoc?.let { target ->
        val sheetDoc = remember(target.id, target.title, target.originalDoc, target.deviceFile) {
            target.originalDoc ?: DocumentEntity(
                id = -target.id.hashCode().toLong(),
                uriString = target.deviceFile?.uri?.toString().orEmpty(),
                title = target.title,
                filePath = target.deviceFile?.path.orEmpty(),
                pageCount = target.pageCount,
                fileSizeBytes = target.sizeBytes
            )
        }
        ShareOptionsBottomSheet(
            doc = sheetDoc,
            annotationCount = 0,
            hasWatermark = false,
            isPreparingShare = isPreparingHomeShare,
            isPdf = target.isPdf,
            errorMessage = homeShareErrorMessage,
            onDismiss = {
                if (!isPreparingHomeShare) {
                    homeShareErrorMessage = null
                    shareTargetDoc = null
                }
            },
            onSelectOption = { option, customName ->
                isPreparingHomeShare = true
                homeShareErrorMessage = null
                viewModel.prepareShareForUnifiedDoc(
                    doc = target.originalDoc,
                    deviceFile = target.deviceFile,
                    option = option,
                    customName = customName
                ) { result ->
                    isPreparingHomeShare = false
                    result.onSuccess { prepared ->
                        shareTargetDoc = null
                        try {
                            context.startActivity(ShareCoordinator.buildShareIntent(context, prepared))
                        } catch (_: Exception) {
                            Toast.makeText(context, "No app available to share document", Toast.LENGTH_SHORT).show()
                        }
                    }.onFailure { err ->
                        val msg = err.localizedMessage ?: "Failed to prepare file for sharing."
                        homeShareErrorMessage = msg
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    // First Page Canvas PDFViewer Dialog
    previewDoc?.let { doc ->
        val file = doc.originalDoc?.filePath?.let { File(it) }
        PDFViewerDialog(
            file = file,
            uri = doc.deviceFile?.uri,
            document = doc.originalDoc,
            title = doc.title,
            onDismiss = { previewDoc = null },
            onOpenFullDocument = {
                viewModel.setPureViewerMode(false)
                if (doc.originalDoc != null) {
                    viewModel.openDocument(doc.originalDoc)
                } else if (doc.deviceFile != null) {
                    viewModel.openDeviceFile(doc.deviceFile, pureViewer = false)
                }
            }
        )
    }

    // Batch Rename Dialog
    if (showBatchRenameDialog) {
        var prefix by remember { mutableStateOf("Document") }
        var startNumText by remember { mutableStateOf("1") }
        val selectedEntities = documents.filter { selectedDocIds.contains(it.id) }
        AlertDialog(
            onDismissRequest = { showBatchRenameDialog = false },
            containerColor = AdfSurfaceCard,
            title = { Text("Batch Rename (${selectedEntities.size} files)", color = AdfTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Files will be renamed as <Prefix>_01.pdf, <Prefix>_02.pdf and synced across storage.",
                        color = AdfTextSecondary,
                        fontSize = 12.5.sp
                    )
                    OutlinedTextField(
                        value = prefix,
                        onValueChange = { prefix = it },
                        label = { Text("Filename Prefix") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = startNumText,
                        onValueChange = { startNumText = it.filter { c -> c.isDigit() } },
                        label = { Text("Starting Number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val startNum = startNumText.toIntOrNull() ?: 1
                        showBatchRenameDialog = false
                        viewModel.batchRenameDocuments(selectedEntities, prefix, startNum) { _, _ ->
                            isSelectionMode = false
                            selectedDocIds.clear()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan)
                ) {
                    Text("Rename All", color = AdfMidnightBackground, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchRenameDialog = false }) {
                    Text("Cancel", color = AdfTextSecondary)
                }
            }
        )
    }

    // Category / Folder Assignment Dialog
    showCategoryAssignDialog?.let { targets ->
        var customCat by remember { mutableStateOf(targets.firstOrNull()?.folderCategory ?: "General") }
        val presets = listOf("General", "Scanned", "Signed", "Work", "Receipts", "Study")
        AlertDialog(
            onDismissRequest = { showCategoryAssignDialog = null },
            containerColor = AdfSurfaceCard,
            title = { Text("Assign Folder / Category", color = AdfTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(presets) { p ->
                            FilterChip(
                                selected = customCat.equals(p, ignoreCase = true),
                                onClick = { customCat = p },
                                label = { Text(p, fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = customCat,
                        onValueChange = { customCat = it },
                        label = { Text("Folder Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cat = customCat.trim().ifBlank { "General" }
                        showCategoryAssignDialog = null
                        if (targets.size == 1) {
                            viewModel.updateDocumentCategory(targets.first(), cat)
                        } else {
                            viewModel.batchUpdateCategory(targets, cat)
                            isSelectionMode = false
                            selectedDocIds.clear()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan)
                ) {
                    Text("Save Folder", color = AdfMidnightBackground, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCategoryAssignDialog = null }) {
                    Text("Cancel", color = AdfTextSecondary)
                }
            }
        )
    }

    // Batch Delete Confirmation
    if (showBatchDeleteConfirm) {
        val selectedEntities = documents.filter { selectedDocIds.contains(it.id) }
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            containerColor = AdfSurfaceCard,
            title = { Text("Delete ${selectedEntities.size} Documents?", color = AdfCoral, fontWeight = FontWeight.Bold) },
            text = {
                Text("This permanently deletes the selected library PDFs from app storage.", color = AdfTextSecondary)
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBatchDeleteConfirm = false
                        viewModel.batchDeleteDocuments(selectedEntities)
                        isSelectionMode = false
                        selectedDocIds.clear()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfCoral)
                ) {
                    Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text("Cancel", color = AdfTextSecondary)
                }
            }
        )
    }
}

@Composable
fun QuickToolChip(
    title: String,
    badge: String,
    color: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = AdfSurfaceCard,
        border = CardDefaults.outlinedCardBorder().copy(
            brush = Brush.horizontalGradient(listOf(color.copy(alpha = 0.4f), AdfBorderSubtle))
        ),
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = title,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = AdfTextPrimary
            )
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = color.copy(alpha = 0.15f)
            ) {
                Text(
                    text = badge,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = color,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
    }
}

/**
 * Unified Card displaying either a PDF, Word, Excel, or Text document with bespoke custom icons
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UnifiedDocumentCard(
    doc: UnifiedDocItem,
    context: Context,
    isLiquidTheme: Boolean = false,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongPress: () -> Unit = {},
    onOpenStandard: () -> Unit,
    onOpenPureViewer: () -> Unit,
    onOrganize: () -> Unit,
    onConvertToOther: () -> Unit,
    onToggleFavorite: () -> Unit,
    onTogglePin: () -> Unit = {},
    onAssignCategory: () -> Unit = {},
    onMoveToVault: () -> Unit = {},
    onShare: () -> Unit = {},
    onSetPassword: () -> Unit = {},
    onDelete: () -> Unit,
    onPreviewFirstPage: () -> Unit = {}
) {
    var showMenu by remember { mutableStateOf(false) }

    val badgeColor = when (doc.fileType) {
        DeviceFileType.PDF -> AdfCoral
        DeviceFileType.TEXT -> Color(0xFF8B5CF6)
        else -> AdfElectricCyan
    }

    val badgeText = when (doc.fileType) {
        DeviceFileType.PDF -> "PDF"
        DeviceFileType.TEXT -> "TXT"
        else -> "FILE"
    }

    val borderStroke = when {
        isSelected -> SelectedCardBorder
        isLiquidTheme -> LiquidCardBorder
        doc.fileType == DeviceFileType.PDF -> PdfCardBorder
        doc.fileType == DeviceFileType.TEXT -> TextCardBorder
        else -> DefaultCardBorder
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                isSelected -> AdfElectricCyan.copy(alpha = 0.14f)
                isLiquidTheme -> GlassSurfaceDark
                else -> AdfObsidianSurface
            }
        ),
        shape = CardCornerShape,
        border = borderStroke,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .combinedClickable(
                onClick = onOpenStandard,
                onLongClick = onLongPress
            )
            .testTag("unified_doc_${doc.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isSelectionMode && doc.originalDoc != null) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onOpenStandard() },
                    colors = CheckboxDefaults.colors(checkedColor = AdfElectricCyan)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }

            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(DocThumbShape)
                    .background(badgeColor.copy(alpha = 0.14f))
                    .border(1.dp, if (doc.isPasswordProtected) Color(0xFF10B981).copy(alpha = 0.6f) else badgeColor.copy(alpha = 0.28f), DocThumbShape)
                    .clickable(enabled = doc.isPdf && !isSelectionMode) { onPreviewFirstPage() },
                contentAlignment = Alignment.Center
            ) {
                when {
                    doc.isPasswordProtected -> {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Password-protected PDF",
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    doc.fileType == DeviceFileType.PDF -> {
                        AdfIcon.PdfDoc(size = 28.dp, primaryColor = AdfCoral, accentColor = Color.White)
                    }
                    doc.fileType == DeviceFileType.TEXT -> {
                        AdfIcon.FileOpen(size = 26.dp, primaryColor = Color(0xFF8B5CF6), accentColor = Color.White)
                    }
                    else -> {
                        AdfIcon.FileOpen(size = 26.dp, primaryColor = badgeColor, accentColor = Color.White)
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Details
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (doc.isPinned) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = "Pinned",
                            tint = AdfElectricCyan,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = doc.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
                        color = AdfTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = badgeColor.copy(alpha = 0.15f)
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.ExtraBold),
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                    if (doc.isPasswordProtected) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFF10B981).copy(alpha = 0.16f),
                            modifier = Modifier.testTag("doc_locked_badge_${doc.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Locked",
                                    tint = Color(0xFF10B981),
                                    modifier = Modifier.size(9.dp)
                                )
                                Text(
                                    text = "LOCKED",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.ExtraBold),
                                    color = Color(0xFF10B981)
                                )
                            }
                        }
                    }
                    if (doc.originalDoc != null && doc.folderCategory.isNotBlank() && doc.folderCategory != "General") {
                        Spacer(modifier = Modifier.width(4.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = AdfElectricCyan.copy(alpha = 0.12f)
                        ) {
                            Text(
                                text = doc.folderCategory,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, fontWeight = FontWeight.SemiBold),
                                color = AdfElectricCyan,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (doc.isPdf && doc.pageCount > 0) {
                        Text(
                            text = "${doc.pageCount} pgs",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = AdfTextSecondary
                        )
                        Text("•", color = AdfTextMuted, style = MaterialTheme.typography.bodySmall)
                    }

                    val displaySize = doc.formattedSize.ifEmpty {
                        if (doc.sizeBytes > 0L) remember(doc.sizeBytes) { Formatter.formatShortFileSize(context, doc.sizeBytes) } else ""
                    }
                    if (displaySize.isNotEmpty()) {
                        Text(
                            text = displaySize,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = AdfTextSecondary
                        )
                        Text("•", color = AdfTextMuted, style = MaterialTheme.typography.bodySmall)
                    }

                    val displayDate = doc.formattedDate.ifEmpty {
                        if (doc.dateModified > 0L) remember(doc.dateModified) {
                            SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(doc.dateModified))
                        } else ""
                    }
                    if (displayDate.isNotEmpty()) {
                        Text(
                            text = displayDate,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = AdfTextMuted
                        )
                    }
                }
            }

            // Quick Pure Viewer Button
            IconButton(
                onClick = onOpenPureViewer,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                AdfIcon.PureViewer(size = 18.dp, primaryColor = AdfElectricCyan, accentColor = Color(0xFF10B981))
            }

            // Favorite Star
            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                AdfIcon.Star(
                    size = 18.dp,
                    isFilled = doc.isFavorite,
                    fillColor = Color(0xFFFBBF24),
                    outlineColor = if (doc.isFavorite) Color(0xFFFBBF24) else AdfTextMuted
                )
            }

            // More Options Dropdown Menu
            Box {
                IconButton(
                    onClick = { showMenu = true },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    AdfIcon.MenuDots(size = 18.dp, color = AdfTextSecondary)
                }

                if (showMenu) {
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { showMenu = false },
                        modifier = Modifier.background(AcrobatDarkSurfaceElevated)
                    ) {
                        if (doc.originalDoc != null) {
                            DropdownMenuItem(
                                text = { Text(if (doc.isPinned) "Unpin Document" else "Pin to Top", color = AdfElectricCyan) },
                                leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    showMenu = false
                                    onTogglePin()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Move to Folder (${doc.folderCategory})", color = AdfTextPrimary) },
                                leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    showMenu = false
                                    onAssignCategory()
                                }
                            )
                        }
                        if (doc.isPdf) {
                            DropdownMenuItem(
                                text = { Text("Open Reader & Tools", color = AdfTextPrimary) },
                                leadingIcon = { AdfIcon.Tools(size = 18.dp, primaryColor = AdfElectricCyan) },
                                onClick = {
                                    showMenu = false
                                    onOpenStandard()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Pure Viewer (Distraction Free)", color = AdfTextPrimary) },
                                leadingIcon = { AdfIcon.PureViewer(size = 18.dp, primaryColor = Color(0xFF10B981)) },
                                onClick = {
                                    showMenu = false
                                    onOpenPureViewer()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Preview First Page", color = AdfElectricCyan) },
                                leadingIcon = { AdfIcon.PureViewer(size = 18.dp, primaryColor = AdfElectricCyan) },
                                onClick = {
                                    showMenu = false
                                    onPreviewFirstPage()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Organize Pages", color = AdfTextPrimary) },
                                leadingIcon = { AdfIcon.Layers(size = 18.dp, primaryColor = AdfElectricCyan) },
                                onClick = {
                                    showMenu = false
                                    onOrganize()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Convert to Word (.docx)", color = AdfTextPrimary) },
                                leadingIcon = { AdfIcon.WordDoc(size = 18.dp, primaryColor = AdfVibrantBlue) },
                                onClick = {
                                    showMenu = false
                                    onConvertToOther()
                                }
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Open TXT Viewer", color = AdfTextPrimary) },
                                leadingIcon = { AdfIcon.FileOpen(size = 18.dp, primaryColor = AdfElectricCyan) },
                                onClick = {
                                    showMenu = false
                                    onOpenStandard()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Convert TXT to PDF", color = AdfTextPrimary) },
                                leadingIcon = { AdfIcon.PdfDoc(size = 18.dp, primaryColor = AdfCoral) },
                                onClick = {
                                    showMenu = false
                                    onConvertToOther()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Share...", color = AdfElectricCyan, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("doc_menu_share"),
                            onClick = {
                                showMenu = false
                                onShare()
                            }
                        )
                        if (doc.isPdf) {
                            DropdownMenuItem(
                                text = { Text("Set Password (AES-256)", color = Color(0xFF10B981), fontWeight = FontWeight.SemiBold) },
                                leadingIcon = { Icon(Icons.Default.VpnKey, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(18.dp)) },
                                modifier = Modifier.testTag("doc_menu_set_password"),
                                onClick = {
                                    showMenu = false
                                    onSetPassword()
                                }
                            )
                        }
                        if (doc.originalDoc != null && doc.isPdf) {
                            DropdownMenuItem(
                                text = { Text("Move to Private Vault", color = Color(0xFF10B981)) },
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    showMenu = false
                                    onMoveToVault()
                                }
                            )
                        }
                        HorizontalDivider(color = AcrobatDarkBorder)
                        DropdownMenuItem(
                            text = { Text("Delete Document", color = AdfCoral, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { AdfIcon.Delete(size = 18.dp, color = AdfCoral) },
                            modifier = Modifier.testTag("doc_menu_delete"),
                            onClick = {
                                showMenu = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}
