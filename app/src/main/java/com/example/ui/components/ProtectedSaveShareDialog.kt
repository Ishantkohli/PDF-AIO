package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

enum class ProtectedSaveShareAction {
    SAVE_KEEP_EXISTING_PROTECTION,
    SAVE_AS_NEW_PROTECTED,
    EXPORT_UNPROTECTED_COPY,
    SHARE_ORIGINAL_ENCRYPTED
}

/**
 * Explicit protection-preserving Save / Share dialog shown whenever saving or sharing
 * an unlocked password-protected PDF. Never silently strips encryption.
 */
@Composable
fun ProtectedSaveShareDialog(
    fileName: String,
    permissionBadges: List<String>,
    onSelectAction: (ProtectedSaveShareAction) -> Unit,
    onDismiss: () -> Unit
) {
    var confirmUnprotectedExport by remember { mutableStateOf(false) }

    if (confirmUnprotectedExport) {
        AlertDialog(
            onDismissRequest = { confirmUnprotectedExport = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = "Warning",
                    tint = Color(0xFFF59E0B)
                )
            },
            title = { Text("Export Unprotected Copy?") },
            text = {
                Text(
                    "The exported copy will have no password protection and anyone with the file can open it. Your original encrypted PDF stays locked and unchanged."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmUnprotectedExport = false
                        onSelectAction(ProtectedSaveShareAction.EXPORT_UNPROTECTED_COPY)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_unprotected_export_button")
                ) {
                    Text("Export Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnprotectedExport = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 460.dp)
                .testTag("protected_save_share_dialog"),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.3f)),
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Save or Share Protected PDF",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (permissionBadges.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        permissionBadges.take(4).forEach { badge ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFF59E0B).copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFF59E0B),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                OptionCard(
                    icon = Icons.Rounded.Lock,
                    accent = Color(0xFF10B981),
                    title = "Save with Existing Protection",
                    subtitle = "Default • Re-encrypts edits with the same password & permissions",
                    testTag = "protected_action_save_existing",
                    onClick = { onSelectAction(ProtectedSaveShareAction.SAVE_KEEP_EXISTING_PROTECTION) }
                )

                OptionCard(
                    icon = Icons.Rounded.EnhancedEncryption,
                    accent = Color(0xFF0EA5E9),
                    title = "Save as New Password-Protected PDF",
                    subtitle = "Create a separate AES-256 copy with a new password",
                    testTag = "protected_action_save_new_encrypted",
                    onClick = { onSelectAction(ProtectedSaveShareAction.SAVE_AS_NEW_PROTECTED) }
                )

                OptionCard(
                    icon = Icons.Rounded.Share,
                    accent = Color(0xFF8B5CF6),
                    title = "Share Original Encrypted PDF",
                    subtitle = "Fastest • Sends original untouched encrypted bytes",
                    testTag = "protected_action_share_original",
                    onClick = { onSelectAction(ProtectedSaveShareAction.SHARE_ORIGINAL_ENCRYPTED) }
                )

                OptionCard(
                    icon = Icons.Rounded.LockOpen,
                    accent = Color(0xFFF59E0B),
                    title = "Export Unprotected Copy",
                    subtitle = "Requires confirmation • Removes password on copy only",
                    testTag = "protected_action_export_unprotected",
                    onClick = { confirmUnprotectedExport = true }
                )

                Spacer(Modifier.height(2.dp))
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun OptionCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accent,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
