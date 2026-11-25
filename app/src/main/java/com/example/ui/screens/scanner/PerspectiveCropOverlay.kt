package com.example.ui.screens.scanner

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.scan.DocumentEdgeDetector
import com.example.ui.theme.AdfCoral
import com.example.ui.theme.AdfElectricCyan
import kotlin.math.hypot

/**
 * Interactive 4-Corner Perspective Crop Editor Overlay.
 * Strictly maps corner handles inside the exact `ContentScale.Fit` image display bounds
 * so the visual cyan quad and final exported bitmap crop match 1:1 with zero letterbox drift,
 * while enforcing non-crossing convex quad constraints during dragging.
 */
@Composable
fun PerspectiveCropOverlay(
    initialQuad: DocumentEdgeDetector.NormalizedQuad?,
    imageAspectRatio: Float? = null,
    onApplyQuadCrop: (DocumentEdgeDetector.NormalizedQuad) -> Unit,
    modifier: Modifier = Modifier
) {
    var tl by remember(initialQuad) { mutableStateOf(initialQuad?.topLeft ?: PointF(0.06f, 0.06f)) }
    var tr by remember(initialQuad) { mutableStateOf(initialQuad?.topRight ?: PointF(0.94f, 0.06f)) }
    var br by remember(initialQuad) { mutableStateOf(initialQuad?.bottomRight ?: PointF(0.94f, 0.94f)) }
    var bl by remember(initialQuad) { mutableStateOf(initialQuad?.bottomLeft ?: PointF(0.06f, 0.94f)) }

    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
    var activeCornerIdx by remember { mutableIntStateOf(-1) }
    val haptic = LocalHapticFeedback.current
    val activeCornerLabel = when (activeCornerIdx) {
        0 -> "Dragging top-left corner"
        1 -> "Dragging top-right corner"
        2 -> "Dragging bottom-right corner"
        3 -> "Dragging bottom-left corner"
        else -> "4 corner handles ready"
    }

    val fittedRect = remember(boxSize, imageAspectRatio) {
        computeFittedImageRect(
            containerW = boxSize.width.toFloat().coerceAtLeast(1f),
            containerH = boxSize.height.toFloat().coerceAtLeast(1f),
            imageAspectRatio = imageAspectRatio
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(fittedRect) {
                detectDragGestures(
                    onDragStart = { startOffset ->
                        val pts = listOf(
                            Offset(fittedRect.left + tl.x * fittedRect.width, fittedRect.top + tl.y * fittedRect.height),
                            Offset(fittedRect.left + tr.x * fittedRect.width, fittedRect.top + tr.y * fittedRect.height),
                            Offset(fittedRect.left + br.x * fittedRect.width, fittedRect.top + br.y * fittedRect.height),
                            Offset(fittedRect.left + bl.x * fittedRect.width, fittedRect.top + bl.y * fittedRect.height)
                        )
                        val nearest = pts.withIndex().minByOrNull { (_, p) ->
                            hypot(p.x - startOffset.x, p.y - startOffset.y)
                        }
                        val pickedIdx = if (nearest != null && hypot(
                                nearest.value.x - startOffset.x,
                                nearest.value.y - startOffset.y
                            ) <= 125f
                        ) nearest.index else -1
                        if (pickedIdx != -1) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        activeCornerIdx = pickedIdx
                    },
                    onDragEnd = { activeCornerIdx = -1 },
                    onDragCancel = { activeCornerIdx = -1 },
                    onDrag = { change, dragAmount ->
                        if (activeCornerIdx in 0..3) {
                            change.consume()
                            val rw = fittedRect.width.coerceAtLeast(1f)
                            val rh = fittedRect.height.coerceAtLeast(1f)
                            val dx = dragAmount.x / rw
                            val dy = dragAmount.y / rh

                            val nextTl = if (activeCornerIdx == 0) PointF((tl.x + dx).coerceIn(0f, 0.90f), (tl.y + dy).coerceIn(0f, 0.90f)) else tl
                            val nextTr = if (activeCornerIdx == 1) PointF((tr.x + dx).coerceIn(0.10f, 1f), (tr.y + dy).coerceIn(0f, 0.90f)) else tr
                            val nextBr = if (activeCornerIdx == 2) PointF((br.x + dx).coerceIn(0.10f, 1f), (br.y + dy).coerceIn(0.10f, 1f)) else br
                            val nextBl = if (activeCornerIdx == 3) PointF((bl.x + dx).coerceIn(0f, 0.90f), (bl.y + dy).coerceIn(0.10f, 1f)) else bl

                            val candidate = DocumentEdgeDetector.NormalizedQuad(nextTl, nextTr, nextBr, nextBl)
                            if (DocumentEdgeDetector.isValidConvexQuad(candidate) &&
                                nextTl.x < minOf(nextTr.x, nextBr.x) - 0.08f &&
                                nextBl.x < minOf(nextTr.x, nextBr.x) - 0.08f &&
                                nextTl.y < minOf(nextBl.y, nextBr.y) - 0.08f &&
                                nextTr.y < minOf(nextBl.y, nextBr.y) - 0.08f
                            ) {
                                tl = nextTl
                                tr = nextTr
                                br = nextBr
                                bl = nextBl
                            }
                        }
                    }
                )
            }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = "Interactive 4-corner perspective crop guide. Drag corner handles to adjust document bounds or tap Apply Perspective Crop."
                    stateDescription = activeCornerLabel
                }
                .testTag("scanner_perspective_crop_canvas")
        ) {
            val rect = computeFittedImageRect(size.width, size.height, imageAspectRatio)
            val pTl = Offset(rect.left + tl.x * rect.width, rect.top + tl.y * rect.height)
            val pTr = Offset(rect.left + tr.x * rect.width, rect.top + tr.y * rect.height)
            val pBr = Offset(rect.left + br.x * rect.width, rect.top + br.y * rect.height)
            val pBl = Offset(rect.left + bl.x * rect.width, rect.top + bl.y * rect.height)

            val path = Path().apply {
                moveTo(pTl.x, pTl.y)
                lineTo(pTr.x, pTr.y)
                lineTo(pBr.x, pBr.y)
                lineTo(pBl.x, pBl.y)
                close()
            }
            drawPath(path, color = AdfElectricCyan.copy(alpha = 0.14f))
            drawPath(
                path = path,
                color = Color(0xB3070A10),
                style = Stroke(width = 8f)
            )
            drawPath(
                path = path,
                color = AdfElectricCyan,
                style = Stroke(
                    width = 5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
                )
            )

            listOf(pTl, pTr, pBr, pBl).forEachIndexed { idx, pt ->
                val isSelected = idx == activeCornerIdx
                if (isSelected) {
                    drawCircle(
                        color = AdfElectricCyan.copy(alpha = 0.32f),
                        radius = 44f,
                        center = pt,
                        style = Stroke(width = 3f)
                    )
                }
                drawCircle(Color(0xCC070A10), radius = if (isSelected) 28f else 22f, center = pt)
                drawCircle(Color.White, radius = if (isSelected) 24f else 18f, center = pt)
                drawCircle(if (isSelected) AdfElectricCyan else AdfCoral, radius = if (isSelected) 17f else 13f, center = pt)
            }
        }

        Button(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onApplyQuadCrop(DocumentEdgeDetector.NormalizedQuad(tl, tr, br, bl))
            },
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0A1020), contentColor = Color.White),
            border = androidx.compose.foundation.BorderStroke(1.5.dp, AdfElectricCyan),
            shape = RoundedCornerShape(18.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
                .heightIn(min = 48.dp)
                .testTag("scanner_apply_crop_button")
        ) {
            Icon(Icons.Default.Crop, contentDescription = null, tint = AdfElectricCyan, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Apply Perspective Crop", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

internal fun computeFittedImageRect(
    containerW: Float,
    containerH: Float,
    imageAspectRatio: Float?
): Rect {
    if (imageAspectRatio == null || imageAspectRatio <= 0f || containerW <= 1f || containerH <= 1f) {
        return Rect(0f, 0f, containerW, containerH)
    }
    val boxRatio = containerW / containerH
    return if (imageAspectRatio > boxRatio) {
        val drawH = containerW / imageAspectRatio
        val top = (containerH - drawH) * 0.5f
        Rect(0f, top, containerW, top + drawH)
    } else {
        val drawW = containerH * imageAspectRatio
        val left = (containerW - drawW) * 0.5f
        Rect(left, 0f, left + drawW, containerH)
    }
}
