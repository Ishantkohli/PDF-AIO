package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*

/**
 * Confirmation dialog for permanently deleting a library or device storage document.
 */
@Composable
fun DeleteDocumentConfirmDialog(
    title: String,
    isDeviceStorageFile: Boolean,
    isSample: Boolean,
    isDeleting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        containerColor = AcrobatDarkSurfaceElevated,
        shape = RoundedCornerShape(18.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(AdfCoral.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = AdfCoral,
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        title = {
            Text(
                text = "Delete Document?",
                color = AdfTextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AcrobatDarkSurface,
                    border = BorderStroke(1.dp, AcrobatDarkBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = title,
                        color = AdfTextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
                Text(
                    text = when {
                        isSample -> "This sample document will be removed from your library."
                        isDeviceStorageFile -> "This will permanently delete the file from your device storage. This action cannot be undone."
                        else -> "This will remove the document and its saved annotations permanently. This action cannot be undone."
                    },
                    color = AdfTextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isDeleting,
                colors = ButtonDefaults.buttonColors(
                    containerColor = AdfCoral,
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_delete_doc_button")
            ) {
                if (isDeleting) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text("Delete", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isDeleting,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cancel_delete_doc_button")
            ) {
                Text("Cancel", color = AdfTextSecondary)
            }
        }
    )
}

/**
 * Dialog to encrypt any PDF document with a real AES-256 password using PdfSecurityEngine.
 */
@Composable
fun SetDocumentPasswordDialog(
    title: String,
    canReplaceOriginal: Boolean,
    isEncrypting: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (password: String, allowPrinting: Boolean, allowCopying: Boolean, replaceOriginal: Boolean) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }
    var allowPrinting by remember { mutableStateOf(true) }
    var allowCopying by remember { mutableStateOf(false) }
    var replaceOriginal by remember { mutableStateOf(false) }

    val passwordsMatch = password == confirmPassword
    val hasMinLength = password.length >= 4
    val canSubmit = !isEncrypting && hasMinLength && passwordsMatch && confirmPassword.isNotEmpty()

    val (strengthLabel, strengthColor) = remember(password) {
        when {
            password.isEmpty() -> "" to Color.Transparent
            password.length < 4 -> "Too short (min 4 chars)" to Color(0xFFF87171)
            password.length < 8 -> "Moderate" to Color(0xFFFBBF24)
            password.any { it.isDigit() } && password.any { it.isUpperCase() } -> "Strong (AES-256)" to Color(0xFF10B981)
            else -> "Good (AES-256)" to Color(0xFF38BDF8)
        }
    }

    val submit = {
        if (canSubmit) {
            onConfirm(password, allowPrinting, allowCopying, replaceOriginal && canReplaceOriginal)
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isEncrypting) onDismiss() },
        containerColor = AcrobatDarkSurfaceElevated,
        shape = RoundedCornerShape(18.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF10B981).copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = Color(0xFF10B981),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Set PDF Password",
                        color = AdfTextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                    Text(
                        text = title,
                        color = AdfTextSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!errorMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFFEF4444).copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = Color(0xFFF87171),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = errorMessage,
                                color = Color(0xFFFCA5A5),
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    enabled = !isEncrypting,
                    label = { Text("Document Password") },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                                tint = AdfTextSecondary
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = AdfTextPrimary,
                        unfocusedTextColor = AdfTextPrimary,
                        focusedBorderColor = Color(0xFF10B981),
                        unfocusedBorderColor = AcrobatDarkBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("doc_password_input")
                )

                if (strengthLabel.isNotEmpty()) {
                    Text(
                        text = strengthLabel,
                        color = strengthColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    singleLine = true,
                    enabled = !isEncrypting,
                    label = { Text("Confirm Password") },
                    isError = confirmPassword.isNotEmpty() && !passwordsMatch,
                    visualTransformation = if (showConfirmPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = {
                        IconButton(onClick = { showConfirmPassword = !showConfirmPassword }) {
                            Icon(
                                imageVector = if (showConfirmPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showConfirmPassword) "Hide confirm password" else "Show confirm password",
                                tint = AdfTextSecondary
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = AdfTextPrimary,
                        unfocusedTextColor = AdfTextPrimary,
                        focusedBorderColor = Color(0xFF10B981),
                        unfocusedBorderColor = AcrobatDarkBorder
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("doc_password_confirm_input")
                )

                if (confirmPassword.isNotEmpty() && !passwordsMatch) {
                    Text(
                        text = "Passwords do not match.",
                        color = Color(0xFFF87171),
                        fontSize = 11.sp
                    )
                }

                HorizontalDivider(color = AcrobatDarkBorder)

                PasswordToggleRow(
                    title = "Allow Printing",
                    subtitle = "Permit printing after unlocking",
                    checked = allowPrinting,
                    enabled = !isEncrypting,
                    onCheckedChange = { allowPrinting = it }
                )

                PasswordToggleRow(
                    title = "Allow Copying Text",
                    subtitle = "Permit text selection and copy",
                    checked = allowCopying,
                    enabled = !isEncrypting,
                    onCheckedChange = { allowCopying = it }
                )

                if (canReplaceOriginal) {
                    PasswordToggleRow(
                        title = "Replace Original File",
                        subtitle = if (replaceOriginal) "Overwrites original PDF with encrypted file" else "Off: saves a new *_protected.pdf copy",
                        checked = replaceOriginal,
                        enabled = !isEncrypting,
                        onCheckedChange = { replaceOriginal = it }
                    )
                } else {
                    Text(
                        text = "Saves a new AES-256 encrypted *_protected.pdf copy to your library.",
                        color = AdfTextMuted,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = submit,
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF10B981),
                    contentColor = Color(0xFF042F2E)
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_set_password_button")
            ) {
                if (isEncrypting) {
                    CircularProgressIndicator(
                        color = Color(0xFF042F2E),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Encrypting...", fontWeight = FontWeight.Bold)
                } else {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Lock PDF", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isEncrypting,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cancel_set_password_button")
            ) {
                Text("Cancel", color = AdfTextSecondary)
            }
        }
    )
}

@Composable
private fun PasswordToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title,
                color = AdfTextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                color = AdfTextMuted,
                fontSize = 10.5.sp,
                lineHeight = 14.sp
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Color(0xFF10B981)
            )
        )
    }
}
