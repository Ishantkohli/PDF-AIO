package com.example.ui.screens.scanner

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Size
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.scan.DocumentEdgeDetector
import com.example.ui.theme.*
import java.io.File
import java.util.concurrent.Executors

/**
 * In-App Dedicated CameraX Live Viewfinder + Real-Time Edge Quad Detection & Auto-Capture.
 * Never launches the device OEM camera app; runs 100% locally on-device with zero AI/ML.
 */
@Composable
fun CameraXDocumentCaptureView(
    hasCameraPermission: Boolean,
    isFlashOn: Boolean,
    isAutoCaptureEnabled: Boolean,
    isLiquidTheme: Boolean,
    scannedCount: Int,
    onRequestPermission: () -> Unit,
    onToggleAutoCapture: () -> Unit,
    onPickPhotos: () -> Unit,
    onReviewPages: () -> Unit,
    onDemoContract: () -> Unit,
    onDemoInvoice: () -> Unit,
    onImageCaptured: (Uri, DocumentEdgeDetector.NormalizedQuad?) -> Unit,
    createTempCaptureFile: () -> File,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current

    var cameraProviderError by remember { mutableStateOf<String?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var imageCaptureUseCase by remember { mutableStateOf<ImageCapture?>(null) }
    var isCapturingNow by remember { mutableStateOf(false) }
    var previewContainerSize by remember { mutableStateOf(IntSize(1, 1)) }
    var lastAnalysisSize by remember { mutableStateOf(IntSize(1, 1)) }

    val stabilityTracker = remember { DocumentEdgeDetector.QuadStabilityTracker() }
    var quadState by remember {
        mutableStateOf(
            DocumentEdgeDetector.StabilityUpdate(
                smoothedQuad = null,
                isStable = false,
                stableFrameCount = 0,
                shouldAutoCapture = false,
                hintText = "Align document inside frame"
            )
        )
    }

    var isAudioCueEnabled by remember { mutableStateOf(true) }
    var wasStableLocked by remember { mutableStateOf(false) }
    val audioCuePlayer = remember { ScannerAudioCuePlayer() }
    val latestAutoCapture by rememberUpdatedState(isAutoCaptureEnabled)
    val latestOnImageCaptured by rememberUpdatedState(onImageCaptured)
    val polyPath = remember { Path() }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose {
            try {
                boundCamera?.cameraControl?.enableTorch(false)
            } catch (_: Exception) {}
            audioCuePlayer.release()
            analysisExecutor.shutdown()
        }
    }

    // Emit crisp haptic + optional audio alignment cue strictly when edge stability transitions to locked
    LaunchedEffect(quadState.isStable, isAudioCueEnabled) {
        if (ScannerAlignmentCueCoordinator.shouldTriggerLockCue(wasStableLocked, quadState.isStable)) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            if (isAudioCueEnabled) {
                audioCuePlayer.playLockChime()
            }
        }
        wasStableLocked = quadState.isStable
    }

    LaunchedEffect(boundCamera, isFlashOn) {
        try {
            boundCamera?.cameraControl?.enableTorch(isFlashOn)
        } catch (_: Exception) {}
    }

    fun triggerCapture(quadHint: DocumentEdgeDetector.NormalizedQuad?) {
        val capture = imageCaptureUseCase
        if (capture == null) {
            Toast.makeText(context, "Camera initializing — or import from Gallery", Toast.LENGTH_SHORT).show()
            return
        }
        if (isCapturingNow) return
        isCapturingNow = true

        val outFile = createTempCaptureFile()
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outFile).build()
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val previewSnapshot = previewContainerSize
        val analysisSnapshot = lastAnalysisSize
        capture.takePicture(
            outputOptions,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturingNow = false
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    stabilityTracker.reset()
                    if (quadHint == null) {
                        latestOnImageCaptured(Uri.fromFile(outFile), null)
                    } else if (!analysisExecutor.isShutdown) {
                        // Decode EXIF/bounds off the Main thread to keep shutter response instant
                        analysisExecutor.execute {
                            val photoBounds = readCapturedImageBounds(outFile, analysisSnapshot)
                            val resolvedPhotoQuad = DocumentEdgeDetector.mapPreviewQuadToSensorPhoto(
                                previewQuad = quadHint,
                                photoWidth = photoBounds.width,
                                photoHeight = photoBounds.height,
                                previewWidth = previewSnapshot.width,
                                previewHeight = previewSnapshot.height,
                                zoomRatio = 1f
                            )
                            mainExecutor.execute {
                                latestOnImageCaptured(Uri.fromFile(outFile), resolvedPhotoQuad)
                            }
                        }
                    } else {
                        val photoBounds = readCapturedImageBounds(outFile, analysisSnapshot)
                        val resolvedPhotoQuad = DocumentEdgeDetector.mapPreviewQuadToSensorPhoto(
                            previewQuad = quadHint,
                            photoWidth = photoBounds.width,
                            photoHeight = photoBounds.height,
                            previewWidth = previewSnapshot.width,
                            previewHeight = previewSnapshot.height,
                            zoomRatio = 1f
                        )
                        latestOnImageCaptured(Uri.fromFile(outFile), resolvedPhotoQuad)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturingNow = false
                    outFile.delete()
                    Toast.makeText(context, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    // Trigger automatic shutter when edge quad locks cleanly
    LaunchedEffect(quadState.shouldAutoCapture, isAutoCaptureEnabled) {
        if (isAutoCaptureEnabled && quadState.shouldAutoCapture && !isCapturingNow) {
            val previewMapped = quadState.smoothedQuad?.let {
                DocumentEdgeDetector.mapAnalysisQuadToPreview(
                    quad = it,
                    analysisWidth = lastAnalysisSize.width,
                    analysisHeight = lastAnalysisSize.height,
                    previewWidth = previewContainerSize.width,
                    previewHeight = previewContainerSize.height
                )
            }
            triggerCapture(previewMapped)
        }
    }

    val hasDetectedQuad = quadState.smoothedQuad != null && hasCameraPermission && cameraProviderError == null
    val pulseAlpha = if (hasDetectedQuad) {
        val pulseTransition = rememberInfiniteTransition(label = "reticlePulse")
        pulseTransition.animateFloat(
            initialValue = 0.62f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
            label = "pulseAlpha"
        ).value
    } else {
        1.0f
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top Guidance, Audio Cue & Auto-Capture Mode Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val guidanceStatusText = if (hasCameraPermission && cameraProviderError == null) {
                quadState.hintText
            } else {
                "Auto edge detection ready"
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (isLiquidTheme) Color(0xD90A1020) else Color(0xEB0D121F),
                border = CardDefaults.outlinedCardBorder().copy(
                    brush = Brush.horizontalGradient(
                        listOf(
                            if (quadState.isStable) AdfEmerald else AdfElectricCyan.copy(alpha = 0.75f),
                            AdfVibrantBlue.copy(alpha = 0.65f)
                        )
                    )
                ),
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = "Scanner alignment status: $guidanceStatusText"
                    }
                    .testTag("scanner_alignment_status_banner")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (quadState.isStable) AdfEmerald else AdfElectricCyan)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = guidanceStatusText,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (quadState.isStable) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = AdfEmerald.copy(alpha = 0.25f)
                        ) {
                            Text(
                                text = "LOCKED",
                                color = Color(0xFF6EE7B7),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            IconButton(
                onClick = { isAudioCueEnabled = !isAudioCueEnabled },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(0xEB0D121F))
                    .border(
                        1.dp,
                        if (isAudioCueEnabled) AdfElectricCyan.copy(alpha = 0.65f) else AdfBorderGlow,
                        CircleShape
                    )
                    .semantics {
                        stateDescription = if (isAudioCueEnabled) "Alignment chime enabled" else "Alignment chime muted"
                    }
                    .testTag("scanner_audio_cue_toggle")
            ) {
                Icon(
                    imageVector = if (isAudioCueEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = if (isAudioCueEnabled) "Mute alignment sound" else "Enable alignment sound",
                    tint = if (isAudioCueEnabled) AdfElectricCyan else AdfTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            FilterChip(
                selected = isAutoCaptureEnabled,
                onClick = onToggleAutoCapture,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                },
                label = { Text(if (isAutoCaptureEnabled) "Auto" else "Manual", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold) },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color(0xEB0D121F),
                    labelColor = AdfTextPrimary,
                    selectedContainerColor = Color(0xFF064E3B),
                    selectedLabelColor = Color(0xFFD1FAE5),
                    selectedLeadingIconColor = Color(0xFF6EE7B7)
                ),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .semantics {
                        stateDescription = if (isAutoCaptureEnabled) "Auto capture active" else "Manual capture active"
                    }
                    .testTag("scanner_auto_capture_toggle")
            )
        }

        // Central CameraX Live Viewfinder + Real-Time Document Edge Polygon Overlay
        Box(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .weight(1f)
                .padding(vertical = 10.dp)
                .onSizeChanged { previewContainerSize = it }
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0A1020))
                .border(
                    width = 2.dp,
                    brush = Brush.linearGradient(
                        if (quadState.isStable) listOf(AdfEmerald, AdfElectricCyan)
                        else listOf(AdfElectricCyan, AdfVibrantBlue, AdfElectricCyan)
                    ),
                    shape = RoundedCornerShape(16.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (hasCameraPermission && cameraProviderError == null) {
                AndroidView(
                    factory = { ctx ->
                        val previewView = PreviewView(ctx).apply {
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            // Hardware SurfaceView path cuts GPU copy overhead and preview latency
                            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                        }
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener({
                            try {
                                val cameraProvider = cameraProviderFuture.get()
                                val preview = Preview.Builder().build().also {
                                    it.setSurfaceProvider(previewView.surfaceProvider)
                                }
                                val imgCapture = ImageCapture.Builder()
                                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                    .build()
                                val analysisResolutionSelector = ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            Size(640, 480),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                        )
                                    )
                                    .build()
                                var lastAnalyzedMs = 0L
                                var lastPostedHadQuad = false
                                var lastPostedHint = ""
                                var lastPostedStable = false
                                val imgAnalysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(analysisResolutionSelector)
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                    .also { analysis ->
                                        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                                            try {
                                                // Throttle edge analysis to ~8 FPS (120ms) for smooth viewfinder & cool CPU
                                                val nowMs = SystemClock.elapsedRealtime()
                                                if (nowMs - lastAnalyzedMs < 120L) return@setAnalyzer
                                                lastAnalyzedMs = nowMs

                                                val rot = ((imageProxy.imageInfo.rotationDegrees % 360) + 360) % 360
                                                val dispW = if (rot == 90 || rot == 270) imageProxy.height else imageProxy.width
                                                val dispH = if (rot == 90 || rot == 270) imageProxy.width else imageProxy.height
                                                val det = DocumentEdgeDetector.detectFromImageProxy(imageProxy)
                                                val update = stabilityTracker.update(det, latestAutoCapture)
                                                val hasQuad = update.smoothedQuad != null
                                                val unchangedEmpty = !hasQuad && !lastPostedHadQuad &&
                                                    update.hintText == lastPostedHint &&
                                                    update.isStable == lastPostedStable &&
                                                    !update.shouldAutoCapture
                                                if (!unchangedEmpty) {
                                                    lastPostedHadQuad = hasQuad
                                                    lastPostedHint = update.hintText
                                                    lastPostedStable = update.isStable
                                                    val safeW = dispW.coerceAtLeast(1)
                                                    val safeH = dispH.coerceAtLeast(1)
                                                    previewView.post {
                                                        if (lastAnalysisSize.width != safeW || lastAnalysisSize.height != safeH) {
                                                            lastAnalysisSize = IntSize(safeW, safeH)
                                                        }
                                                        quadState = update
                                                    }
                                                }
                                            } catch (_: Exception) {
                                            } finally {
                                                imageProxy.close()
                                            }
                                        }
                                    }

                                val selector = CameraSelector.DEFAULT_BACK_CAMERA
                                cameraProvider.unbindAll()
                                val camera = cameraProvider.bindToLifecycle(
                                    lifecycleOwner,
                                    selector,
                                    preview,
                                    imgCapture,
                                    imgAnalysis
                                )
                                boundCamera = camera
                                imageCaptureUseCase = imgCapture
                            } catch (e: Exception) {
                                cameraProviderError = e.localizedMessage ?: "No rear camera available on this device."
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                        previewView
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Real-time Quad Edge Detection Overlay or Reticle Fallback
            val viewportA11yDesc = ScannerAlignmentCueCoordinator.buildViewportAccessibilityDescription(
                hasCameraPermission = hasCameraPermission,
                cameraError = cameraProviderError,
                hasQuad = quadState.smoothedQuad != null,
                isStable = quadState.isStable,
                isAutoCaptureEnabled = isAutoCaptureEnabled
            )
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        contentDescription = viewportA11yDesc
                    }
                    .testTag("scanner_edge_overlay_canvas")
            ) {
                val w = size.width
                val h = size.height
                val rawQ = quadState.smoothedQuad
                val q = rawQ?.let {
                    DocumentEdgeDetector.mapAnalysisQuadToPreview(
                        quad = it,
                        analysisWidth = lastAnalysisSize.width,
                        analysisHeight = lastAnalysisSize.height,
                        previewWidth = w.toInt().coerceAtLeast(1),
                        previewHeight = h.toInt().coerceAtLeast(1)
                    )
                }
                if (q != null && hasCameraPermission && cameraProviderError == null) {
                    val pTl = Offset(q.topLeft.x * w, q.topLeft.y * h)
                    val pTr = Offset(q.topRight.x * w, q.topRight.y * h)
                    val pBr = Offset(q.bottomRight.x * w, q.bottomRight.y * h)
                    val pBl = Offset(q.bottomLeft.x * w, q.bottomLeft.y * h)

                    polyPath.reset()
                    polyPath.moveTo(pTl.x, pTl.y)
                    polyPath.lineTo(pTr.x, pTr.y)
                    polyPath.lineTo(pBr.x, pBr.y)
                    polyPath.lineTo(pBl.x, pBl.y)
                    polyPath.close()
                    val overlayColor = if (quadState.isStable) AdfEmerald else AdfElectricCyan
                    drawPath(polyPath, color = overlayColor.copy(alpha = 0.18f * pulseAlpha))
                    // Dark outer outline keeps detected polygon legible over bright white paper
                    drawPath(
                        polyPath,
                        color = Color(0x99070A10),
                        style = Stroke(width = 10f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        polyPath,
                        color = overlayColor.copy(alpha = pulseAlpha),
                        style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawCircle(color = Color(0xCC070A10), radius = 15f, center = pTl)
                    drawCircle(color = Color.White, radius = 12f, center = pTl)
                    drawCircle(color = overlayColor, radius = 8f, center = pTl)
                    drawCircle(color = Color(0xCC070A10), radius = 15f, center = pTr)
                    drawCircle(color = Color.White, radius = 12f, center = pTr)
                    drawCircle(color = overlayColor, radius = 8f, center = pTr)
                    drawCircle(color = Color(0xCC070A10), radius = 15f, center = pBr)
                    drawCircle(color = Color.White, radius = 12f, center = pBr)
                    drawCircle(color = overlayColor, radius = 8f, center = pBr)
                    drawCircle(color = Color(0xCC070A10), radius = 15f, center = pBl)
                    drawCircle(color = Color.White, radius = 12f, center = pBl)
                    drawCircle(color = overlayColor, radius = 8f, center = pBl)
                } else {
                    val arm = 36f
                    val stroke = 6f
                    val col = AdfElectricCyan
                    val halo = Color(0x99070A10)
                    // Subtle dark shadow stroke behind reticle corners for high-contrast visibility
                    drawLine(halo, Offset(24f, 24f), Offset(24f + arm, 24f), stroke + 4f)
                    drawLine(halo, Offset(24f, 24f), Offset(24f, 24f + arm), stroke + 4f)
                    drawLine(halo, Offset(w - 24f, 24f), Offset(w - 24f - arm, 24f), stroke + 4f)
                    drawLine(halo, Offset(w - 24f, 24f), Offset(w - 24f, 24f + arm), stroke + 4f)
                    drawLine(halo, Offset(24f, h - 24f), Offset(24f + arm, h - 24f), stroke + 4f)
                    drawLine(halo, Offset(24f, h - 24f), Offset(24f, h - 24f - arm), stroke + 4f)
                    drawLine(halo, Offset(w - 24f, h - 24f), Offset(w - 24f - arm, h - 24f), stroke + 4f)
                    drawLine(halo, Offset(w - 24f, h - 24f), Offset(w - 24f, h - 24f - arm), stroke + 4f)

                    drawLine(col, Offset(24f, 24f), Offset(24f + arm, 24f), stroke)
                    drawLine(col, Offset(24f, 24f), Offset(24f, 24f + arm), stroke)
                    drawLine(col, Offset(w - 24f, 24f), Offset(w - 24f - arm, 24f), stroke)
                    drawLine(col, Offset(w - 24f, 24f), Offset(w - 24f, 24f + arm), stroke)
                    drawLine(col, Offset(24f, h - 24f), Offset(24f + arm, h - 24f), stroke)
                    drawLine(col, Offset(24f, h - 24f), Offset(24f, h - 24f - arm), stroke)
                    drawLine(col, Offset(w - 24f, h - 24f), Offset(w - 24f - arm, h - 24f), stroke)
                    drawLine(col, Offset(w - 24f, h - 24f), Offset(w - 24f, h - 24f - arm), stroke)
                }
            }

            if (!hasCameraPermission || cameraProviderError != null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = null,
                        tint = AdfElectricCyan,
                        modifier = Modifier.size(52.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = if (!hasCameraPermission) "IN-APP SMART DOCUMENT CAMERA" else "CAMERA UNAVAILABLE",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = AdfTextPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = cameraProviderError
                            ?: "Grant camera access for automatic edge detection & perspective scan, or import photos below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AdfTextSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    if (!hasCameraPermission) {
                        Button(
                            onClick = onRequestPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = AdfElectricCyan, contentColor = AdfMidnightBackground),
                            modifier = Modifier.testTag("scanner_grant_camera_button")
                        ) {
                            Text("Enable Live Camera", fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onDemoContract,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AdfElectricCyan),
                            modifier = Modifier.testTag("scan_sample_contract_button")
                        ) {
                            Text("Demo Contract", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onDemoInvoice,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AdfCoral),
                            modifier = Modifier.testTag("scan_sample_invoice_button")
                        ) {
                            Text("Demo Invoice", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Bottom Shutter & Controls Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onPickPhotos,
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(if (isLiquidTheme) GlassSurfaceDark else AdfSurfaceCard)
                    .border(1.dp, AdfBorderSubtle, CircleShape)
                    .testTag("scanner_pick_photos_button")
            ) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = "Import Photos",
                    tint = AdfElectricCyan
                )
            }

            Box(
                modifier = Modifier
                    .size(82.dp)
                    .clip(CircleShape)
                    .background((if (quadState.isStable) AdfEmerald else AdfElectricCyan).copy(alpha = 0.24f))
                    .border(2.5.dp, if (quadState.isStable) AdfEmerald else AdfElectricCyan, CircleShape)
                    .clickable(
                        onClickLabel = if (!hasCameraPermission) "Enable Camera Permission" else "Capture document photo"
                    ) {
                        if (!hasCameraPermission) {
                            onRequestPermission()
                        } else {
                            val previewMapped = quadState.smoothedQuad?.let {
                                DocumentEdgeDetector.mapAnalysisQuadToPreview(
                                    quad = it,
                                    analysisWidth = lastAnalysisSize.width,
                                    analysisHeight = lastAnalysisSize.height,
                                    previewWidth = previewContainerSize.width,
                                    previewHeight = previewContainerSize.height
                                )
                            }
                            triggerCapture(previewMapped)
                        }
                    }
                    .semantics {
                        role = Role.Button
                        contentDescription = when {
                            !hasCameraPermission -> "Enable live camera permission"
                            isCapturingNow -> "Capturing document page"
                            quadState.isStable -> "Document locked. Tap to capture page"
                            else -> "Capture document photo"
                        }
                    }
                    .testTag("scanner_shutter_button"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(if (isCapturingNow) AdfElectricCyan else Color.White)
                        .shadow(elevation = 6.dp, shape = CircleShape)
                )
            }

            if (scannedCount > 0) {
                Surface(
                    onClick = onReviewPages,
                    shape = RoundedCornerShape(14.dp),
                    color = AdfElectricCyan,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .semantics {
                            contentDescription = "Review $scannedCount scanned pages"
                        }
                        .testTag("scanner_review_badge")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = "Done ($scannedCount)",
                            color = AdfMidnightBackground,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(52.dp))
            }
        }
    }
}

private fun readCapturedImageBounds(file: File, fallback: IntSize): IntSize {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            fallback
        } else {
            val orientation = ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
            val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                orientation == ExifInterface.ORIENTATION_TRANSVERSE
            if (swapped) IntSize(opts.outHeight, opts.outWidth) else IntSize(opts.outWidth, opts.outHeight)
        }
    } catch (_: Exception) {
        fallback
    }
}
