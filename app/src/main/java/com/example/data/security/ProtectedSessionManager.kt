package com.example.data.security

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import com.example.data.pdf.PdfRendererAdapter
import com.example.data.pdf.PdfSecurityEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

/**
 * In-memory lifecycle & session isolation manager for authenticated password-protected PDFs.
 *
 * Security invariants:
 * - Decrypted session files (used only on legacy Android versions without native LoadParams
 *   or for non-seekable content:// streams) live strictly under `noBackupFilesDir/protected_session/`,
 *   outside all FileProvider roots and excluded from Android backups.
 * - Authenticated session state lives ONLY in process memory (never Room or SavedStateHandle).
 * - Password characters are stored as a CharArray and overwritten with '\u0000' on lock.
 * - Handles background concealment, configurable auto-lock timer, device lock (ACTION_SCREEN_OFF),
 *   and rotation / BiometricPrompt grace windows cleanly.
 */
object ProtectedSessionManager {

    const val SESSION_DIR_NAME = "protected_session"

    data class SessionSnapshot(
        val docKey: String,
        val originalPath: String,
        val displayTitle: String,
        val permissions: PdfSecurityEngine.PdfAccessPermissions,
        val renderTier: PdfRendererAdapter.RenderTier,
        val usesTempSessionFile: Boolean,
        val isConcealed: Boolean,
        val openedAtElapsedMs: Long
    )

    data class SessionStorageStats(
        val fileCount: Int,
        val totalBytes: Long
    )

    private class ActiveInternalSession(
        val docKey: String,
        val originalPath: String,
        val displayTitle: String,
        val passwordChars: CharArray,
        val permissions: PdfSecurityEngine.PdfAccessPermissions,
        val renderTier: PdfRendererAdapter.RenderTier,
        val legacyTempFile: File?,
        val openedAtElapsedMs: Long,
        var isConcealed: Boolean = false
    ) {
        fun zeroSecrets() {
            passwordChars.fill('\u0000')
        }

        fun toSnapshot(): SessionSnapshot = SessionSnapshot(
            docKey = docKey,
            originalPath = originalPath,
            displayTitle = displayTitle,
            permissions = permissions,
            renderTier = renderTier,
            usesTempSessionFile = legacyTempFile != null,
            isConcealed = isConcealed,
            openedAtElapsedMs = openedAtElapsedMs
        )
    }

    private val lock = Any()
    private var active: ActiveInternalSession? = null
    private var backgroundedAtElapsedMs: Long? = null
    private var promptGraceDepth: Int = 0
    private var screenOffReceiver: BroadcastReceiver? = null
    private var onAutoLockedCallback: ((docKey: String, displayTitle: String) -> Unit)? = null

    private val _session = MutableStateFlow<SessionSnapshot?>(null)
    val session: StateFlow<SessionSnapshot?> = _session.asStateFlow()

    @Volatile
    private var elapsedClock: () -> Long = { SystemClock.elapsedRealtime() }

    internal fun setClockForTesting(clock: (() -> Long)?) {
        elapsedClock = clock ?: { SystemClock.elapsedRealtime() }
    }

    fun setOnAutoLockedListener(listener: ((docKey: String, displayTitle: String) -> Unit)?) {
        onAutoLockedCallback = listener
    }

    fun getSessionDirectory(context: Context): File {
        val dir = File(context.applicationContext.noBackupFilesDir, SESSION_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun createIsolatedSessionFile(context: Context, prefix: String = "sess"): File {
        val dir = getSessionDirectory(context)
        val safePrefix = prefix.replace(Regex("[^A-Za-z0-9_]"), "").take(12).ifEmpty { "sess" }
        return File(dir, "${safePrefix}_${UUID.randomUUID().toString().replace("-", "")}.pdf")
    }

    fun getSessionStorageStats(context: Context): SessionStorageStats {
        val dir = File(context.applicationContext.noBackupFilesDir, SESSION_DIR_NAME)
        if (!dir.exists()) return SessionStorageStats(0, 0L)
        var count = 0
        var bytes = 0L
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            count++
            bytes += f.length()
        }
        return SessionStorageStats(count, bytes)
    }

    /**
     * Best-effort cleanup of orphaned session files left by crashes or process termination.
     * Note: Android flash storage cannot guarantee physical erasure of deleted blocks.
     */
    fun sweepOrphanedSessionFiles(context: Context, keepFile: File? = null): Int {
        val dir = File(context.applicationContext.noBackupFilesDir, SESSION_DIR_NAME)
        if (!dir.exists()) return 0
        val keepPath = keepFile?.canonicalPath
        var removed = 0
        dir.listFiles()?.forEach { child ->
            if (keepPath != null && runCatching { child.canonicalPath }.getOrNull() == keepPath) {
                return@forEach
            }
            if (child.isDirectory) {
                child.listFiles()?.forEach { sub ->
                    PdfSecurityEngine.bestEffortOverwriteAndDelete(sub)
                    removed++
                }
                child.delete()
            } else {
                PdfSecurityEngine.bestEffortOverwriteAndDelete(child)
                removed++
            }
        }
        return removed
    }

    fun startSession(
        docKey: String,
        originalPath: String,
        displayTitle: String,
        exactPassword: String,
        permissions: PdfSecurityEngine.PdfAccessPermissions,
        renderTier: PdfRendererAdapter.RenderTier,
        legacyTempFile: File? = null
    ) {
        val previousToClean: File?
        val snapshot: SessionSnapshot
        synchronized(lock) {
            previousToClean = active?.legacyTempFile?.takeIf {
                legacyTempFile == null || it.absolutePath != legacyTempFile.absolutePath
            }
            active?.zeroSecrets()
            val newSession = ActiveInternalSession(
                docKey = docKey,
                originalPath = originalPath,
                displayTitle = displayTitle,
                passwordChars = exactPassword.toCharArray(),
                permissions = permissions,
                renderTier = renderTier,
                legacyTempFile = legacyTempFile,
                openedAtElapsedMs = elapsedClock(),
                isConcealed = false
            )
            active = newSession
            backgroundedAtElapsedMs = null
            snapshot = newSession.toSnapshot()
        }
        if (previousToClean != null) {
            PdfSecurityEngine.bestEffortOverwriteAndDelete(previousToClean)
        }
        _session.value = snapshot
    }

    fun getActivePasswordFor(docKey: String): String? {
        synchronized(lock) {
            val s = active ?: return null
            if (s.docKey != docKey) return null
            return String(s.passwordChars)
        }
    }

    fun getActivePasswordForPath(path: String): String? {
        if (path.isBlank()) return null
        synchronized(lock) {
            val s = active ?: return null
            val matches = s.originalPath == path ||
                (s.legacyTempFile != null && s.legacyTempFile.absolutePath == path)
            return if (matches) String(s.passwordChars) else null
        }
    }

    fun getActiveTempFileFor(docKey: String): File? {
        synchronized(lock) {
            val s = active ?: return null
            if (s.docKey != docKey) return null
            return s.legacyTempFile?.takeIf { it.exists() && it.length() > 0L }
        }
    }

    fun getActivePermissionsFor(docKey: String): PdfSecurityEngine.PdfAccessPermissions? {
        synchronized(lock) {
            val s = active ?: return null
            if (s.docKey != docKey) return null
            return s.permissions
        }
    }

    fun isSessionActiveFor(docKey: String): Boolean {
        synchronized(lock) {
            return active?.docKey == docKey
        }
    }

    fun isAnySessionActive(): Boolean {
        synchronized(lock) {
            return active != null
        }
    }

    fun suspendAutoLockForPrompt() {
        synchronized(lock) {
            promptGraceDepth++
        }
    }

    fun resumeAutoLockAfterPrompt() {
        synchronized(lock) {
            if (promptGraceDepth > 0) promptGraceDepth--
        }
    }

    /**
     * Called when Activity enters `onStop`. Immediately conceals sensitive UI and records
     * the background timestamp unless this is a configuration change (rotation) or a
     * system biometric prompt overlay.
     */
    fun onAppBackgrounded(context: Context, isChangingConfigurations: Boolean) {
        if (isChangingConfigurations) return
        val shouldLockImmediately: Boolean
        val lockedInfo: Pair<String, String>?
        synchronized(lock) {
            val s = active ?: return
            if (promptGraceDepth > 0) return
            val autoLockSeconds = ProtectedPdfPreferences.ensureLoaded(context).autoLockSeconds
            s.isConcealed = true
            _session.value = s.toSnapshot()
            if (autoLockSeconds <= 0) {
                shouldLockImmediately = true
                lockedInfo = s.docKey to s.displayTitle
            } else {
                shouldLockImmediately = false
                lockedInfo = null
                backgroundedAtElapsedMs = elapsedClock()
            }
        }
        if (shouldLockImmediately) {
            lockNow()
            if (lockedInfo != null) {
                onAutoLockedCallback?.invoke(lockedInfo.first, lockedInfo.second)
            }
        }
    }

    /**
     * Called when Activity returns to `onStart`. Locks the session if the configured
     * auto-lock timeout elapsed while backgrounded; otherwise lifts the privacy curtain.
     */
    fun onAppForegrounded(context: Context): Boolean {
        val expiredInfo: Pair<String, String>?
        synchronized(lock) {
            val s = active ?: return false
            val bgAt = backgroundedAtElapsedMs
            backgroundedAtElapsedMs = null
            val autoLockSeconds = ProtectedPdfPreferences.ensureLoaded(context).autoLockSeconds
            if (bgAt != null && (autoLockSeconds <= 0 || elapsedClock() - bgAt >= autoLockSeconds * 1000L)) {
                expiredInfo = s.docKey to s.displayTitle
            } else {
                s.isConcealed = false
                _session.value = s.toSnapshot()
                expiredInfo = null
            }
        }
        if (expiredInfo != null) {
            lockNow()
            onAutoLockedCallback?.invoke(expiredInfo.first, expiredInfo.second)
            return true
        }
        return false
    }

    fun lockIfActiveFor(docKey: String) {
        val matches = synchronized(lock) { active?.docKey == docKey }
        if (matches) lockNow()
    }

    fun lockNow() {
        val fileToClean: File?
        synchronized(lock) {
            val s = active
            active = null
            backgroundedAtElapsedMs = null
            fileToClean = s?.legacyTempFile
            s?.zeroSecrets()
        }
        _session.value = null
        if (fileToClean != null) {
            PdfSecurityEngine.bestEffortOverwriteAndDelete(fileToClean)
        }
    }

    /**
     * Registers a dynamic ACTION_SCREEN_OFF receiver so locking the device immediately
     * terminates any active protected PDF session.
     */
    fun registerScreenOffReceiver(context: Context) {
        synchronized(lock) {
            if (screenOffReceiver != null) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                        val info = synchronized(lock) {
                            active?.let { it.docKey to it.displayTitle }
                        }
                        if (info != null) {
                            lockNow()
                            onAutoLockedCallback?.invoke(info.first, info.second)
                        }
                    }
                }
            }
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            val appCtx = context.applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
            screenOffReceiver = receiver
        }
    }

    fun unregisterScreenOffReceiver(context: Context) {
        synchronized(lock) {
            val r = screenOffReceiver ?: return
            screenOffReceiver = null
            runCatching { context.applicationContext.unregisterReceiver(r) }
        }
    }
}
