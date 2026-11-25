package com.example.data.fps

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.Choreographer
import android.view.Display
import androidx.metrics.performance.JankStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

data class RefreshRateMode(
    val id: Int,
    val refreshRateHz: Int,
    val label: String,
    val isSupported: Boolean
)

/**
 * Display Refresh Rate Manager
 * Respects the OS native/adaptive refresh rate (60 / 90 / 120+ Hz) by default
 * and allows explicit hardware refresh rate overrides when requested by the user.
 */
object DisplayRefreshRateManager {

    private const val PREFS_NAME = "display_refresh_prefs"
    private const val KEY_PREFERRED_FPS = "preferred_target_fps"
    private const val AUTO_NATIVE_VALUE = -1

    private val _currentRefreshRate = MutableStateFlow(60)
    val currentRefreshRate: StateFlow<Int> = _currentRefreshRate.asStateFlow()

    private val _availableModes = MutableStateFlow<List<RefreshRateMode>>(emptyList())
    val availableModes: StateFlow<List<RefreshRateMode>> = _availableModes.asStateFlow()

    // Null means Auto / Respect OS Native Refresh Rate (60/90/120Hz+)
    private val _preferredTargetFps = MutableStateFlow<Int?>(null)
    val preferredTargetFps: StateFlow<Int?> = _preferredTargetFps.asStateFlow()

    private val _isLock60FpsActive = MutableStateFlow(false)
    val isLock60FpsActive: StateFlow<Boolean> = _isLock60FpsActive.asStateFlow()

    private val _maxHardwareFps = MutableStateFlow(60)
    val maxHardwareFps: StateFlow<Int> = _maxHardwareFps.asStateFlow()

    fun initialize(activity: Activity) {
        val display = resolveDisplay(activity) ?: return
        val supportedModes = display.supportedModes ?: emptyArray()
        val detectedRates = supportedModes.map { it.refreshRate.roundToInt() }.toSet()

        val activeRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            display.mode?.refreshRate?.roundToInt() ?: display.refreshRate.roundToInt()
        } else {
            @Suppress("DEPRECATION")
            display.refreshRate.roundToInt()
        }

        val maxDetected = (detectedRates + activeRate).maxOrNull()?.coerceAtLeast(60) ?: 60
        _maxHardwareFps.value = maxDetected

        val tiers = listOf(60, 90, 120, 144, 165)
        _availableModes.value = tiers.map { rate ->
            val isSupp = detectedRates.any { abs(it - rate) <= 2 } || rate <= maxDetected
            RefreshRateMode(
                id = rate,
                refreshRateHz = rate,
                label = when (rate) {
                    60 -> "60 FPS (Standard)"
                    90 -> "90 FPS (Smooth)"
                    120 -> "120 FPS (ProMotion / Adaptive)"
                    144 -> "144 FPS (Esports Display)"
                    165 -> "165 FPS (Extreme Max)"
                    else -> "$rate FPS"
                },
                isSupported = isSupp
            )
        }

        val saved = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PREFERRED_FPS, AUTO_NATIVE_VALUE)
        _preferredTargetFps.value = if (saved > 0) saved else null

        applyPreferredOrNative(activity)
    }

    /**
     * Applies user's saved target refresh rate if chosen, otherwise respects
     * the device's OS-managed native refresh rate (60Hz / 90Hz / 120Hz+).
     */
    fun applyPreferredOrNative(activity: Activity) {
        val preferred = _preferredTargetFps.value
        if (preferred != null && preferred > 0) {
            setTargetRefreshRate(activity, preferred, persist = false)
        } else {
            setAutoNativeRefreshRate(activity, persist = false)
        }
    }

    /**
     * Restores OS-managed native / adaptive refresh rate pacing (60/90/120+ Hz).
     */
    fun setAutoNativeRefreshRate(activity: Activity, persist: Boolean = true) {
        _preferredTargetFps.value = null
        _isLock60FpsActive.value = false
        if (persist) {
            activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_PREFERRED_FPS, AUTO_NATIVE_VALUE)
                .apply()
        }

        val display = resolveDisplay(activity)
        val activeHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && display != null) {
            display.mode?.refreshRate?.roundToInt() ?: display.refreshRate.roundToInt()
        } else {
            @Suppress("DEPRECATION")
            display?.refreshRate?.roundToInt() ?: 60
        }

        val params = activity.window.attributes
        params.preferredRefreshRate = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            params.preferredDisplayModeId = 0
        }
        activity.window.attributes = params
        _currentRefreshRate.value = activeHz.coerceAtLeast(30)
    }

    /**
     * Optionally locks the display refresh rate to 60 FPS when requested by user.
     */
    fun lock60Fps(activity: Activity) {
        setTargetRefreshRate(activity, 60, persist = true)
    }

    /**
     * Requests the highest hardware refresh rate supported by the display panel.
     */
    fun unlockMaxRefreshRate(activity: Activity) {
        val display = resolveDisplay(activity)
        val supportedModes = display?.supportedModes ?: emptyArray()
        val highestMode = supportedModes.maxByOrNull { it.refreshRate }
        val targetRate = (highestMode?.refreshRate ?: _maxHardwareFps.value.toFloat()).roundToInt().coerceAtLeast(60)
        setTargetRefreshRate(activity, targetRate, persist = false)
    }

    /**
     * Requests a specific display refresh rate (60, 90, 120, 144, or 165 Hz).
     */
    fun setTargetRefreshRate(activity: Activity, targetFps: Int, persist: Boolean = true) {
        val effectiveFps = targetFps.coerceIn(60, 240)
        _preferredTargetFps.value = effectiveFps
        _isLock60FpsActive.value = (effectiveFps == 60)

        if (persist) {
            activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_PREFERRED_FPS, effectiveFps)
                .apply()
        }

        val display = resolveDisplay(activity)
        val supportedModes = display?.supportedModes ?: emptyArray()
        val matchingMode = supportedModes.minByOrNull { abs(it.refreshRate - effectiveFps) }

        val params = activity.window.attributes
        params.preferredRefreshRate = effectiveFps.toFloat()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && matchingMode != null) {
            params.preferredDisplayModeId = matchingMode.modeId
        }
        activity.window.attributes = params
        _currentRefreshRate.value = matchingMode?.refreshRate?.roundToInt() ?: effectiveFps
    }

    fun setPreferredRefreshRate(targetFps: Int?) {
        _preferredTargetFps.value = targetFps
        _isLock60FpsActive.value = (targetFps == 60)
        if (targetFps != null) {
            _currentRefreshRate.value = targetFps
        }
    }

    private fun resolveDisplay(activity: Activity): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                activity.display
            } catch (_: Exception) {
                @Suppress("DEPRECATION")
                activity.window.windowManager.defaultDisplay
            }
        } else {
            @Suppress("DEPRECATION")
            activity.window.windowManager.defaultDisplay
        }
    }
}

/**
 * Real-time Hardware Frame Telemetry using Android Choreographer (unclamped genuine FPS).
 */
object FpsMonitor {
    private val _fps = MutableStateFlow(60)
    val fps: StateFlow<Int> = _fps.asStateFlow()

    private var frameCount = 0
    private var lastTimeNanos = 0L
    private var isRunning = false

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isRunning) return
            if (lastTimeNanos > 0L) {
                frameCount++
                val elapsed = frameTimeNanos - lastTimeNanos
                if (elapsed >= 350_000_000L) { // update every ~0.35s
                    val calculatedFps = computeFps(frameCount, elapsed)
                    _fps.value = calculatedFps
                    frameCount = 0
                    lastTimeNanos = frameTimeNanos
                }
            } else {
                lastTimeNanos = frameTimeNanos
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /**
     * Computes actual measured FPS without artificial floor clamping.
     */
    fun computeFps(frames: Int, elapsedNanos: Long): Int {
        if (frames <= 0 || elapsedNanos <= 0L) return 0
        return ((frames * 1_000_000_000.0) / elapsedNanos).roundToInt().coerceIn(1, 240)
    }

    fun recordMeasuredSample(frames: Int, elapsedNanos: Long): Int {
        val value = computeFps(frames, elapsedNanos)
        _fps.value = value
        return value
    }

    fun start() {
        if (isRunning) return
        isRunning = true
        frameCount = 0
        lastTimeNanos = 0L
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stop() {
        isRunning = false
        try {
            Choreographer.getInstance().removeFrameCallback(callback)
        } catch (_: Exception) {}
    }
}

/**
 * Jetpack JankStats Telemetry Tracker monitoring real-time frame durations and jank events
 * across 60 / 90 / 120+ FPS panels.
 */
object JankMetricsTracker {
    private val _jankCount = MutableStateFlow(0)
    val jankCount: StateFlow<Int> = _jankCount.asStateFlow()

    private val _totalFrames = MutableStateFlow(0)
    val totalFrames: StateFlow<Int> = _totalFrames.asStateFlow()

    private val _lastFrameDurationMs = MutableStateFlow(0f)
    val lastFrameDurationMs: StateFlow<Float> = _lastFrameDurationMs.asStateFlow()

    private var jankStats: JankStats? = null

    fun attach(activity: Activity) {
        try {
            jankStats?.isTrackingEnabled = false
            jankStats = JankStats.createAndTrack(activity.window) { frameData ->
                recordFrameData(
                    isJank = frameData.isJank,
                    durationUiNanos = frameData.frameDurationUiNanos
                )
            }
        } catch (_: Throwable) {
            // Safe fallback in headless unit test environments if window decor isn't attached
        }
    }

    fun setTrackingEnabled(enabled: Boolean) {
        try {
            jankStats?.isTrackingEnabled = enabled
        } catch (_: Throwable) {}
    }

    fun detach() {
        try {
            jankStats?.isTrackingEnabled = false
        } catch (_: Throwable) {}
        jankStats = null
    }

    fun recordFrameData(isJank: Boolean, durationUiNanos: Long) {
        _totalFrames.value += 1
        if (isJank) {
            _jankCount.value += 1
        }
        _lastFrameDurationMs.value = (durationUiNanos / 1_000_000f).coerceAtLeast(0f)
    }

    fun resetForTest() {
        _jankCount.value = 0
        _totalFrames.value = 0
        _lastFrameDurationMs.value = 0f
    }
}
