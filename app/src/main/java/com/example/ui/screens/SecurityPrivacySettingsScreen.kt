package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockClock
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.security.ProtectedPdfKeystoreStore
import com.example.data.security.ProtectedPdfPreferences
import com.example.data.security.ProtectedSessionManager
import com.example.data.vault.BiometricAuthHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Security & Privacy → Protected PDFs.
 * Manages saved biometric unlocks, auto-lock timer, screenshot/recents protection,
 * protected thumbnail visibility, temporary session cleanup, and instant lock controls.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SecurityPrivacySettingsScreen(
    onBack: () -> Unit,
    onLockAllActive: () -> Unit,
    onNotify: (String) -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ProtectedPdfPreferences.ensureLoaded(context)
    }

    val prefs by ProtectedPdfPreferences.state.collectAsState()
    val activeSession by ProtectedSessionManager.session.collectAsState()

    var savedCredentials by remember { mutableStateOf(ProtectedPdfKeystoreStore.listCredentials(context)) }
    var storageStats by remember { mutableStateOf(ProtectedSessionManager.getSessionStorageStats(context)) }
    var hwLevel by remember { mutableStateOf(ProtectedPdfKeystoreStore.probeHardwareSecurity()) }
    val bioAvailability = remember(context) { BiometricAuthHelper.checkCryptoAvailability(context) }

    var showCustomTimerDialog by remember { mutableStateOf(false) }
    var customTimerInput by remember { mutableStateOf(prefs.autoLockSeconds.toString()) }
    var showClearAllDialog by remember { mutableStateOf(false) }
    var pendingRemoveItem by remember { mutableStateOf<ProtectedPdfKeystoreStore.SavedCredentialMeta?>(null) }

    fun refreshStats() {
        savedCredentials = ProtectedPdfKeystoreStore.listCredentials(context)
        storageStats = ProtectedSessionManager.getSessionStorageStats(context)
    }

    if (showCustomTimerDialog) {
        AlertDialog(
            onDismissRequest = { showCustomTimerDialog = false },
            title = { Text("Custom Auto-Lock Timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter delay in seconds (${ProtectedPdfPreferences.MIN_CUSTOM_AUTO_LOCK_SECONDS}–${ProtectedPdfPreferences.MAX_CUSTOM_AUTO_LOCK_SECONDS}s) before locked PDFs require re-entry after leaving the app.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = customTimerInput,
                        onValueChange = { raw -> customTimerInput = raw.filter { it.isDigit() }.take(4) },
                        singleLine = true,
                        label = { Text("Seconds") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("custom_autolock_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val secs = customTimerInput.toIntOrNull() ?: ProtectedPdfPreferences.DEFAULT_AUTO_LOCK_SECONDS
                        ProtectedPdfPreferences.setAutoLockSeconds(context, secs)
                        showCustomTimerDialog = false
                        onNotify("Auto-lock set to ${ProtectedPdfPreferences.formatTimeoutLabel(ProtectedPdfPreferences.state.value.autoLockSeconds)}.")
                    },
                    modifier = Modifier.testTag("custom_autolock_save_button")
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomTimerDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text("Clear All Saved Unlocks?") },
            text = {
                Text("This removes all saved biometric quick-unlock entries. Your PDF files remain encrypted and can still be opened with their passwords.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        ProtectedPdfKeystoreStore.clearAllCredentials(context)
                        showClearAllDialog = false
                        refreshStats()
                        onNotify("Cleared all saved biometric unlocks.")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_clear_all_credentials_button")
                ) {
                    Text("Clear All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllDialog = false }) { Text("Cancel") }
            }
        )
    }

    pendingRemoveItem?.let { item ->
        AlertDialog(
            onDismissRequest = { pendingRemoveItem = null },
            title = { Text("Remove Saved Unlock?") },
            text = { Text("Remove biometric quick unlock for \"${item.displayLabel}\"? The PDF stays encrypted.") },
            confirmButton = {
                Button(
                    onClick = {
                        ProtectedPdfKeystoreStore.removeCredentialByHash(context, item.docKeyHash)
                        pendingRemoveItem = null
                        refreshStats()
                        onNotify("Removed saved unlock.")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveItem = null }) { Text("Cancel") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Security & Privacy",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Protected PDFs",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("security_privacy_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { Spacer(Modifier.height(4.dp)) }

                // Active session / quick lock card
                item {
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "Active protected session",
                                    tint = if (activeSession != null) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = if (activeSession != null) "1 Protected PDF Open" else "All Protected PDFs Locked",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        text = activeSession?.displayTitle ?: "No active unlock session in memory",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    onLockAllActive()
                                    refreshStats()
                                    onNotify("Locked active protected documents.")
                                },
                                enabled = activeSession != null,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("lock_all_protected_button")
                            ) {
                                Text("Lock Now")
                            }
                        }
                    }
                }

                // Auto-lock timer
                item {
                    SectionCard {
                        SectionHeader(
                            icon = Icons.Rounded.LockClock,
                            title = "Automatic Lock Timer",
                            subtitle = "Current: ${prefs.autoLockLabel} • Also locks when device screen turns off"
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ProtectedPdfPreferences.PRESET_TIMEOUTS_SECONDS.forEach { seconds ->
                                FilterChip(
                                    selected = prefs.autoLockSeconds == seconds,
                                    onClick = {
                                        ProtectedPdfPreferences.setAutoLockSeconds(context, seconds)
                                        onNotify("Auto-lock set to ${ProtectedPdfPreferences.formatTimeoutLabel(seconds)}.")
                                    },
                                    label = { Text(ProtectedPdfPreferences.formatTimeoutLabel(seconds)) },
                                    modifier = Modifier.testTag("autolock_chip_$seconds")
                                )
                            }
                            FilterChip(
                                selected = prefs.autoLockSeconds !in ProtectedPdfPreferences.PRESET_TIMEOUTS_SECONDS,
                                onClick = {
                                    customTimerInput = prefs.autoLockSeconds.toString()
                                    showCustomTimerDialog = true
                                },
                                label = { Text("Custom") },
                                modifier = Modifier.testTag("autolock_chip_custom")
                            )
                        }
                    }
                }

                // Privacy toggles
                item {
                    SectionCard {
                        ToggleRow(
                            icon = Icons.Rounded.Fingerprint,
                            title = "Biometric Quick Unlock",
                            subtitle = when (bioAvailability) {
                                BiometricAuthHelper.AuthAvailability.READY ->
                                    "Keystore: ${hwLevel.name.replace('_', ' ')} • Opt-in per document (off by default)"
                                BiometricAuthHelper.AuthAvailability.NO_SECURITY_CONFIGURED ->
                                    "Enroll a strong biometric or device lock in Android Settings"
                                BiometricAuthHelper.AuthAvailability.HARDWARE_UNAVAILABLE ->
                                    "Biometric hardware unavailable on this device"
                            },
                            checked = prefs.biometricMasterEnabled,
                            onCheckedChange = { ProtectedPdfPreferences.setBiometricMasterEnabled(context, it) },
                            testTag = "toggle_biometric_master"
                        )
                        Spacer(Modifier.height(12.dp))
                        ToggleRow(
                            icon = Icons.Rounded.Screenshot,
                            title = "Screenshot & Screen Recording Protection",
                            subtitle = "Applies FLAG_SECURE while protected PDFs or unlock prompts are visible",
                            checked = prefs.screenshotProtectionEnabled,
                            onCheckedChange = { ProtectedPdfPreferences.setScreenshotProtectionEnabled(context, it) },
                            testTag = "toggle_screenshot_protection"
                        )
                        Spacer(Modifier.height(12.dp))
                        ToggleRow(
                            icon = Icons.Rounded.VisibilityOff,
                            title = "Hide Recent Apps Preview",
                            subtitle = "Conceals protected content immediately when switching apps",
                            checked = prefs.hideRecentsPreviewEnabled,
                            onCheckedChange = { ProtectedPdfPreferences.setHideRecentsPreviewEnabled(context, it) },
                            testTag = "toggle_hide_recents"
                        )
                        Spacer(Modifier.height(12.dp))
                        ToggleRow(
                            icon = Icons.Rounded.Security,
                            title = "Hide Protected PDF Thumbnails",
                            subtitle = "Shows a lock shield instead of page previews for protected PDFs",
                            checked = prefs.hideProtectedThumbnailsEnabled,
                            onCheckedChange = { ProtectedPdfPreferences.setHideProtectedThumbnailsEnabled(context, it) },
                            testTag = "toggle_hide_thumbnails"
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = "Platform limitation note",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp).padding(top = 2.dp)
                            )
                            Text(
                                text = "FLAG_SECURE blocks standard screenshots and screen recording, but cannot prevent external cameras or rooted/modified OS capture.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Temporary session storage cleanup
                item {
                    SectionCard {
                        val sizeKb = (storageStats.totalBytes / 1024L).coerceAtLeast(if (storageStats.totalBytes > 0) 1L else 0L)
                        SectionHeader(
                            icon = Icons.Rounded.CleaningServices,
                            title = "Temporary Document Files",
                            subtitle = if (storageStats.fileCount == 0) {
                                "Clean • 0 temporary session files in isolated storage"
                            } else {
                                "${storageStats.fileCount} file(s) • ${sizeKb} KB in isolated no-backup storage"
                            }
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = {
                                val keep = activeSession?.let {
                                    ProtectedSessionManager.getActiveTempFileFor(it.docKey)
                                }
                                val removed = ProtectedSessionManager.sweepOrphanedSessionFiles(context, keepFile = keep)
                                refreshStats()
                                onNotify(
                                    if (removed > 0) "Removed $removed temporary file(s)."
                                    else "No orphaned temporary files found."
                                )
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("clear_temp_session_files_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Clear Temporary Document Files")
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Files are overwritten and deleted on a best-effort basis; modern flash storage cannot guarantee physical erasure.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Saved PDF Unlock Manager
                item {
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SectionHeader(
                                icon = Icons.Rounded.Fingerprint,
                                title = "Saved PDF Unlock Manager",
                                subtitle = "${savedCredentials.size} protected PDF(s) with biometric quick unlock",
                                modifier = Modifier.weight(1f)
                            )
                            if (savedCredentials.isNotEmpty()) {
                                TextButton(
                                    onClick = { showClearAllDialog = true },
                                    modifier = Modifier.testTag("clear_all_credentials_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteForever,
                                        contentDescription = "Clear all",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Clear All", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        if (savedCredentials.isEmpty()) {
                            Text(
                                text = "No saved biometric unlocks yet. Open a password-protected PDF and turn on biometric quick unlock after entering the password.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                savedCredentials.forEach { entry ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = entry.displayLabel,
                                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "Last used ${dateFmt.format(Date(entry.lastUsedAtMs))} • ${if (entry.isHardwareBacked) "Hardware-backed" else "Keystore"}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            IconButton(
                                                onClick = { pendingRemoveItem = entry },
                                                modifier = Modifier.testTag("remove_credential_${entry.docKeyHash.take(8)}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = "Remove saved unlock for ${entry.displayLabel}",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            content()
        }
    }
}

@Composable
private fun SectionHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = Color(0xFF10B981),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(modifier = Modifier.weight(1f).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = Color(0xFF0EA5E9),
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
            colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF10B981))
        )
    }
}
