# ADF AIO — Architecture & Technical Plan

## 1. Guiding Principles
- **100% Offline & Privacy-First:** Zero network telemetry, zero analytics SDKs, zero cloud uploads.
- **Additive Evolution:** Enhance existing Room DAOs, `PdfViewModel`, Compose screens, and PDFBox engines rather than rewriting working code.
- **Lossless Vector Priority:** Use Apache `pdfbox-android` (`2.0.27.0`) (`PDDocument`, `PDPageTree`, `PDPageContentStream`, `PDExtendedGraphicsState`, `PDAcroForm`, `PDAnnotation`) as the primary engine for structural edits, watermarking, page numbering, annotations, and interactive forms—falling back cleanly to bitmap rendering only when encrypted/XFA/image slots require it.
- **Safe Working Copy Semantics:** Write mutations into isolated cache working files and commit via atomic replace only after output validation (`exists() && length() > 0 && pageCount > 0`).

## 2. Phase 0–1 Shared Infrastructure (`com.example.data.pdf`)
- **`PdfPageRangeParser`:** Canonical 1-based range expression parser (`"1-3, 5, 7-end"`) shared across Organizer, Split, Watermark, Page Numbering, and External PDF Page Insertion.
- **`PdfBoxVectorEngine`:**
  - *Vector Organizer (`organizePagesVector` / `organizeSlotsVector`):* Imports pages via `PDDocument.importPage(srcPage)` preserving selectable vector text, fonts, hyperlinks, and native page sizes while updating `page.rotation = (page.rotation + deltaDegrees) % 360`. Supports blank pages, vector lined notes pages, and multi-page import from external `Uri`/library PDFs.
  - *Vector Watermark (`stampWatermarkVector`):* Uses `PDPageContentStream.AppendMode.APPEND` + `PDExtendedGraphicsState` alpha + center/corner presets + angle matrix + `PdfPageRangeParser`.
  - *Annotation Export (`exportAnnotatedPdfVector` / `PdfExportEngine.exportAnnotatedPdf`):* Supports both editable vector PDFBox export and flattened bitmap archival export including geometric shapes (`RECTANGLE`, `CIRCLE`, `ARROW`), rotated signatures, printed name + date stamps, sticky notes, whiteout, and stamps.
- **`PdfPageNumberingEngine`:** Lossless vector header/footer page numbering (Left/Center/Right) with `1 / I / i / A / a` formats, start number, prefix/suffix, custom page ranges, skip-first-page option, CropBox/MediaBox centering, and `page.rotation` awareness.
- **`PdfAcroFormEngine`:** Native `PDAcroForm` parser, validator, editor, resetter, and flattener:
  - Inspects `PDTextField`, `PDCheckBox`, `PDRadioButton`, `PDChoice` (`PDComboBox` / `PDListBox`), widget normalized top-left Compose rects `[0..1]` adjusted for CropBox & page rotation, and flags `acroForm.hasXFA()` read-only forms honestly.
  - Default save writes modified field values cleanly inside `PDAcroForm` and refreshes appearances while keeping interactive editability; optional **Flatten PDF** calls `acroForm.flatten()`.

## 3. Coordinate Normalization Contract
- All Compose canvas overlays map pointers inside `fittedRect` (`computeFittedPageRect`) to `[0..1]` normalized top-left coordinates.
- PDFBox writeback converts normalized top-left `(x, y, w, h)` relative to the effective visible CropBox/MediaBox and page rotation (`0 / 90 / 180 / 270`) into PDF bottom-left user-space coordinates so placements stay pixel-locked across zoom, scroll, and page orientation.

## 4. Phase 2 Security, Vault & Comparison Architecture (`com.example.data.*`)
- **`VaultCryptoEngine` & `BiometricAuthHelper` (`com.example.data.vault`):**
  - Envelope encryption (`ADFV1` header + 12-byte GCM IV + AES-256-GCM ciphertext) backed by Android Keystore (`AES/GCM/NoPadding`, fallback-safe test cipher provider for JVM unit/Robolectric tests).
  - `BiometricAuthHelper` gates unlock via `BIOMETRIC_STRONG | BIOMETRIC_WEAK | DEVICE_CREDENTIAL` on supported hardware/PIN setups.
  - `PrivateVaultScreen` & `PdfViewModel` maintain configurable auto-lock timeouts (`0s` immediate, `60s`, `300s`), decrypt only into an ephemeral preview cache file, and wipe plaintext caches + zero-overwrite deleted vault blobs on lock/background/navigate-away/`onCleared`.
- **`PdfSecurityEngine`:** Extended with granular `PermissionOptions` (`AccessPermission` for printing, faithful printing, copying, accessibility extraction, modifying content/annotations, filling forms, and document assembly), `inspectPdfSecurity(...)` state snapshot, safe XMP parsing (`parseXmpFieldsSafe`), and atomic `scrubAllMetadata(...)` clearing Info + XMP packets.
- **`PdfRedactionEngine`:** Adds `SearchAndRedactDialog` pattern/text/regex scanning (`CUSTOM_TEXT`, `REGEX`, `EMAIL`, `PHONE`, `SSN_TAX_ID`, `CARD_NUMBER`) powered by `PdfTextLayoutEngine`, pre-redaction `auditPendingRedactions` verification, and unrecoverable rasterized redaction + metadata scrub.
- **`MyersDiff` & `PdfDiffScreen`:** Computes cross-page change summaries (`computePerPageSummary`), supports synchronized Side-by-Side & Pixel Visual zoom (`0.75x–3.0x`) + threshold slider (`8..64`), and exports reports in both Markdown and searchable vector PDF via Apache `pdfbox-android` (`generateComparisonPdfReport`, `sanitizeWinAnsi`, atomic `.tmp` replace).

## 5. Room Migration Path
- **Phase 1 (`version = 2`):** Reused existing `AnnotationEntity` (`pointsJson`, `posX`, `posY`, `width`, `height`, `strokeWidth`, `colorHex`, `opacity`, `textContent`, `extraData`) with backward-compatible JSON payloads (`extraData`).
- **Phase 2 (Current — `version = 3`):** Non-destructive `MIGRATION_2_3` adding `vault_documents` (`VaultDocumentEntity` indexed for encrypted blob paths, original filenames, byte sizes, page counts, and timestamps) without touching `documents`, `annotations`, `bookmarks`, or `signatures`.
- **Phase 4 (`version = 4`):** Non-destructive `Migration(3, 4)` adding `document_search_fts` / `recovery_checkpoints` / `saved_queries`.
