# ADF AIO — Phased Implementation Roadmap

## Milestone Gate Policy
Each phase is compiled cleanly, verified via automated JVM + Robolectric tests, and documented honestly before advancing.

---

### Phase 0 — Audit, Baseline Stabilization & Core Architecture *(Completed)*
- Completed full codebase audit (`ADF_AIO_FEATURE_AUDIT.md`) & Room/PDFBox architecture plan (`ADF_AIO_ARCHITECTURE_PLAN.md`).
- Resolved baseline Robolectric SDK 36 `PdfRenderer` `NoSuchMethodError` crash in `PdfRendererManager`, `PdfViewModel`, and `PdfExportEngine`.
- Created shared core infrastructure: `PdfPageRangeParser`, `PdfBoxVectorEngine`, `PdfPageNumberingEngine`, and `PdfAcroFormEngine`.

### Phase 1 — Core PDF Editing & Form Infrastructure *(Completed & Verified — 74/74 tests)*
1. **Feature 1 — Advanced PDF Page Organizer:** Vector lossless save + bitmap fallback, Undo/Redo history stack, CW +90° & CCW -90° rotation, Move-to-Page-N, always-visible Select All/Deselect All, multi-page/custom-range Insert from PDF, Duplicate, Extract Lossless, atomic Overwrite vs Save Copy choice.
2. **Feature 2 — PDF Annotation Studio:** Geometric shapes (`RECTANGLE`, `CIRCLE`, `ARROW`), unified color/stroke/opacity/text-size controls, interactive tap-to-select, drag-to-move, resize, & delete for markups, shapes, notes, stamps, whiteout, editable PDFBox vector save + flattened archival export.
3. **Feature 3 — Electronic Signature:** Free rotation, resize, drag-reposition, optional Date Stamp & Printed Name fields, multi-signature placement Done flow, explicit non-PKI visual disclosure, Save Editable vs Export Flattened Signatures copy.
4. **Feature 4 — PDF Form Filler:** Native `PDAcroForm` detection (`PDTextField`, `PDCheckBox`, `PDRadioButton`, `PDChoice`), XFA read-only warning notice, confirmation Reset Form, default Editable PDF save + optional Flatten PDF export, freeform placement fallback for flat PDFs.
5. **Feature 26 — Watermark & Page Numbering:** Lossless vector watermark stamping with custom page range (`"1-3, 5"`), font size slider, position presets; complete Header/Footer L/C/R vector Page Numbering engine & dialog (`1 / I / i / A / a`, start#, prefix/suffix, range, skip first page, live preview).

### Phase 2 — Security, Privacy Vault & Rich PDF Comparison *(Completed & Verified — 83/83 tests)*
- **Feature 16:** Hardware Keystore AES-256-GCM Private Document Vault (`BiometricPrompt` + `DEVICE_CREDENTIAL` fallback), Room v3 `vault_documents` + `MIGRATION_2_3`, auto-lock timeout (`0`/`60`/`300s`), ephemeral cache wipe, and overwrite-before-delete.
- **Feature 17:** Granular Owner/User Permissions Lock (`AccessPermission`) & Security Inspector card (`SecurityAndMetadataTab`).
- **Feature 18:** Full Metadata & XMP Viewer (`parseXmpFieldsSafe`) + verified One-Tap Privacy Scrubber (`scrubAllMetadata`).
- **Feature 5:** Enhanced Permanent Redaction + Search-and-Redact pattern/regex dialog (`SearchAndRedactDialog`) & Pre-Redaction Security Audit (`auditPendingRedactions`).
- **Feature 25:** Synchronized Rich PDF Diff (`0.75x–3.0x` synchronized zoom, threshold slider `8..64`, changed-page jump chips) & dual PDF/Markdown report export (`MyersDiff.generateComparisonPdfReport`).

### Phase 3 — Smart Scanner & Bundled Offline OCR *(Next Milestone)*
- **Features 6, 7, 8, 9, 10, 11:** Multi-page batch scan queue, multi-signal perspective warp & image filters, camera rotation/zoom coordinate mapping, auto-capture stability & torch, bundled offline ML Kit Searchable PDF OCR (Latin/Devanagari), ID Card 2-Side Composite Mode, and Book/Curve Dewarp Mode.

### Phase 4 — Intelligence, Indexing, Navigation & Recovery *(Subsequent Milestone)*
- **Features 12, 13, 19, 23:** Cross-document Room FTS4/FTS5 search index, native PDF Outline/TOC viewer, WorkManager crash-recovery checkpoints, enhanced continuous TTS Read Aloud.

### Phase 5 — UI/UX, Themes, Dashboard & Adaptive Multi-Form-Factor *(Subsequent Milestone)*
- **Features 20, 21, 22, 24:** True Daylight Light, System Default & Accent Color Picker alongside existing 6 Glass themes, Customizable Home Dashboard, Android App Shortcuts & Home Widget, Foldable/Tablet Navigation Rail & List-Detail layouts.

### Phase 6 — Accessibility Checker, Zero-Leak QA & Release Benchmark *(Final Milestone)*
- **Features 14, 15, 27:** Local PDF Accessibility Checker, automated Zero-Leak / Permission QA checks, final release benchmarks & documentation closure.
