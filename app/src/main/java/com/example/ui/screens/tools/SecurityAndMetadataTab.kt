package com.example.ui.screens.tools

import android.content.ClipData
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.example.data.local.DocumentEntity
import com.example.data.pdf.PdfSecurityEngine
import com.example.ui.PdfViewModel
import com.example.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 100% Local PDF Security (Granular Owner/User Permissions Lock, Security & XMP Inspector)
 * and Full Metadata Editor + One-Tap Privacy Scrubber powered by Apache PDFBox.
 */
@Composable
fun SecurityAndMetadataTab(
    viewModel: PdfViewModel,
    documents: List<DocumentEntity>,
    currentDoc: DocumentEntity?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedDoc by remember(currentDoc, documents) {
        mutableStateOf(currentDoc ?: documents.firstOrNull())
    }
    var externalTempFile by remember { mutableStateOf<File?>(null) }
    var externalTitle by remember { mutableStateOf<String?>(null) }

    var metadataInfo by remember { mutableStateOf<PdfSecurityEngine.PdfMetadataInfo?>(null) }
    var inspectionResult by remember { mutableStateOf<PdfSecurityEngine.SecurityInspectionResult?>(null) }
    var inspectPassword by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var feedbackBanner by remember { mutableStateOf<String?>(null) }
    var createdOutputDoc by remember { mutableStateOf<DocumentEntity?>(null) }
    var showScrubConfirmDialog by remember { mutableStateOf(false) }

    // Editable metadata fields
    var metaTitle by remember { mutableStateOf("") }
    var metaAuthor by remember { mutableStateOf("") }
    var metaSubject by remember { mutableStateOf("") }
    var metaKeywords by remember { mutableStateOf("") }

    // Granular Encryption / Permission states
    var protectUserPassword by remember { mutableStateOf("") }
    var protectOwnerPassword by remember { mutableStateOf("") }
    var allowPrinting by remember { mutableStateOf(true) }
    var allowPrintingFaithful by remember { mutableStateOf(true) }
    var allowCopying by remember { mutableStateOf(false) }
    var allowModifyingContent by remember { mutableStateOf(false) }
    var allowModifyAnnotations by remember { mutableStateOf(false) }
    var allowFillInForms by remember { mutableStateOf(true) }
    var allowAssembleDocument by remember { mutableStateOf(false) }
    var allowAccessibility by remember { mutableStateOf(true) }
    var useAes256 by remember { mutableStateOf(true) }
    var unlockPassword by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            externalTempFile?.delete()
        }
    }

    val activeFile = externalTempFile ?: selectedDoc?.let { File(it.filePath) }
    val activeTitle = externalTitle ?: selectedDoc?.title ?: "No PDF selected"

    suspend fun refreshInspection(f: File, pwd: String = "") {
        PdfSecurityEngine.readMetadata(context, f, pwd).onSuccess { info ->
            metadataInfo = info
            metaTitle = info.title.ifBlank { selectedDoc?.title.orEmpty() }
            metaAuthor = info.author
            metaSubject = info.subject
            metaKeywords = info.keywords
        }
        PdfSecurityEngine.inspectPdfSecurity(context, f, pwd).onSuccess { sec ->
            inspectionResult = sec
        }
    }

    LaunchedEffect(activeFile?.absolutePath) {
        val f = activeFile ?: return@LaunchedEffect
        if (!f.exists()) return@LaunchedEffect
        refreshInspection(f)
    }

    val externalPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                var display = "Selected.pdf"
                try {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) display = c.getString(idx) ?: display
                    }
                } catch (_: Exception) {}
                val tmp = File(context.cacheDir, "sec_src_${System.currentTimeMillis()}.pdf")
                val copiedBytes = try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tmp).use { out -> input.copyTo(out) }
                    } ?: 0L
                } catch (_: Exception) {
                    0L
                }
                if (copiedBytes > 0L && tmp.exists() && tmp.length() > 0L) {
                    withContext(Dispatchers.Main) {
                        externalTempFile?.takeIf { it.absolutePath != tmp.absolutePath }?.delete()
                        selectedDoc = null
                        externalTempFile = tmp
                        externalTitle = display.removeSuffix(".pdf")
                        feedbackBanner = null
                    }
                } else {
                    tmp.delete()
                    withContext(Dispatchers.Main) {
                        feedbackBanner = "Could not load selected PDF."
                    }
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("sec_tab_list"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        // 1. Target Document Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurface),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AcrobatDarkBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = AdfElectricCyan)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("PDF Security & Metadata Studio", fontWeight = FontWeight.Bold, color = AcrobatTextPrimary)
                            Text("Granular AES permissions, XMP inspector & privacy scrubber", fontSize = 11.sp, color = AcrobatTextSecondary)
                        }
                    }

                    Text(
                        text = "Active File: $activeTitle",
                        color = AdfElectricCyan,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    metadataInfo?.let { info ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                color = if (info.isEncrypted) Color(0xFFEF4444).copy(alpha = 0.2f) else Color(0xFF10B981).copy(alpha = 0.2f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = if (info.isEncrypted) "ENCRYPTED" else "UNLOCKED",
                                    color = if (info.isEncrypted) Color(0xFFFCA5A5) else Color(0xFF6EE7B7),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            if (info.pageCount > 0) {
                                Surface(color = AcrobatDarkSurfaceElevated, shape = RoundedCornerShape(6.dp)) {
                                    Text(
                                        text = "${info.pageCount} pages",
                                        color = AcrobatTextSecondary,
                                        fontSize = 10.sp,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Surface(
                                color = if (info.hasXmpMetadata) AdfAmber.copy(alpha = 0.2f) else AcrobatDarkSurfaceElevated,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = if (info.hasXmpMetadata) "XMP (${info.xmpByteCount}B)" else "NO XMP",
                                    color = if (info.hasXmpMetadata) AdfAmber else AcrobatTextSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { externalPicker.launch(arrayOf("application/pdf")) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("sec_pick_external_pdf")
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Browse Storage", fontSize = 12.sp)
                        }

                        if (documents.isNotEmpty()) {
                            var showDocDropdown by remember { mutableStateOf(false) }
                            Box(modifier = Modifier.weight(1f)) {
                                OutlinedButton(
                                    onClick = { showDocDropdown = true },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sec_pick_library_pdf")
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Library", fontSize = 12.sp)
                                }
                                DropdownMenu(
                                    expanded = showDocDropdown,
                                    onDismissRequest = { showDocDropdown = false }
                                ) {
                                    documents.take(12).forEach { doc ->
                                        DropdownMenuItem(
                                            text = { Text(doc.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            onClick = {
                                                showDocDropdown = false
                                                externalTempFile?.delete()
                                                externalTempFile = null
                                                externalTitle = null
                                                selectedDoc = doc
                                                feedbackBanner = null
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    feedbackBanner?.let { msg ->
                        Text(msg, color = AdfElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        // 2. Security & Permissions Inspector Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurface),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AcrobatDarkBorder),
                modifier = Modifier.fillMaxWidth().testTag("sec_inspector_card")
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Security & XMP Inspector", fontWeight = FontWeight.Bold, color = AcrobatTextPrimary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = inspectPassword,
                            onValueChange = { inspectPassword = it },
                            label = { Text("Inspect Password (if locked)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.weight(1f).testTag("sec_inspect_pwd")
                        )
                        Button(
                            onClick = {
                                val f = activeFile ?: return@Button
                                scope.launch {
                                    isBusy = true
                                    refreshInspection(f, inspectPassword)
                                    isBusy = false
                                }
                            },
                            enabled = activeFile != null && !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("sec_inspect_button")
                        ) {
                            Text("Inspect", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    inspectionResult?.let { sec ->
                        val encText = when {
                            !sec.isEncrypted -> "Unencrypted (All Permissions Open)"
                            sec.requiresPasswordToOpen -> "Encrypted (Password Required to Inspect Flags)"
                            else -> "Encrypted (${sec.encryptionKeyBits ?: 256}-bit Key)"
                        }
                        Text(encText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AdfElectricCyan)

                        if (!sec.requiresPasswordToOpen) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                PermissionBadge("Print", sec.canPrint, Modifier.weight(1f))
                                PermissionBadge("Copy", sec.canExtractContent, Modifier.weight(1f))
                                PermissionBadge("Edit", sec.canModify, Modifier.weight(1f))
                                PermissionBadge("Forms", sec.canFillInForm, Modifier.weight(1f))
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                PermissionBadge("HD Print", sec.canPrintFaithful, Modifier.weight(1f))
                                PermissionBadge("Annotate", sec.canModifyAnnotations, Modifier.weight(1f))
                                PermissionBadge("Assemble", sec.canAssembleDocument, Modifier.weight(1f))
                                PermissionBadge("A11y", sec.canExtractForAccessibility, Modifier.weight(1f))
                            }

                            if (sec.creator.isNotBlank() || sec.producer.isNotBlank() || sec.creationDate.isNotBlank()) {
                                HorizontalDivider(color = AcrobatDarkBorder)
                                if (sec.creator.isNotBlank()) {
                                    Text("Creator: ${sec.creator}", fontSize = 11.sp, color = AcrobatTextSecondary)
                                }
                                if (sec.producer.isNotBlank()) {
                                    Text("Producer: ${sec.producer}", fontSize = 11.sp, color = AcrobatTextSecondary)
                                }
                                if (sec.creationDate.isNotBlank() || sec.modificationDate.isNotBlank()) {
                                    Text(
                                        text = "Dates: Created ${sec.creationDate.ifBlank { "—" }} • Modified ${sec.modificationDate.ifBlank { "—" }}",
                                        fontSize = 11.sp,
                                        color = AcrobatTextSecondary
                                    )
                                }
                            }

                            if (sec.xmpFields.isNotEmpty()) {
                                Text("XMP Stream Properties:", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AdfAmber)
                                sec.xmpFields.entries.take(6).forEach { (k, v) ->
                                    Text("• $k: $v", fontSize = 10.5.sp, color = AcrobatTextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Granular Password & Permissions Protection (Encrypt PDF)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurface),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AcrobatDarkBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Granular Owner / User Lock (AES)", fontWeight = FontWeight.Bold, color = AcrobatTextPrimary)

                    OutlinedTextField(
                        value = protectUserPassword,
                        onValueChange = { protectUserPassword = it },
                        label = { Text("User / Open Password (Optional if Owner set)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_protect_user_pwd")
                    )
                    OutlinedTextField(
                        value = protectOwnerPassword,
                        onValueChange = { protectOwnerPassword = it },
                        label = { Text("Owner / Permissions Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_protect_owner_pwd")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("AES Encryption Strength", color = AcrobatTextSecondary, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = !useAes256,
                                onClick = { useAes256 = false },
                                label = { Text("AES-128", fontSize = 11.sp) }
                            )
                            FilterChip(
                                selected = useAes256,
                                onClick = { useAes256 = true },
                                label = { Text("AES-256", fontSize = 11.sp) }
                            )
                        }
                    }

                    PermissionSwitchRow("Allow Printing", allowPrinting, "sec_perm_print") { allowPrinting = it }
                    PermissionSwitchRow("Allow High-Resolution Printing", allowPrintingFaithful, "sec_perm_print_hd") { allowPrintingFaithful = it }
                    PermissionSwitchRow("Allow Text / Image Copying", allowCopying, "sec_perm_copy") { allowCopying = it }
                    PermissionSwitchRow("Allow Content Modification", allowModifyingContent, "sec_perm_modify") { allowModifyingContent = it }
                    PermissionSwitchRow("Allow Annotations & Comments", allowModifyAnnotations, "sec_perm_annotations") { allowModifyAnnotations = it }
                    PermissionSwitchRow("Allow Filling Form Fields", allowFillInForms, "sec_perm_forms") { allowFillInForms = it }
                    PermissionSwitchRow("Allow Document Assembly (Rotate/Merge)", allowAssembleDocument, "sec_perm_assemble") { allowAssembleDocument = it }
                    PermissionSwitchRow("Allow Screen-Reader Accessibility", allowAccessibility, "sec_perm_a11y") { allowAccessibility = it }

                    Button(
                        onClick = {
                            val src = activeFile ?: return@Button
                            isBusy = true
                            val permOpts = PdfSecurityEngine.PermissionOptions(
                                allowPrinting = allowPrinting,
                                allowPrintingFaithful = allowPrintingFaithful,
                                allowCopying = allowCopying,
                                allowModifyingContent = allowModifyingContent,
                                allowModifyAnnotations = allowModifyAnnotations,
                                allowFillInForms = allowFillInForms,
                                allowAssembleDocument = allowAssembleDocument,
                                allowAccessibility = allowAccessibility,
                                keyLengthBits = if (useAes256) 256 else 128
                            )
                            viewModel.protectPdfWithPassword(
                                sourceFile = src,
                                baseTitle = activeTitle,
                                userPassword = protectUserPassword,
                                ownerPassword = protectOwnerPassword.ifBlank { protectUserPassword },
                                permissions = permOpts
                            ) { result ->
                                isBusy = false
                                result.onSuccess { outDoc ->
                                    createdOutputDoc = outDoc
                                    protectUserPassword = ""
                                    protectOwnerPassword = ""
                                    feedbackBanner = "Protected copy saved: ${outDoc.title}.pdf"
                                }.onFailure { err ->
                                    feedbackBanner = err.localizedMessage ?: "Encryption failed."
                                }
                            }
                        },
                        enabled = activeFile != null && (protectUserPassword.isNotBlank() || protectOwnerPassword.isNotBlank()) && !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = CrimsonPrimary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sec_encrypt_button")
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Create Password-Protected Copy", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 4. Unlock Password-Protected PDF
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurface),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AcrobatDarkBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Unlock / Remove Password", fontWeight = FontWeight.Bold, color = AcrobatTextPrimary)
                    OutlinedTextField(
                        value = unlockPassword,
                        onValueChange = { unlockPassword = it },
                        label = { Text("Current PDF Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_unlock_pwd_input")
                    )
                    Button(
                        onClick = {
                            val src = activeFile ?: return@Button
                            isBusy = true
                            viewModel.unlockProtectedPdf(
                                sourceFile = src,
                                baseTitle = activeTitle,
                                password = unlockPassword
                            ) { result ->
                                isBusy = false
                                result.onSuccess { outDoc ->
                                    createdOutputDoc = outDoc
                                    unlockPassword = ""
                                    feedbackBanner = "Unlocked PDF saved: ${outDoc.title}.pdf"
                                }.onFailure { err ->
                                    feedbackBanner = err.localizedMessage ?: "Failed to unlock PDF."
                                }
                            }
                        },
                        enabled = activeFile != null && unlockPassword.isNotBlank() && !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sec_unlock_button")
                    ) {
                        Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Unlock & Save Copy", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 5. Document Metadata Editor & One-Tap Privacy Scrubber
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurface),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, AcrobatDarkBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Metadata Editor & Privacy Scrubber", fontWeight = FontWeight.Bold, color = AcrobatTextPrimary)
                    OutlinedTextField(
                        value = metaTitle,
                        onValueChange = { metaTitle = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_meta_title")
                    )
                    OutlinedTextField(
                        value = metaAuthor,
                        onValueChange = { metaAuthor = it },
                        label = { Text("Author") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_meta_author")
                    )
                    OutlinedTextField(
                        value = metaSubject,
                        onValueChange = { metaSubject = it },
                        label = { Text("Subject") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_meta_subject")
                    )
                    OutlinedTextField(
                        value = metaKeywords,
                        onValueChange = { metaKeywords = it },
                        label = { Text("Keywords (comma-separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("sec_meta_keywords")
                    )
                    Button(
                        onClick = {
                            val src = activeFile ?: return@Button
                            isBusy = true
                            viewModel.updatePdfMetadata(
                                doc = selectedDoc,
                                sourceFile = src,
                                title = metaTitle,
                                author = metaAuthor,
                                subject = metaSubject,
                                keywords = metaKeywords
                            ) { result ->
                                isBusy = false
                                result.onSuccess { msg ->
                                    feedbackBanner = msg
                                    scope.launch { refreshInspection(src, inspectPassword) }
                                }.onFailure { err ->
                                    feedbackBanner = err.localizedMessage ?: "Metadata update failed."
                                }
                            }
                        },
                        enabled = activeFile != null && !isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan, contentColor = AdfMidnightBackground),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sec_save_meta_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save Metadata to PDF", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 6. One-Tap Privacy Scrubber Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = AcrobatDarkSurface),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color(0xFFF43F5E).copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("One-Tap Privacy Scrubber", fontWeight = FontWeight.Bold, color = Color(0xFFF43F5E))
                    Text(
                        "Losslessly strips Title, Author, Creator, Producer, Dates, and XMP streams while preserving pages.",
                        color = AcrobatTextSecondary,
                        fontSize = 11.5.sp
                    )
                    OutlinedButton(
                        onClick = { showScrubConfirmDialog = true },
                        enabled = activeFile != null && !isBusy,
                        border = BorderStroke(1.dp, Color(0xFFF43F5E).copy(alpha = 0.65f)),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sec_scrub_metadata_button")
                    ) {
                        Icon(Icons.Default.CleaningServices, contentDescription = null, tint = Color(0xFFF43F5E), modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Scrub All Info + XMP Metadata", color = Color(0xFFF43F5E), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showScrubConfirmDialog && activeFile != null) {
        AlertDialog(
            onDismissRequest = { showScrubConfirmDialog = false },
            containerColor = AcrobatDarkSurfaceElevated,
            title = { Text("Scrub All PDF Metadata?", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Strips Title, Author, Subject, Keywords, Creator, Producer, Dates, and the full XMP XML metadata packet without altering page content.",
                    color = AcrobatTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showScrubConfirmDialog = false
                        isBusy = true
                        viewModel.scrubPdfMetadata(
                            doc = selectedDoc,
                            sourceFile = activeFile,
                            password = inspectPassword,
                            saveAsNewCopy = false
                        ) { res ->
                            isBusy = false
                            res.onSuccess { msg ->
                                feedbackBanner = msg
                                metaTitle = ""
                                metaAuthor = ""
                                metaSubject = ""
                                metaKeywords = ""
                                scope.launch { refreshInspection(activeFile, inspectPassword) }
                            }.onFailure { err ->
                                feedbackBanner = err.localizedMessage ?: "Privacy scrub failed."
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF43F5E)),
                    modifier = Modifier.testTag("sec_scrub_confirm_button")
                ) {
                    Text("Scrub Now", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showScrubConfirmDialog = false
                            isBusy = true
                            viewModel.scrubPdfMetadata(
                                doc = selectedDoc,
                                sourceFile = activeFile,
                                password = inspectPassword,
                                saveAsNewCopy = true
                            ) { res ->
                                isBusy = false
                                res.onSuccess { msg -> feedbackBanner = msg }
                                    .onFailure { err -> feedbackBanner = err.localizedMessage ?: "Scrub copy failed." }
                            }
                        },
                        modifier = Modifier.testTag("sec_scrub_copy_button")
                    ) {
                        Text("Save Clean Copy", color = AdfElectricCyan)
                    }
                    TextButton(onClick = { showScrubConfirmDialog = false }) {
                        Text("Cancel", color = AcrobatTextSecondary)
                    }
                }
            }
        )
    }

    createdOutputDoc?.let { outDoc ->
        AlertDialog(
            onDismissRequest = { createdOutputDoc = null },
            containerColor = AcrobatDarkSurfaceElevated,
            title = { Text("Security Output Ready", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("${outDoc.title}.pdf saved to your library (${outDoc.pageCount} pages).", color = AcrobatTextSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        createdOutputDoc = null
                        try {
                            val pdfFile = File(outDoc.filePath)
                            val shareUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/pdf"
                                putExtra(Intent.EXTRA_STREAM, shareUri)
                                putExtra(Intent.EXTRA_SUBJECT, "${outDoc.title}.pdf")
                                clipData = ClipData.newUri(context.contentResolver, "${outDoc.title}.pdf", shareUri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(intent, "Share ${outDoc.title}.pdf"))
                        } catch (e: Exception) {
                            feedbackBanner = "Unable to share PDF: ${e.localizedMessage ?: "No compatible app found"}"
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan, contentColor = AdfMidnightBackground)
                ) {
                    Text("Share PDF", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { createdOutputDoc = null }) {
                    Text("Close", color = AcrobatTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun PermissionBadge(label: String, allowed: Boolean, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (allowed) Color(0xFF10B981).copy(alpha = 0.16f) else Color(0xFFEF4444).copy(alpha = 0.16f),
        modifier = modifier
    ) {
        Text(
            text = if (allowed) "✓ $label" else "✕ $label",
            color = if (allowed) Color(0xFF6EE7B7) else Color(0xFFFCA5A5),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun PermissionSwitchRow(
    label: String,
    checked: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = AcrobatTextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
