package com.example.data.fps

import android.app.Activity
import android.app.ActivityManager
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
 * Display Refresh Rate Manager — Hard-Locked 30 / 60 FPS Engine.
 * Automatically evaluates device hardware (RAM, low-RAM flag, CPU core count, Android version)
 * to pick either 30 FPS (for low-end/constrained phones) or 60 FPS (for capable phones),
 * and hard-locks window frame pacing strictly to 30 or 60 FPS to prevent thermal throttling
 * and scrolling jank.
 */
object DisplayRefreshRateManager {

    const val FPS_30 = 30
    const val FPS_60 = 60

    private const val PREFS_NAME = "display_refresh_prefs"
    private const val KEY_PREFERRED_FPS = "preferred_target_fps"
    private const val AUTO_OPTIMAL_VALUE = -1

    private val _currentRefreshRate = MutableStateFlow(FPS_60)
    val currentRefreshRate: StateFlow<Int> = _currentRefreshRate.asStateFlow()

    private val _availableModes = MutableStateFlow<List<RefreshRateMode>>(
        listOf(
            RefreshRateMode(FPS_60, FPS_60, "60 FPS (Smooth Lock)", true),
            RefreshRateMode(FPS_30, FPS_30, "30 FPS (Low-Lag & Battery Lock)", true)
        )
    )
    val availableModes: StateFlow<List<RefreshRateMode>> = _availableModes.asStateFlow()

    // Null means Auto mode (app picks 30 or 60 FPS automatically based on phone specs)
    private val _preferredTargetFps = MutableStateFlow<Int?>(null)
    val preferredTargetFps: StateFlow<Int?> = _preferredTargetFps.asStateFlow()

    private val _isAutoMode = MutableStateFlow(true)
    val isAutoMode: StateFlow<Boolean> = _isAutoMode.asStateFlow()

    private val _recommendedFps = MutableStateFlow(FPS_60)
    val recommendedFps: StateFlow<Int> = _recommendedFps.asStateFlow()

    private val _recommendationReason = MutableStateFlow("Balanced 60 FPS hardware lock")
    val recommendationReason: StateFlow<String> = _recommendationReason.asStateFlow()

    private val _isLock60FpsActive = MutableStateFlow(true)
    val isLock60FpsActive: StateFlow<Boolean> = _isLock60FpsActive.asStateFlow()

    private val _frameIntervalMs = MutableStateFlow(16L)
    val frameIntervalMs: StateFlow<Long> = _frameIntervalMs.asStateFlow()

    private val _maxHardwareFps = MutableStateFlow(FPS_60)
    val maxHardwareFps: StateFlow<Int> = _maxHardwareFps.asStateFlow()

    /**
     * Pure deterministic tier selector deciding whether 30 FPS or 60 FPS is best for the phone.
     * - Returns 30 FPS on low-RAM devices, <= 3 GB RAM, <= 4 CPU cores, or pre-Android 9 with <= 4 GB RAM.
     * - Returns 60 FPS on modern devices with > 3 GB RAM and > 4 CPU cores.
     */
    fun recommendOptimalFps(
        isLowRamDevice: Boolean,
        totalRamMb: Long,
        cpuCores: Int,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Int {
        if (isLowRamDevice) return FPS_30
        if (totalRamMb in 1L..3072L) return FPS_30
        if (cpuCores in 1..4) return FPS_30
        if (sdkInt < Build.VERSION_CODES.P && totalRamMb in 1L..4096L) return FPS_30
        return FPS_60
    }

    /**
     * Evaluates the current Android device and returns either 30 or 60 FPS.
     */
    fun recommendOptimalFps(context: Context): Int {
        val specs = inspectDeviceSpecs(context)
        return recommendOptimalFps(
            isLowRamDevice = specs.isLowRam,
            totalRamMb = specs.totalRamMb,
            cpuCores = specs.cpuCores,
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    /**
     * Builds a short plain-language reason explaining the app's automatic 30/60 FPS pick.
     */
    fun buildRecommendationReason(
        isLowRamDevice: Boolean,
        totalRamMb: Long,
        cpuCores: Int,
        chosenFps: Int
    ): String {
        val ramGb = if (totalRamMb > 0L) (totalRamMb / 1024f) else 0f
        val ramLabel = if (ramGb >= 1f) String.format(java.util.Locale.US, "%.1f GB RAM", ramGb) else "Standard RAM"
        return when {
            isLowRamDevice -> "Low-RAM device detected • Locked to 30 FPS for stability"
            chosenFps == FPS_30 -> "$ramLabel • $cpuCores cores • 30 FPS reduces scroll stutter"
            else -> "$ramLabel • $cpuCores cores • 60 FPS locked smooth"
        }
    }

    /**
     * Coerces any requested refresh rate strictly into the hard-locked 30 or 60 FPS tier.
     */
    fun coerceToLockedTier(targetFps: Int): Int {
        return if (targetFps <= 45) FPS_30 else FPS_60
    }

    private data class DeviceSpecs(
        val isLowRam: Boolean,
        val totalRamMb: Long,
        val cpuCores: Int
    )

    private fun inspectDeviceSpecs(context: Context): DeviceSpecs {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = try {
            am?.isLowRamDevice == true
        } catch (_: Exception) {
            false
        }
        val totalRamMb = try {
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem / (1024L * 1024L)
        } catch (_: Exception) {
            0L
        }
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        return DeviceSpecs(isLowRam, totalRamMb, cpuCores)
    }

    fun initialize(activity: Activity) {
        val display = resolveDisplay(activity)
        val supportedModes = display?.supportedModes ?: emptyArray()
        val detectedRates = supportedModes.map { it.refreshRate.roundToInt() }.toSet()

        val activeRate = if (display != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            display.mode?.refreshRate?.roundToInt() ?: display.refreshRate.roundToInt()
        } else {
            @Suppress("DEPRECATION")
            display?.refreshRate?.roundToInt() ?: FPS_60
        }

        val maxDetected = (detectedRates + activeRate).maxOrNull()?.coerceAtLeast(FPS_60) ?: FPS_60
        _maxHardwareFps.value = maxDetected

        val specs = inspectDeviceSpecs(activity)
        val autoPick = recommendOptimalFps(
            isLowRamDevice = specs.isLowRam,
            totalRamMb = specs.totalRamMb,
            cpuCores = specs.cpuCores,
            sdkInt = Build.VERSION.SDK_INT
        )
        _recommendedFps.value = autoPick
        _recommendationReason.value = buildRecommendationReason(
            isLowRamDevice = specs.isLowRam,
            totalRamMb = specs.totalRamMb,
            cpuCores = specs.cpuCores,
            chosenFps = autoPick
        )

        _availableModes.value = listOf(
            RefreshRateMode(
                id = FPS_60,
                refreshRateHz = FPS_60,
                label = "60 FPS (Locked Smooth)",
                isSupported = true
            ),
            RefreshRateMode(
                id = FPS_30,
                refreshRateHz = FPS_30,
                label = "30 FPS (Locked Low-Lag & Battery)",
                isSupported = true
            )
        )

        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_PREFERRED_FPS, AUTO_OPTIMAL_VALUE)
        if (saved == FPS_30 || saved == FPS_60) {
            _preferredTargetFps.value = saved
            _isAutoMode.value = false
        } else {
            // Auto mode (also migrates any legacy 90/120/144/165Hz saved setting back to Auto 30/60 lock)
            _preferredTargetFps.value = null
            _isAutoMode.value = true
            if (saved != AUTO_OPTIMAL_VALUE) {
                prefs.edit().putInt(KEY_PREFERRED_FPS, AUTO_OPTIMAL_VALUE).apply()
            }
        }

        applyPreferredOrNative(activity)
    }

    /**
     * Applies user's saved 30/60 FPS hard lock if selected, otherwise applies
     * the app's auto-selected optimal 30 or 60 FPS lock for this phone.
     */
    fun applyPreferredOrNative(activity: Activity) {
        val preferred = _preferredTargetFps.value
        if (preferred != null && preferred > 0) {
            setTargetRefreshRate(activity, preferred, persist = false)
        } else {
            setAutoOptimalRefreshRate(activity, persist = false)
        }
    }

    /**
     * Lets the app automatically decide and hard-lock 30 FPS or 60 FPS for this device.
     */
    fun setAutoOptimalRefreshRate(activity: Activity, persist: Boolean = true) {
        val autoPick = recommendOptimalFps(activity)
        val specs = inspectDeviceSpecs(activity)
        _recommendedFps.value = autoPick
        _recommendationReason.value = buildRecommendationReason(
            isLowRamDevice = specs.isLowRam,
            totalRamMb = specs.totalRamMb,
            cpuCores = specs.cpuCores,
            chosenFps = autoPick
        )
        _preferredTargetFps.value = null
        _isAutoMode.value = true

        if (persist) {
            activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_PREFERRED_FPS, AUTO_OPTIMAL_VALUE)
                .apply()
        }

        applyHardwareLock(activity, autoPick)
    }

    /**
     * Alias preserved for compatibility; delegates to Auto optimal 30/60 FPS hard lock.
     */
    fun setAutoNativeRefreshRate(activity: Activity, persist: Boolean = true) {
        setAutoOptimalRefreshRate(activity, persist = persist)
    }

    /**
     * Hard-locks the display refresh rate to 60 FPS.
     */
    fun lock60Fps(activity: Activity) {
        setTargetRefreshRate(activity, FPS_60, persist = true)
    }

    /**
     * Hard-locks the display refresh rate to 30 FPS.
     */
    fun lock30Fps(activity: Activity) {
        setTargetRefreshRate(activity, FPS_30, persist = true)
    }

    /**
     * Preserved for compatibility; capped at 60 FPS hard lock.
     */
    fun unlockMaxRefreshRate(activity: Activity) {
        setTargetRefreshRate(activity, FPS_60, persist = false)
    }

    /**
     * Hard-locks the display refresh rate strictly to 30 or 60 FPS.
     */
    fun setTargetRefreshRate(activity: Activity, targetFps: Int, persist: Boolean = true) {
        val effectiveFps = coerceToLockedTier(targetFps)
        _preferredTargetFps.value = effectiveFps
        _isAutoMode.value = false

        if (persist) {
            activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_PREFERRED_FPS, effectiveFps)
                .apply()
        }

        applyHardwareLock(activity, effectiveFps)
    }

    fun setPreferredRefreshRate(targetFps: Int?) {
        if (targetFps == null) {
            _preferredTargetFps.value = null
            _isAutoMode.value = true
            val autoPick = _recommendedFps.value
            updateActiveLockState(autoPick)
        } else {
            val locked = coerceToLockedTier(targetFps)
            _preferredTargetFps.value = locked
            _isAutoMode.value = false
            updateActiveLockState(locked)
        }
    }

    private fun updateActiveLockState(lockedFps: Int) {
        val clamped = coerceToLockedTier(lockedFps)
        _currentRefreshRate.value = clamped
        _isLock60FpsActive.value = (clamped == FPS_60)
        _frameIntervalMs.value = if (clamped == FPS_30) 33L else 16L
    }

    private fun applyHardwareLock(activity: Activity, lockedFps: Int) {
        val clamped = coerceToLockedTier(lockedFps)
        updateActiveLockState(clamped)

        try {
            val display = resolveDisplay(activity)
            val supportedModes = display?.supportedModes ?: emptyArray()
            val currentMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) display?.mode else null

            // Prefer modes with the same physical resolution so we never alter screen DPI/resolution
            val sameResModes = if (currentMode != null) {
                supportedModes.filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }.ifEmpty { supportedModes.toList() }
            } else {
                supportedModes.toList()
            }

            // Pick a mode matching the locked target (for 30 FPS on 60Hz+ panels without native 30Hz,
            // pick the lowest >= 60Hz mode rather than 120Hz, and still set preferredRefreshRate = 30f).
            val exactMode = sameResModes.minByOrNull { abs(it.refreshRate - clamped) }
                ?.takeIf { abs(it.refreshRate - clamped) <= 2.5f }
            val fallbackMode = sameResModes
                .filter { it.refreshRate <= 62f }
                .minByOrNull { abs(it.refreshRate - clamped) }
                ?: sameResModes.minByOrNull { it.refreshRate }
            val chosenMode = exactMode ?: fallbackMode

            val params = activity.window.attributes
            params.preferredRefreshRate = clamped.toFloat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && chosenMode != null) {
                params.preferredDisplayModeId = chosenMode.modeId
            }
            activity.window.attributes = params
        } catch (_: Throwable) {
            // Safe fallback in headless Robolectric/unit test environments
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
 * Jetpack JankStats Telemetry Tracker monitoring real-time frame durations and jank events.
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
