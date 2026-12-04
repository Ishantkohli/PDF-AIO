package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.PdfViewModel
import com.example.ui.theme.*

/**
 * Professional & Cool Support & Donate Screen for PDF (AIO).
 * Features animated pulsing elements, quick donation tiers (Coffee, Star, Patron),
 * direct UPI integration for India, and professional hidden-link PayPal checkout for International supporters.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SupportDonateScreen(
    viewModel: PdfViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current

    val activeThemeStyle by ThemeManager.currentTheme.collectAsStateWithLifecycle()
    val isLiquidTheme = activeThemeStyle == AppThemeStyle.LIQUID_GLASS || activeThemeStyle == AppThemeStyle.FROSTED_CRYSTAL
    val themeColorScheme = ThemeManager.getColorScheme(activeThemeStyle)
    val primaryColor = themeColorScheme.primary

    val upiId = "9220037676@fam"
    val paypalUrl = "https://www.paypal.com/ncp/payment/DBJ38T8ASDAXA"

    var showAmountDialog by remember { mutableStateOf(false) }
    var selectedAmount by remember { mutableStateOf("50") }
    var showPayPalConfirmDialog by remember { mutableStateOf(false) }

    // Infinite pulsing animation for cool glowing badge / icon
    val infiniteTransition = rememberInfiniteTransition(label = "support_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    // Helper to open browser URL securely
    val openBrowserUrl = { url: String ->
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText("Payment Link", url)
                clipboard?.setPrimaryClip(clip)
                Toast.makeText(context, "Link copied to clipboard!", Toast.LENGTH_LONG).show()
            } catch (ex: Exception) {
                Toast.makeText(context, url, Toast.LENGTH_LONG).show()
            }
        }
    }

    // Safe execution helper to launch UPI payment app or fallback to clipboard
    val launchUpiPayment = { amountStr: String ->
        val parsedVal = amountStr.toDoubleOrNull() ?: 50.0
        val finalAmt = if (parsedVal < 1.0) 1.0 else parsedVal
        val formattedAmt = String.format(java.util.Locale.US, "%.2f", finalAmt)

        try {
            val upiUri = Uri.parse("upi://pay?pa=$upiId&pn=Ishant%20Kohli&am=$formattedAmt&cu=INR&tn=${Uri.encode("Support PDF (AIO)")}")
            val intent = Intent(Intent.ACTION_VIEW, upiUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "Select Finance / Payment App")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
        } catch (e: Exception) {
            try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = ClipData.newPlainText("UPI ID", upiId)
                clipboard?.setPrimaryClip(clip)
                Toast.makeText(context, "UPI ID copied! Send ₹$formattedAmt to $upiId in any app.", Toast.LENGTH_LONG).show()
            } catch (ex: Exception) {
                Toast.makeText(context, "UPI ID: $upiId", Toast.LENGTH_LONG).show()
            }
        }
    }

    // UPI Amount Selection Dialog
    if (showAmountDialog) {
        AlertDialog(
            onDismissRequest = { showAmountDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Favorite,
                        contentDescription = null,
                        tint = primaryColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Select Support Tier", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("Choose a support tier or enter a custom amount:", fontSize = 13.sp, color = AdfTextSecondary)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            Triple("20", "☕ Coffee Supporter", "Quick support"),
                            Triple("50", "⭐ Star Patron", "Most popular"),
                            Triple("100", "⚡ Power Booster", "Keep updates rolling"),
                            Triple("500", "🏆 Lifetime Legend", "Ultimate project fuel")
                        ).forEach { (amt, title, subtitle) ->
                            val isSelected = selectedAmount == amt
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) primaryColor.copy(alpha = 0.25f) else Color(0x15FFFFFF),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) primaryColor else Color.White.copy(alpha = 0.2f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { selectedAmount = amt }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (isSelected) primaryColor else Color.White)
                                        Text(subtitle, fontSize = 10.sp, color = AdfTextSecondary)
                                    }
                                    Text("₹$amt", fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = if (isSelected) primaryColor else Color.White)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    OutlinedTextField(
                        value = selectedAmount,
                        onValueChange = { input ->
                            val filtered = input.filter { it.isDigit() }.take(6)
                            selectedAmount = filtered
                        },
                        label = { Text("Custom Amount (INR)") },
                        prefix = { Text("₹ ") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = primaryColor,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.4f),
                            focusedLabelColor = primaryColor,
                            unfocusedLabelColor = AdfTextSecondary,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_amount_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAmountDialog = false
                        val amtToUse = if (selectedAmount.isBlank()) "50" else selectedAmount
                        launchUpiPayment(amtToUse)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
                    modifier = Modifier.testTag("dialog_proceed_pay_button")
                ) {
                    Icon(Icons.Default.Bolt, contentDescription = null, tint = AdfMidnightBackground, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Proceed to Pay", fontWeight = FontWeight.ExtraBold, color = AdfMidnightBackground)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAmountDialog = false }) {
                    Text("Cancel", color = AdfTextSecondary)
                }
            },
            containerColor = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface
        )
    }

    // PayPal Confirmation Dialog
    if (showPayPalConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showPayPalConfirmDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Public,
                        contentDescription = null,
                        tint = AdfVibrantBlue,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Open Secure PayPal", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("You are about to open PayPal's secure checkout page in your browser to support PDF (AIO) internationally.", fontSize = 14.sp, color = Color.White)
                    Text("Would you like to proceed now?", fontSize = 12.sp, color = AdfTextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showPayPalConfirmDialog = false
                        openBrowserUrl(paypalUrl)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AdfVibrantBlue),
                    modifier = Modifier.testTag("paypal_confirm_button")
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Browser", fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPayPalConfirmDialog = false }) {
                    Text("Cancel", color = AdfTextSecondary)
                }
            },
            containerColor = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface
        )
    }

    Scaffold(
        containerColor = if (isLiquidTheme) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .scale(pulseScale)
                                .clip(RoundedCornerShape(10.dp))
                                .background(primaryColor.copy(alpha = 0.25f))
                                .border(1.dp, primaryColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.VolunteerActivism,
                                contentDescription = null,
                                tint = primaryColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Support & Donate",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Fuel 100% Free Open-Source Tools",
                                color = AdfTextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("support_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Hero Value Proposition Banner
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = primaryColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, primaryColor.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(primaryColor.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.WorkspacePremium, contentDescription = null, tint = primaryColor, modifier = Modifier.size(24.dp))
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Direct Developer Support", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text("Zero middlemen, zero ads. Every contribution goes directly into continuous offline updates & performance speedups.", color = AdfTextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }

            // Card 1: UPI Support (India)
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
                    border = CardDefaults.outlinedCardBorder().copy(
                        brush = if (isLiquidTheme) LiquidGlassBorderGradient else Brush.horizontalGradient(
                            listOf(primaryColor.copy(alpha = 0.6f), AdfVibrantBlue.copy(alpha = 0.5f))
                        )
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("support_donate_card")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = primaryColor.copy(alpha = 0.15f),
                            border = CardDefaults.outlinedCardBorder().copy(
                                brush = SolidColor(primaryColor.copy(alpha = 0.4f))
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.QrCodeScanner,
                                    contentDescription = null,
                                    tint = primaryColor,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "SCAN OR TAP TO DONATE (INDIA - UPI)",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = primaryColor
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // QR Code Image (clickable)
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            shadowElevation = 8.dp,
                            modifier = Modifier
                                .padding(8.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { showAmountDialog = true }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_support_qr),
                                    contentDescription = "Support UPI QR Code",
                                    modifier = Modifier
                                        .size(230.dp)
                                        .padding(12.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "If You Like the App Please Support it",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // UPI ID Card
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0x22FFFFFF),
                            border = CardDefaults.outlinedCardBorder().copy(
                                brush = SolidColor(primaryColor.copy(alpha = 0.5f))
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Column {
                                    Text(
                                        text = "UPI ID",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AdfTextSecondary
                                    )
                                    Text(
                                        text = upiId,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = primaryColor
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        try {
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            val clip = ClipData.newPlainText("UPI ID", upiId)
                                            clipboard?.setPrimaryClip(clip)
                                            Toast.makeText(context, "UPI ID copied: $upiId", Toast.LENGTH_SHORT).show()
                                        } catch (e: Exception) {
                                            Toast.makeText(context, "UPI ID: $upiId", Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(48.dp, 48.dp)
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(primaryColor.copy(alpha = 0.2f))
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy UPI ID",
                                        tint = primaryColor,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        // "Support Here" Action Button
                        Button(
                            onClick = {
                                showAmountDialog = true
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("support_here_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.VolunteerActivism,
                                contentDescription = null,
                                tint = AdfMidnightBackground,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Support Here (Choose Tier)",
                                color = AdfMidnightBackground,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 15.sp
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = "Supports Paytm, FamPay, PhonePe, Google Pay, BHIM, Amazon Pay, etc.",
                            fontSize = 11.sp,
                            color = AdfTextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // Card 2: International Support (PayPal - Professional Hidden Link Behind Button & Confirmation)
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = if (isLiquidTheme) GlassSurfaceDark else AdfObsidianSurface,
                    border = CardDefaults.outlinedCardBorder().copy(
                        brush = if (isLiquidTheme) LiquidGlassBorderGradient else Brush.horizontalGradient(
                            listOf(AdfVibrantBlue.copy(alpha = 0.6f), primaryColor.copy(alpha = 0.5f))
                        )
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paypal_support_card")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AdfVibrantBlue.copy(alpha = 0.15f),
                            border = CardDefaults.outlinedCardBorder().copy(
                                brush = SolidColor(AdfVibrantBlue.copy(alpha = 0.4f))
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Public,
                                    contentDescription = null,
                                    tint = AdfVibrantBlue,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "INTERNATIONAL SUPPORT (GLOBAL)",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = AdfVibrantBlue
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = "Outside of India? No worries you can still support my project.",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = "Secure international checkout via PayPal or credit card (No account required)",
                            color = AdfTextSecondary,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        // Professional Button to trigger Secure PayPal Confirmation Dialog
                        Button(
                            onClick = {
                                showPayPalConfirmDialog = true
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AdfVibrantBlue),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("paypal_open_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.OpenInBrowser,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Proceed to PayPal Checkout",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 15.sp
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        TextButton(
                            onClick = {
                                try {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clip = ClipData.newPlainText("PayPal Link", paypalUrl)
                                    clipboard?.setPrimaryClip(clip)
                                    Toast.makeText(context, "PayPal payment link copied to clipboard!", Toast.LENGTH_SHORT).show()
                                } catch (e: Exception) {
                                    Toast.makeText(context, "PayPal link copied", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = AdfTextSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Copy PayPal Link Instead",
                                fontSize = 11.sp,
                                color = AdfTextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}
