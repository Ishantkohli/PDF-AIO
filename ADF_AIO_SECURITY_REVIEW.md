# ADF AIO — Security & Privacy Review

## 1. Threat Model & Trust Boundaries
- **Execution Profile:** 100% offline-first document processor. Untrusted external inputs arrive only via Android Intents (`ACTION_VIEW`, `ACTION_SEND`), Storage Access Framework (`OpenDocument`), and Photo Picker (`PickVisualMedia`).
- **Sensitive Data:** User PDFs, handwritten/typed e-signatures, form entries, watermarks, and private vault files (Phase 2).

## 2. Phase 0–1 Security Controls & Findings
1. **File Magic & MIME Validation (`DocumentSignatureValidator`):** Rejects spoofed executables/archives (APK/ZIP/ELF) while robustly inspecting up to 1024 header bytes for `%PDF-` signatures and validating UTF plain-text imports.
2. **Filename & Path Traversal Defense (`StorageRenameCoordinator`):** Sanitizes user-supplied names (stripping `/`, `..`, `*`, `:`, control characters) before writing anywhere inside `filesDir` or cache staging.
3. **Zero Broad Storage Permissions (Play Policy Compliant):** Image picking for replacement pages and watermark logos strictly uses `ActivityResultContracts.PickVisualMedia` rather than `READ_EXTERNAL_STORAGE` / `READ_MEDIA_IMAGES`.
4. **Atomic File Replacement & Crash-Safe Working Copies:** Page Organization, Watermark, Page Numbering, AcroForm save/flatten, and Annotation exports write to isolated temporary files first and validate output integrity before committing or overwriting source files.
5. **Non-PKI E-Signature Transparency (Feature 3):** All signature creation/placement UI explicitly discloses that visual/drawn/typed signatures are non-cryptographic electronic markings and not CA PKI digital certificates.
6. **XFA Form Integrity Notice (Feature 4):** Encounters with dynamic XFA forms show a clear read-only notice rather than silently corrupting unsupported XML form packets.
7. **Baseline Security Defect Resolved (Phase 0):** Hardened `PdfRendererManager` and `PdfExportEngine.getPdfPageCountFromUri` against native `Throwable` failures (releasing `PdfRenderer` and `ParcelFileDescriptor` resources in `finally`/catch paths without leaking file descriptors).

## 3. Phase 2 Security Controls & Hardening (Completed)
1. **Hardware Keystore Private Document Vault (`VaultCryptoEngine`, `BiometricAuthHelper`, `PrivateVaultScreen`):**
   - Encrypts vaulted PDFs at rest using Android Keystore AES-256-GCM (`ADFV1` envelope + unique random 12-byte GCM IV per blob).
   - Gates unlock via `BiometricPrompt` (`BIOMETRIC_STRONG | BIOMETRIC_WEAK | DEVICE_CREDENTIAL`).
   - Enforces configurable auto-lock (`0s` immediate, `60s`, `300s`), decrypts only into ephemeral cache files for viewing, wipes plaintext cache on lock/background/navigate-away/`onCleared`, and zeroes deleted ciphertext blobs before unlinking.
2. **Info Dictionary & XMP Privacy Scrubber (`PdfSecurityEngine`):**
   - Inspects Info keys, Dates, Creator, Producer, and safely parses XML/XMP fields (`parseXmpFieldsSafe`) without external entity expansion.
   - `scrubAllMetadata(...)` atomically clears Info entries and removes the XMP metadata catalog stream, verifying clean output before committing.
3. **Granular PDF Permissions & Encryption (`PdfSecurityEngine`, `SecurityAndMetadataTab`):**
   - Supports independent `AccessPermission` flags (`canPrint`, `canPrintFaithful`, `canExtractContent`, `canExtractForAccessibility`, `canModify`, `canModifyAnnotations`, `canFillInForm`, `canAssembleDocument`) alongside Owner/User passwords and `inspectPdfSecurity(...)` state badges.
4. **Search-and-Redact & Pre-Redaction Security Audit (`PdfRedactionEngine`, `SearchAndRedactDialog`):**
   - Scans target text/regex/PII presets (`EMAIL`, `PHONE`, `SSN_TAX_ID`, `CARD_NUMBER`), presents `auditPendingRedactions` summary before commit, rasterizes redacted pages to permanently destroy underlying glyphs, scrubs Info/XMP metadata, and verifies unrecoverable text snippets.
