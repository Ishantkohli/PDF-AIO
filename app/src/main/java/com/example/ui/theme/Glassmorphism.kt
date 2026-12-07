package com.example.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ==========================================
// Liquid Glass Aesthetic System Design Tokens
// ==========================================

// Translucent Frosted Glass Base Layers
val GlassSurfaceDark = Color(0x2E0D162B) // 18% translucent glass
val GlassSurfaceElevated = Color(0x4A131F3B) // 29% translucent glass
val GlassSurfaceLight = Color(0x1F203050) // 12% translucent white-blue sheen

// Specular Glass Border Highlights
val SpecularHighlightTop = Color(0x80FFFFFF) // Top specular reflection shine
val SpecularHighlightBottom = Color(0x2200E5FF) // Subtle cyan bottom glow

val LiquidGlassBorderGradient = Brush.linearGradient(
    colors = listOf(
        Color(0x80FFFFFF), // Top specular highlight
        Color(0x3800E5FF), // Cyan transition
        Color(0x228B5CF6), // Violet transition
        Color(0x10000000)  // Subtle bottom
    ),
    start = Offset(0f, 0f),
    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
)

val LiquidGlassActiveBorder = Brush.linearGradient(
    colors = listOf(
        Color(0xFF00E5FF),
        Color(0xFF38BDF8),
        Color(0xFF818CF8)
    )
)

private val DeepLiquidAbyss = Color(0xFF050814)
private val Orb1Colors = listOf(Color(0x3600E5FF), Color(0x160284C7), Color(0x00050814))
private val Orb2Colors = listOf(Color(0x2C818CF8), Color(0x146366F1), Color(0x00050814))
private val Orb3Colors = listOf(Color(0x20EC4899), Color(0x0C3B82F6), Color(0x00050814))

/**
 * Hardware-Cached Ambient Liquid Mesh Background.
 * Uses drawWithCache so radial gradient shaders are allocated once per size change,
 * eliminating per-frame GPU shader rebuilds and recomposition jank during scrolling.
 */
@Composable
fun LiquidGlassBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DeepLiquidAbyss)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clearAndSetSemantics {}
                .drawWithCache {
                    val width = size.width
                    val height = size.height

                    val orb1Center = Offset(width * 0.25f, height * 0.20f)
                    val orb1Radius = (width * 0.55f).coerceAtLeast(1f)
                    val orb1Brush = Brush.radialGradient(
                        colors = Orb1Colors,
                        center = orb1Center,
                        radius = orb1Radius
                    )

                    val orb2Center = Offset(width * 0.76f, height * 0.54f)
                    val orb2Radius = (width * 0.62f).coerceAtLeast(1f)
                    val orb2Brush = Brush.radialGradient(
                        colors = Orb2Colors,
                        center = orb2Center,
                        radius = orb2Radius
                    )

                    val orb3Center = Offset(width * 0.22f, height * 0.85f)
                    val orb3Radius = (width * 0.48f).coerceAtLeast(1f)
                    val orb3Brush = Brush.radialGradient(
                        colors = Orb3Colors,
                        center = orb3Center,
                        radius = orb3Radius
                    )

                    onDrawBehind {
                        drawCircle(brush = orb1Brush, center = orb1Center, radius = orb1Radius)
                        drawCircle(brush = orb2Brush, center = orb2Center, radius = orb2Radius)
                        drawCircle(brush = orb3Brush, center = orb3Center, radius = orb3Radius)
                    }
                }
        )

        // Overlay Content
        content()
    }
}

/**
 * Reusable Liquid Glass Container Card with glossy highlight border
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = RoundedCornerShape(18.dp),
    backgroundColor: Color = GlassSurfaceDark,
    borderBrush: Brush = LiquidGlassBorderGradient,
    borderWidth: Dp = 1.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val cardModifier = if (onClick != null) {
        modifier.clickable(onClick = onClick)
    } else {
        modifier
    }
    val borderStroke = remember(borderBrush, borderWidth) {
        BorderStroke(width = borderWidth, brush = borderBrush)
    }

    Card(
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = backgroundColor),
        border = borderStroke,
        modifier = cardModifier
    ) {
        Column {
            content()
        }
    }
}

/**
 * Reusable Liquid Glass Surface
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    backgroundColor: Color = GlassSurfaceDark,
    borderBrush: Brush = LiquidGlassBorderGradient,
    borderWidth: Dp = 1.dp,
    content: @Composable () -> Unit
) {
    val borderStroke = remember(borderBrush, borderWidth) {
        BorderStroke(width = borderWidth, brush = borderBrush)
    }

    Surface(
        shape = shape,
        color = backgroundColor,
        border = borderStroke,
        modifier = modifier
    ) {
        content()
    }
}
