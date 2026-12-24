package com.example

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.test.core.app.ApplicationProvider
import com.example.data.pdf.PdfEncryptionDetector
import com.example.data.pdf.PdfRendererAdapter
import com.example.data.pdf.PdfSecurityEngine
import com.example.data.security.ProtectedPdfKeystoreStore
import com.example.data.security.ProtectedPdfPreferences
import com.example.data.security.ProtectedSessionManager
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProtectedPdfUnlockTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "protected_pdf_unit_tests_${System.nanoTime()}").apply { mkdirs() }
        PdfEncryptionDetector.clearCache()
        ProtectedPdfPreferences.resetForTesting()
        ProtectedSessionManager.lockNow()
        ProtectedSessionManager.setClockForTesting(null)
        ProtectedPdfKeystoreStore.clearAllCredentials(context)
        ProtectedPdfKeystoreStore.setBridgeForTesting(null)
    }

    @After
    fun tearDown() {
        ProtectedSessionManager.lockNow()
        ProtectedSessionManager.setClockForTesting(null)
        ProtectedPdfKeystoreStore.clearAllCredentials(context)
        ProtectedPdfKeystoreStore.setBridgeForTesting(null)
        tempDir.deleteRecursively()
    }

    private fun createPlainPdf(name: String, pages: Int = 2): File {
        val out = File(tempDir, name)
        PDDocument().use { doc ->
            repeat(pages) { doc.addPage(PDPage()) }
            doc.save(out)
        }
        return out
    }

    private fun sha256(file: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest()
    }

    @Test
    fun `detects unencrypted and AES-256 encrypted PDFs accurately`() = runBlocking {
        val plain = createPlainPdf("plain.pdf", pages = 1)
        val encrypted = File(tempDir, "locked.pdf")

        assertEquals(
            PdfEncryptionDetector.ProtectionStatus.UNENCRYPTED,
            PdfEncryptionDetector.detectProtection(context, plain)
        )
        assertFalse(PdfEncryptionDetector.probeLockedBadge(context, plain))

        val encRes = PdfSecurityEngine.encryptPdf(
            context = context,
            sourceFile = plain,
            outputFile = encrypted,
            userPassword = "  Pass! 123  ",
            permissions = PdfSecurityEngine.PermissionOptions(allowPrinting = false, allowCopying = false)
        )
        assertTrue(encRes.isSuccess)
        assertEquals(
            PdfEncryptionDetector.ProtectionStatus.PASSWORD_REQUIRED,
            PdfEncryptionDetector.detectProtection(context, encrypted)
        )
        assertTrue(PdfEncryptionDetector.probeLockedBadge(context, encrypted))
    }

    @Test
    fun `exact password with leading trailing spaces unlocks and wrong password fails cleanly`() = runBlocking {
        val plain = createPlainPdf("secret_src.pdf", pages = 3)
        val encrypted = File(tempDir, "secret.pdf")
        val exactPwd = "  S3cr3t P@ss!  "
        val origEnc = PdfSecurityEngine.encryptPdf(
            context = context,
            sourceFile = plain,
            outputFile = encrypted,
            userPassword = exactPwd,
            ownerPassword = "OwnerMaster#999",
            permissions = PdfSecurityEngine.PermissionOptions(
                allowPrinting = false,
                allowCopying = false,
                allowModifyAnnotations = false,
                allowFillInForms = false
            )
        )
        assertTrue(origEnc.isSuccess)
        val beforeHash = sha256(encrypted)

        // Trimmed version MUST fail
        val trimmedAttempt = PdfSecurityEngine.verifyPasswordAndInspect(context, encrypted, exactPwd.trim())
        assertTrue(trimmedAttempt.isFailure)
        assertTrue(trimmedAttempt.exceptionOrNull() is PdfSecurityEngine.PdfUnlockError.IncorrectPassword)

        // Exact password succeeds & preserves permissions
        val okAttempt = PdfSecurityEngine.verifyPasswordAndInspect(context, encrypted, exactPwd)
        assertTrue(okAttempt.isSuccess)
        val info = okAttempt.getOrThrow()
        assertEquals(3, info.pageCount)
        assertTrue(info.isEncrypted)
        assertFalse(info.permissions.canPrint)
        assertFalse(info.permissions.canExtractContent)
        assertTrue(info.permissions.permissionSummaryBadges().contains("No Copy"))
        assertTrue(info.permissions.permissionSummaryBadges().contains("No Print"))

        // Original encrypted PDF bytes untouched
        assertArrayEquals(beforeHash, sha256(encrypted))
    }

    @Test
    fun `all unlock error user messages omit raw paths and exception class names`() {
        val errors = listOf(
            PdfSecurityEngine.PdfUnlockError.IncorrectPassword,
            PdfSecurityEngine.PdfUnlockError.CorruptedPdf,
            PdfSecurityEngine.PdfUnlockError.UnsupportedEncryption,
            PdfSecurityEngine.PdfUnlockError.InsufficientStorage,
            PdfSecurityEngine.PdfUnlockError.MissingFile,
            PdfSecurityEngine.PdfUnlockError.ExpiredPermission,
            PdfSecurityEngine.PdfUnlockError.BiometricCanceled,
            PdfSecurityEngine.PdfUnlockError.BiometricLockout,
            PdfSecurityEngine.PdfUnlockError.KeystoreInvalidated,
            PdfSecurityEngine.PdfUnlockError.PasswordChanged,
            PdfSecurityEngine.PdfUnlockError.Interrupted,
            PdfSecurityEngine.PdfUnlockError.TempFileFailed
        )
        errors.forEach { err ->
            val msg = err.userMessage
            assertTrue("Message must be non-blank", msg.isNotBlank())
            assertFalse("Must not leak /data/ path: $msg", msg.contains("/data/"))
            assertFalse("Must not leak Exception class name: $msg", msg.contains("Exception"))
        }
    }

    @Test
    fun `keystore credential store encrypts round-trip and handles invalidation cleanly`() {
        var currentKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        ProtectedPdfKeystoreStore.setBridgeForTesting(object : ProtectedPdfKeystoreStore.KeystoreBridge {
            override fun getOrCreateSecretKey(): SecretKey = currentKey
            override fun recreateSecretKey(): SecretKey {
                currentKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                return currentKey
            }
            override fun getHardwareSecurityLevel(secretKey: SecretKey) =
                ProtectedPdfKeystoreStore.HardwareSecurityLevel.TEE
        })

        val docHash = ProtectedPdfKeystoreStore.computeDocKeyHash("/storage/emulated/0/Download/bank.pdf")
        assertFalse(docHash.contains("bank.pdf"))

        val encCipher = ProtectedPdfKeystoreStore.createEncryptCipher(context).getOrThrow()
        val exactPwd = "  KeepMe@2026!  "
        val saveRes = ProtectedPdfKeystoreStore.saveCredential(
            context = context,
            docKeyHash = docHash,
            displayLabel = "bank.pdf",
            exactPassword = exactPwd,
            authenticatedCipher = encCipher
        )
        assertTrue(saveRes.isSuccess)
        assertTrue(ProtectedPdfKeystoreStore.hasCredentialByHash(context, docHash))

        // Verify plaintext password is never persisted in SharedPreferences
        val rawPrefs = context.getSharedPreferences("protected_pdf_credentials", Context.MODE_PRIVATE).all.toString()
        assertFalse("Plaintext password must never exist in prefs", rawPrefs.contains(exactPwd))

        // Decrypt round-trip
        val decCipher = ProtectedPdfKeystoreStore.createDecryptCipher(context, docHash).getOrThrow()
        val recovered = ProtectedPdfKeystoreStore.decryptCredential(context, docHash, decCipher).getOrThrow()
        assertEquals(exactPwd, recovered)

        // Simulate biometric enrollment invalidating the Keystore key
        ProtectedPdfKeystoreStore.setBridgeForTesting(object : ProtectedPdfKeystoreStore.KeystoreBridge {
            override fun getOrCreateSecretKey(): SecretKey {
                throw KeyPermanentlyInvalidatedException("biometrics changed")
            }
            override fun recreateSecretKey(): SecretKey {
                currentKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                return currentKey
            }
            override fun getHardwareSecurityLevel(secretKey: SecretKey) =
                ProtectedPdfKeystoreStore.HardwareSecurityLevel.TEE
        })
        val invalidated = ProtectedPdfKeystoreStore.createDecryptCipher(context, docHash)
        assertTrue(invalidated.isFailure)
        assertTrue(invalidated.exceptionOrNull() is KeyPermanentlyInvalidatedException)
        assertFalse(ProtectedPdfKeystoreStore.hasCredentialByHash(context, docHash))
    }

    @Test
    fun `session manager enforces auto-lock timer, rotation grace, and temp file sweep`() {
        var fakeNow = 10_000L
        ProtectedSessionManager.setClockForTesting { fakeNow }
        ProtectedPdfPreferences.setAutoLockSeconds(context, 30)

        val tempFile = ProtectedSessionManager.createIsolatedSessionFile(context, "test")
        tempFile.writeText("%PDF-1.4\n%test")
        assertEquals(1, ProtectedSessionManager.getSessionStorageStats(context).fileCount)

        ProtectedSessionManager.startSession(
            docKey = "doc_key_1",
            originalPath = "/tmp/sample.pdf",
            displayTitle = "Sample",
            exactPassword = "pw",
            permissions = PdfSecurityEngine.PdfAccessPermissions(isEncrypted = true),
            renderTier = PdfRendererAdapter.RenderTier.LEGACY_SESSION_FILE,
            legacyTempFile = tempFile
        )

        // Configuration change (rotation) must NOT conceal or lock session
        ProtectedSessionManager.onAppBackgrounded(context, isChangingConfigurations = true)
        assertTrue(ProtectedSessionManager.isSessionActiveFor("doc_key_1"))
        assertFalse(ProtectedSessionManager.session.value!!.isConcealed)

        // Real backgrounding conceals immediately; returning before 30s keeps session
        ProtectedSessionManager.onAppBackgrounded(context, isChangingConfigurations = false)
        assertTrue(ProtectedSessionManager.session.value!!.isConcealed)
        fakeNow += 15_000L
        assertFalse(ProtectedSessionManager.onAppForegrounded(context))
        assertTrue(ProtectedSessionManager.isSessionActiveFor("doc_key_1"))
        assertFalse(ProtectedSessionManager.session.value!!.isConcealed)

        // Backgrounding longer than 30s locks & removes isolated temp file
        ProtectedSessionManager.onAppBackgrounded(context, isChangingConfigurations = false)
        fakeNow += 31_000L
        assertTrue(ProtectedSessionManager.onAppForegrounded(context))
        assertNull(ProtectedSessionManager.session.value)
        assertFalse(tempFile.exists())

        // Immediate mode locks on background
        ProtectedPdfPreferences.setAutoLockSeconds(context, 0)
        ProtectedSessionManager.startSession(
            docKey = "doc_key_2",
            originalPath = "/tmp/sample2.pdf",
            displayTitle = "Sample 2",
            exactPassword = "pw2",
            permissions = PdfSecurityEngine.PdfAccessPermissions(isEncrypted = true),
            renderTier = PdfRendererAdapter.RenderTier.NATIVE_API_35,
            legacyTempFile = null
        )
        ProtectedSessionManager.onAppBackgrounded(context, isChangingConfigurations = false)
        assertNull(ProtectedSessionManager.session.value)

        // Orphan sweep clears leftover files
        val orphan = ProtectedSessionManager.createIsolatedSessionFile(context, "orphan")
        orphan.writeText("leftover")
        assertEquals(1, ProtectedSessionManager.sweepOrphanedSessionFiles(context))
        assertEquals(0, ProtectedSessionManager.getSessionStorageStats(context).fileCount)
    }

    @Test
    fun `decryptToSessionFile rejects wrong password and writes no orphan temp file`() = runBlocking {
        val plain = createPlainPdf("sess_src.pdf", pages = 1)
        val encrypted = File(tempDir, "sess_enc.pdf")
        assertTrue(
            PdfSecurityEngine.encryptPdf(context, plain, encrypted, "RightPass!").isSuccess
        )

        val sessionOut = ProtectedSessionManager.createIsolatedSessionFile(context, "bad")
        // Robolectric defaults StatFs availableBytes to 0; simulate 400 MB free space.
        ShadowStatFs.registerStats(sessionOut.parentFile!!.absolutePath, 100_000, 100_000, 100_000)
        val failRes = PdfSecurityEngine.decryptToSessionFile(context, encrypted, "WrongPass!", sessionOut)
        assertTrue(
            "Expected failure but got success",
            failRes.isFailure
        )
        assertTrue(
            "Expected IncorrectPassword but got ${failRes.exceptionOrNull()}",
            failRes.exceptionOrNull() is PdfSecurityEngine.PdfUnlockError.IncorrectPassword
        )
        assertFalse(sessionOut.exists())
        assertEquals(0, ProtectedSessionManager.getSessionStorageStats(context).fileCount)
    }

    @Test
    fun `auto lock preferences clamp custom values safely`() {
        ProtectedPdfPreferences.setAutoLockSeconds(context, 2)
        assertEquals(5, ProtectedPdfPreferences.state.value.autoLockSeconds)
        ProtectedPdfPreferences.setAutoLockSeconds(context, 9999)
        assertEquals(1800, ProtectedPdfPreferences.state.value.autoLockSeconds)
        ProtectedPdfPreferences.setAutoLockSeconds(context, 0)
        assertEquals(0, ProtectedPdfPreferences.state.value.autoLockSeconds)
        assertEquals("Immediately", ProtectedPdfPreferences.state.value.autoLockLabel)
    }
}
