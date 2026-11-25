# ADF AIO — Test Execution Report

## Phase 0 Baseline Run (Prior to Code Changes)
- **Command:** `gradle :app:testDebugUnitTest --console=plain`
- **Observed Result:** `65 tests completed, 1 failed`
- **Failing Test:** `AuditRegressionTests > pdfViewModel_handlesSharedTextStateInvalidImportSignatureStampAndDelete`
- **Root Cause:** Under Robolectric `@Config(sdk = [36])`, instantiating `android.graphics.pdf.PdfRenderer` on the synthetic `"%PDF-1.4\n"` fixture threw `java.lang.NoSuchMethodError: 'long java.io.FileDescriptor.getOwnerId$()'` (`Error`, not `Exception`), bypassing `catch (e: Exception)` in `PdfRendererManager` and `PdfViewModel.openDocument`.

## Phase 1 Verification Run
- **Command:** `gradle :app:testDebugUnitTest --console=plain`
- **Compile Verification:** `compile_applet` **PASSED**
- **Observed Test Result:** **74 tests completed, 74 passed, 0 failed, 0 skipped** (BUILD SUCCESSFUL)
- **Breakdown by Test Suite:**
  - `com.example.AuditRegressionTests`: **12 / 12 passed** (baseline `pdfViewModel_handlesSharedTextStateInvalidImportSignatureStampAndDelete` failure resolved)
  - `com.example.Phase1FeaturesTest`: **9 / 9 passed** (covers `PdfPageRangeParser`, `PdfBoxVectorEngine` coordinate transforms / organize / editable & flattened annotations / vector watermark, `PdfPageNumberingEngine`, `PdfAcroFormEngine` inspect / save editable / reset / flatten / XFA detection, `PageNumberingDialog`, and `FormFillOverlay` XFA read-only + standard AcroForm Save Editable / Flatten callbacks)
  - `com.example.LegalAndFeedbackTest`: **13 / 13 passed**
  - `com.example.ExampleRobolectricTest`: **7 / 7 passed**
  - `com.example.ExampleUnitTest`: **7 / 7 passed**
  - `com.example.OverhaulVerificationTest`: **7 / 7 passed**
  - `com.example.ConversionHubAndAccessibilityTest`: **6 / 6 passed**
  - `com.example.PdfLayoutRenameShareTest`: **5 / 5 passed**
  - `com.example.EnginesAndEdgeDetectorTest`: **4 / 4 passed**
  - `com.example.RedactionSecurityMigrationTest`: **4 / 4 passed**

## Phase 2 Verification Run
- **Command:** `gradle :app:testDebugUnitTest --console=plain`
- **Compile Verification:** `compile_applet` **PASSED**
- **Observed Test Result:** **83 tests completed, 83 passed, 0 failed, 0 skipped** (BUILD SUCCESSFUL)
- **Breakdown by Test Suite (11 suites):**
  - `com.example.AuditRegressionTests`: **12 / 12 passed**
  - `com.example.ConversionHubAndAccessibilityTest`: **6 / 6 passed**
  - `com.example.EnginesAndEdgeDetectorTest`: **4 / 4 passed**
  - `com.example.ExampleRobolectricTest`: **7 / 7 passed**
  - `com.example.ExampleUnitTest`: **7 / 7 passed**
  - `com.example.LegalAndFeedbackTest`: **13 / 13 passed**
  - `com.example.OverhaulVerificationTest`: **7 / 7 passed**
  - `com.example.PdfLayoutRenameShareTest`: **5 / 5 passed**
  - `com.example.Phase1FeaturesTest`: **9 / 9 passed**
  - `com.example.Phase2FeaturesTest`: **9 / 9 passed** (covers `VaultCryptoEngine` AES-GCM round-trip & tamper rejection, `roomMigration2To3_preservesDocumentsAndCreatesVaultTable`, `PdfSecurityEngine` granular `AccessPermission` & `scrubAllMetadata` XMP/Info wipe, `PdfRedactionEngine` pattern scan + Pre-Redaction Audit, `MyersDiff` per-page summary + threshold + PDFBox vector comparison report generation, and Robolectric Compose UI tests for `PrivateVaultScreen`, `SecurityAndMetadataTab`, `SearchAndRedactDialog`, and `PdfDiffScreen`)
  - `com.example.RedactionSecurityMigrationTest`: **4 / 4 passed**
