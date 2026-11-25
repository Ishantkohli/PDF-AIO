package com.example.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.DocumentEntity
import com.example.data.local.VaultDocumentEntity
import com.example.data.vault.BiometricAuthHelper
import com.example.data.vault.VaultPreferences
import com.example.ui.PdfViewModel
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateVaultScreen(
    viewModel: PdfViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val vaultDocs by viewModel.vaultDocuments.collectAsStateWithLifecycle()
    val libraryDocs by viewModel.documents.collectAsStateWithLifecycle()
    val isUnlocked by viewModel.isVaultUnlocked.collectAsStateWithLifecycle()
    val autoLockSeconds by viewModel.vaultAutoLockSeconds.collectAsStateWithLifecycle()
    val activeThemeStyle by ThemeManager.currentTheme.collectAsStateWithLifecycle()
    val isLiquidTheme = activeThemeStyle == AppThemeStyle.LIQUID_GLASS || activeThemeStyle == AppThemeStyle.FROSTED_CRYSTAL
    val scheme = ThemeManager.getColorScheme(activeThemeStyle)

    var authErrorMessage by remember { mutableStateOf<String?>(null) }
    var showMoveLibraryDialog by remember { mutableStateOf(false) }
    var pendingDeleteItem by remember { mutableStateOf<VaultDocumentEntity?>(null) }

    val availability = remember(context) { BiometricAuthHelper.checkAvailability(context) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.importPdfToVault(uri)
        }
    }

    fun triggerVaultUnlock() {
        authErrorMessage = null
        val activity = context as? FragmentActivity
        if (activity == null) {
            authErrorMessage = "Biometric prompt requires an active FragmentActivity."
            return
        }
        if (availability == BiometricAuthHelper.AuthAvailability.NO_SECURITY_CONFIGURED) {
            authErrorMessage = "Set up a screen lock PIN, pattern, or biometric in Android Settings to unlock Private Vault."
            return
        }
        BiometricAuthHelper.authenticate(
            activity = activity,
            onSuccess = {
                authErrorMessage = null
                viewModel.setVaultUnlocked(true)
            },
            onError = { err ->
                authErrorMessage = err
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(AdfElectricCyan.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isUnlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                                contentDescription = null,
                                tint = AdfElectricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Private Document Vault",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = scheme.onBackground
                            )
                            Text(
                                text = if (isUnlocked) "Unlocked • AES-256-GCM Hardware Keystore" else "Locked • Hidden from Main Library",
                                fontSize = 11.sp,
                                color = scheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("vault_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AdfElectricCyan)
                    }
                },
                actions = {
                    if (isUnlocked) {
                        IconButton(
                            onClick = { viewModel.lockVaultAndWipeDecrypted() },
                            modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("vault_lock_now_button")
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = "Lock Vault Now", tint = AdfCoral)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isLiquidTheme) Color.Transparent else scheme.background
                )
            )
        },
        containerColor = if (isLiquidTheme) Color.Transparent else scheme.background
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            if (!isUnlocked) {
                // Locked Gate
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 600.dp)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 28.dp)
                ) {
                    item {
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isLiquidTheme) GlassSurfaceDark else AcrobatDarkSurface
                            ),
                            border = BorderStroke(1.dp, AdfElectricCyan.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth().testTag("vault_locked_gate")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(AdfElectricCyan.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.VerifiedUser,
                                        contentDescription = null,
                                        tint = AdfElectricCyan,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }

                                Text(
                                    text = "Private Vault Protected",
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    color = scheme.onSurface
                                )

                                Text(
                                    text = "${vaultDocs.size} encrypted PDF(s) sealed with AES-256-GCM inside Android Hardware Keystore. Decrypted previews live only in ephemeral memory/cache and wipe immediately when locked.",
                                    fontSize = 12.5.sp,
                                    color = scheme.onSurfaceVariant
                                )

                                authErrorMessage?.let { msg ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = AdfCoral.copy(alpha = 0.16f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = msg,
                                            color = AdfCoral,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
                                }

                                Button(
                                    onClick = { triggerVaultUnlock() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AdfElectricCyan,
                                        contentColor = AdfMidnightBackground
                                    ),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("vault_unlock_button")
                                ) {
                                    Icon(Icons.Default.Fingerprint, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Unlock with Biometric / Device PIN", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    item {
                        VaultAutoLockCard(
                            selectedSeconds = autoLockSeconds,
                            onSelectSeconds = { viewModel.setVaultAutoLockSeconds(it) },
                            surfaceColor = if (isLiquidTheme) GlassSurfaceDark else AcrobatDarkSurface,
                            onSurfaceColor = scheme.onSurface,
                            mutedColor = scheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                // Unlocked Vault Content
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 640.dp)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("vault_unlocked_list"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 32.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { importLauncher.launch(arrayOf("application/pdf")) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AdfElectricCyan,
                                    contentColor = AdfMidnightBackground
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_import_pdf_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Import PDF", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                            }

                            OutlinedButton(
                                onClick = { showMoveLibraryDialog = true },
                                enabled = libraryDocs.isNotEmpty(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("vault_move_from_library_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("From Library", fontSize = 12.5.sp)
                            }
                        }
                    }

                    item {
                        VaultAutoLockCard(
                            selectedSeconds = autoLockSeconds,
                            onSelectSeconds = { viewModel.setVaultAutoLockSeconds(it) },
                            surfaceColor = if (isLiquidTheme) GlassSurfaceDark else AcrobatDarkSurface,
                            onSurfaceColor = scheme.onSurface,
                            mutedColor = scheme.onSurfaceVariant
                        )
                    }

                    if (vaultDocs.isEmpty()) {
                        item {
                            Card(
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isLiquidTheme) GlassSurfaceDark else AcrobatDarkSurface
                                ),
                                border = BorderStroke(1.dp, AcrobatDarkBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.Shield, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(36.dp))
                                    Text("No Documents in Vault Yet", color = scheme.onSurface, fontWeight = FontWeight.Bold)
                                    Text(
                                        "Import a sensitive PDF or move one from your Library to seal it with AES-256-GCM encryption.",
                                        color = scheme.onSurfaceVariant,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    } else {
                        items(vaultDocs, key = { it.id }) { item ->
                            VaultDocumentCard(
                                item = item,
                                surfaceColor = if (isLiquidTheme) GlassSurfaceDark else AcrobatDarkSurface,
                                onSurfaceColor = scheme.onSurface,
                                mutedColor = scheme.onSurfaceVariant,
                                onOpen = { viewModel.openVaultDocumentTemporarily(item) },
                                onRestore = { viewModel.restoreVaultDocumentToLibrary(item) },
                                onDelete = { pendingDeleteItem = item }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showMoveLibraryDialog) {
        AlertDialog(
            onDismissRequest = { showMoveLibraryDialog = false },
            containerColor = AcrobatDarkSurfaceElevated,
            title = { Text("Move Library PDF to Vault", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(libraryDocs, key = { it.id }) { doc ->
                        Surface(
                            onClick = {
                                showMoveLibraryDialog = false
                                viewModel.moveDocumentToVault(doc)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = AdfMidnightSurface,
                            border = BorderStroke(1.dp, AdfBorderSubtle),
                            modifier = Modifier.fillMaxWidth().testTag("vault_pick_lib_${doc.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(doc.title, color = AdfTextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${doc.pageCount} pages", color = AdfTextSecondary, fontSize = 11.sp)
                                }
                                Icon(Icons.Default.Lock, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMoveLibraryDialog = false }) {
                    Text("Close", color = AdfTextSecondary)
                }
            }
        )
    }

    pendingDeleteItem?.let { victim ->
        AlertDialog(
            onDismissRequest = { pendingDeleteItem = null },
            containerColor = AcrobatDarkSurfaceElevated,
            title = { Text("Delete Encrypted Document?", color = AcrobatTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "\"${victim.title}\" will be overwritten with random bytes and permanently deleted from your Private Vault.",
                    color = AcrobatTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteVaultDocument(victim)
                        pendingDeleteItem = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfCoral)
                ) {
                    Text("Delete Forever", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteItem = null }) {
                    Text("Cancel", color = AcrobatTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun VaultAutoLockCard(
    selectedSeconds: Int,
    onSelectSeconds: (Int) -> Unit,
    surfaceColor: Color,
    onSurfaceColor: Color,
    mutedColor: Color
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = surfaceColor),
        border = BorderStroke(1.dp, AcrobatDarkBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Timer, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Auto-Lock Timeout", color = onSurfaceColor, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(
                text = "Locks Vault and wipes ephemeral plaintext previews when leaving the app.",
                color = mutedColor,
                fontSize = 11.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val options = listOf(
                    VaultPreferences.AUTO_LOCK_IMMEDIATE to "Immediate",
                    VaultPreferences.AUTO_LOCK_ONE_MINUTE to "1 min",
                    VaultPreferences.AUTO_LOCK_FIVE_MINUTES to "5 min"
                )
                options.forEach { (sec, label) ->
                    FilterChip(
                        selected = selectedSeconds == sec,
                        onClick = { onSelectSeconds(sec) },
                        label = { Text(label, fontSize = 11.sp) },
                        modifier = Modifier.weight(1f).testTag("vault_autolock_$sec")
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultDocumentCard(
    item: VaultDocumentEntity,
    surfaceColor: Color,
    onSurfaceColor: Color,
    mutedColor: Color,
    onOpen: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()) }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = surfaceColor),
        border = BorderStroke(1.dp, AdfElectricCyan.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth().testTag("vault_card_${item.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(AdfElectricCyan.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Shield, contentDescription = null, tint = AdfElectricCyan)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        color = onSurfaceColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${item.pageCount} pgs • ${Formatter.formatShortFileSize(context, item.originalFileSizeBytes)} • Added ${dateFormat.format(Date(item.addedTimestamp))}",
                        color = mutedColor,
                        fontSize = 11.sp
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF10B981).copy(alpha = 0.18f)
                ) {
                    Text(
                        text = "AES-256",
                        color = Color(0xFF10B981),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpen,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AdfElectricCyan.copy(alpha = 0.18f),
                        contentColor = AdfElectricCyan
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("vault_open_item_${item.id}")
                ) {
                    Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("View", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = onRestore,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("vault_restore_item_${item.id}")
                ) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Restore", fontSize = 12.sp)
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.defaultMinSize(48.dp, 48.dp).testTag("vault_delete_item_${item.id}")
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete from Vault", tint = AdfCoral)
                }
            }
        }
    }
}
