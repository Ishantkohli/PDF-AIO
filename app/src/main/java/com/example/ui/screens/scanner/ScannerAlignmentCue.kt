package com.example.ui.screens.scanner

import android.media.AudioManager
import android.media.ToneGenerator

/**
 * Deterministic helper & safe audio cue player for scanner document-edge lock events.
 * Emits an audio chime and coordinates lock-transition detection cleanly across recompositions.
 */
object ScannerAlignmentCueCoordinator {

    /**
     * Returns true strictly on the rising edge when edge stability transitions from unlocked to locked.
     */
    fun shouldTriggerLockCue(wasStable: Boolean, isStableNow: Boolean): Boolean {
        return !wasStable && isStableNow
    }

    /**
     * Accessible TalkBack summary for the CameraX edge-detection viewport.
     */
    fun buildViewportAccessibilityDescription(
        hasCameraPermission: Boolean,
        cameraError: String?,
        hasQuad: Boolean,
        isStable: Boolean,
        isAutoCaptureEnabled: Boolean
    ): String {
        if (!hasCameraPermission) {
            return "Camera permission required for live document viewfinder"
        }
        if (cameraError != null) {
            return "Camera unavailable: $cameraError"
        }
        return when {
            isStable && isAutoCaptureEnabled ->
                "Document edges locked and stable. Capturing automatically."
            isStable ->
                "Document edges locked and stable. Tap Capture Shutter to scan page."
            hasQuad ->
                "Tracking 4 document corners. Hold steady to lock page alignment."
            else ->
                "Live document viewfinder ready. Position page inside corner reticle."
        }
    }
}

/**
 * Lightweight on-device audio chime wrapper backed by Android ToneGenerator.
 * Fails gracefully on muted, headless, or audio-restricted devices without crashing.
 */
class ScannerAudioCuePlayer {
    private var toneGenerator: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
    } catch (_: Throwable) {
        null
    }

    fun playLockChime(): Boolean {
        return try {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 150) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun release() {
        try {
            toneGenerator?.release()
        } catch (_: Throwable) {
        } finally {
            toneGenerator = null
        }
    }
}
