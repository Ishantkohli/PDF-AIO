package com.example.ui.components

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.fps.DisplayRefreshRateManager
import com.example.data.fps.FpsMonitor
import com.example.data.fps.JankMetricsTracker
import com.example.ui.theme.AcrobatTextMuted
import com.example.ui.theme.AcrobatTextPrimary
import com.example.ui.theme.AcrobatTextSecondary
import java.util.Locale

private val HudBorderStroke = BorderStroke(1.dp, Color(0xFF00E5FF))
private val ActiveTierBorderStroke = BorderStroke(1.dp, Color(0xFF00E5FF))
private val TelemetryBorderStroke = BorderStroke(1.dp, Color(0xFF1E293B))

/**
 * Dialog to view and configure Display Refresh Rate (Auto 30/60 FPS hard lock,
 * explicit 60 FPS lock, or explicit 30 FPS lock), inspect live Choreographer FPS +
 * Jetpack JankStats metrics, and toggle the FPS HUD.
 */
@Composable
fun RefreshRateDialog(
    showFpsHud: Boolean,
    onToggleFpsHud: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val currentRate by DisplayRefreshRateManager.currentRefreshRate.collectAsStateWithLifecycle()
    val preferredRate by DisplayRefreshRateManager.preferredTargetFps.collectAsStateWithLifecycle()
    val recommendedFps by DisplayRefreshRateManager.recommendedFps.collectAsStateWithLifecycle()
    val recommendationReason by DisplayRefreshRateManager.recommendationReason.collectAsStateWithLifecycle()
    val maxRate by DisplayRefreshRateManager.maxHardwareFps.collectAsStateWithLifecycle()
    val liveFps by FpsMonitor.fps.collectAsStateWithLifecycle()
    val jankCount by JankMetricsTracker.jankCount.collectAsStateWithLifecycle()
    val lastFrameMs by JankMetricsTracker.lastFrameDurationMs.collectAsStateWithLifecycle()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF00E5FF).copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "FPS Hard Lock (30 / 60)",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Panel up to ${maxRate}Hz • Locked for zero-lag scroll",
                        color = Color(0xFF38BDF8),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                // Live Telemetry Banner
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF0F172A),
                    border = TelemetryBorderStroke
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("Active Lock", color = AcrobatTextSecondary, fontSize = 11.sp)
                                Text(
                                    text = if (preferredRate == null) {
                                        "AUTO • $currentRate FPS"
                                    } else {
                                        "LOCKED $currentRate FPS"
                                    },
                                    color = Color(0xFF10B981),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text("Measured FPS", color = AcrobatTextSecondary, fontSize = 11.sp)
                                Text(
                                    text = "$liveFps FPS",
                                    color = Color(0xFF38BDF8),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                        HorizontalDivider(color = Color(0xFF1E293B))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = String.format(Locale.US, "Frame Time: %.1f ms", lastFrameMs),
                                color = AcrobatTextMuted,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                text = "Jank Events: $jankCount",
                                color = if (jankCount == 0) Color(0xFF10B981) else Color(0xFFFBBF24),
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                Text(
                    text = "Select FPS Lock Policy:",
                    style = MaterialTheme.typography.labelMedium,
                    color = AcrobatTextSecondary
                )

                val autoSelected = preferredRate == null
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (autoSelected) Color(0xFF0284C7).copy(alpha = 0.25f) else Color(0xFF1E293B),
                    border = if (autoSelected) ActiveTierBorderStroke else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .testTag("fps_option_auto")
                        .clickable {
                            if (activity != null) {
                                DisplayRefreshRateManager.setAutoOptimalRefreshRate(activity)
                            } else {
                                DisplayRefreshRateManager.setPreferredRefreshRate(null)
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = Color(0xFF00E5FF),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Auto — Best for Phone ($recommendedFps FPS)",
                                    color = if (autoSelected) Color.White else AcrobatTextPrimary,
                                    fontWeight = if (autoSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = recommendationReason,
                                    color = Color(0xFF10B981),
                                    fontSize = 10.sp
                                )
                            }
                        }
                        if (autoSelected) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Active",
                                tint = Color(0xFF00E5FF),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Explicit Hard-Locked 60 / 30 FPS Tiers
                listOf(
                    Triple(
                        DisplayRefreshRateManager.FPS_60,
                        "60 FPS (Hard Lock — Smooth)",
                        "Silky smooth scrolling on mid-range & flagship phones"
                    ),
                    Triple(
                        DisplayRefreshRateManager.FPS_30,
                        "30 FPS (Hard Lock — Low-Lag & Battery)",
                        "Consistent pacing, lower heat & best stability on older phones"
                    )
                ).forEach { (fpsTier, label, subtitle) ->
                    val isSelected = preferredRate == fpsTier

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) Color(0xFF0284C7).copy(alpha = 0.25f) else Color(0xFF1E293B),
                        border = if (isSelected) ActiveTierBorderStroke else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("fps_option_$fpsTier")
                            .clickable {
                                if (activity != null) {
                                    DisplayRefreshRateManager.setTargetRefreshRate(activity, fpsTier)
                                } else {
                                    DisplayRefreshRateManager.setPreferredRefreshRate(fpsTier)
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = if (isSelected) Color(0xFF00E5FF) else AcrobatTextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = label,
                                        color = if (isSelected) Color.White else AcrobatTextPrimary,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 13.sp
                                    )
                                    Text(
                                        text = subtitle,
                                        color = if (isSelected) Color(0xFF10B981) else AcrobatTextMuted,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Active",
                                    tint = Color(0xFF00E5FF),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = Color(0xFF1E293B))

                // Toggle On-Screen FPS HUD
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Show Real-Time FPS HUD", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("Live framerate & jank telemetry", color = AcrobatTextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = showFpsHud,
                        onCheckedChange = onToggleFpsHud,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = Color(0xFF0284C7)
                        )
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                modifier = Modifier.testTag("fps_dialog_done_button")
            ) {
                Text("Done")
            }
        },
        containerColor = Color(0xFF0A0E17),
        shape = RoundedCornerShape(16.dp)
    )
}

/**
 * Floating On-Screen Real-Time FPS Telemetry HUD
 */
@Composable
fun RealTimeFpsHud(
    modifier: Modifier = Modifier
) {
    val fps by FpsMonitor.fps.collectAsStateWithLifecycle()
    val refreshRate by DisplayRefreshRateManager.currentRefreshRate.collectAsStateWithLifecycle()
    val preferredRate by DisplayRefreshRateManager.preferredTargetFps.collectAsStateWithLifecycle()

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF080C14).copy(alpha = 0.92f),
        border = HudBorderStroke,
        shadowElevation = 8.dp,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF10B981))
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (preferredRate == null) "$fps FPS • AUTO $refreshRate" else "$fps FPS • LOCK $refreshRate",
                color = Color(0xFF38BDF8),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
