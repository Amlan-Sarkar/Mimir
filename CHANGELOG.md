# Changelog

All notable releases of Mimir are documented here.

## [1.1.0]

- **Native Android Edition (`Mimir/android/` — Kotlin + Jetpack Compose):**
  - Added standalone `com.mimir.app` Android app (`minSdk 24`, `targetSdk 34`) featuring 5 native screens (**Home**, **Capture**, **Library**, **Tasks**, **Ask AI**) and Material 3 obsidian + Cyan-to-Violet Ribbon branding.
  - On-device **SQLite FTS5/FTS4 + 256-dim semantic RRF search**, pure-Kotlin offline task/decision/entity/question extractor, cross-document conflict analysis, collections graph, inline task edit & duplicate merge, and **Trace to Source** quote highlighting.
  - Added **Google ML Kit OCR (Latin + Devanagari)**, **PdfBox-Android + PdfRenderer OCR** PDF extraction, pure-Kotlin **DOCX / PPTX / XLSX / CSV** parsers, **Android Share Sheet receiver** (`ACTION_SEND` / `ACTION_SEND_MULTIPLE` for text, URLs, images, PDFs, audio), live dictation + `.m4a` audio capture, **Gemini / OpenAI / Ollama BYOK**, and two-way `mimir-vault-v1` backup sync with Windows Desktop.
  - Added signed `Mimir-Android.apk` CI & dual-platform GitHub Release pipeline.

## [1.0.0]

- **Official Mimir Desktop Edition (`Windows x64`):**
  - Branded **Mimir** visual identity (`logo.png`, multi-resolution `Mimir.ico`, and high-DPI startup `splash.png`) with all alpha labels removed.
  - Added native **PyWebView desktop window** launcher ([app.py](app.py)) with automatic port selection, persistent `%LOCALAPPDATA%\Mimir\data\mimir_vault.db` storage, and bundled FFmpeg + offline engines.
  - Packaged as per-user **`Mimir-Setup.exe`** (Inno Setup 6) and **`Mimir-Windows-x64.zip`** with `SHA256SUMS.txt` verification.
- **Hybrid Semantic Retrieval & Universal Input:**
  - **SQLite FTS5 + 256-dim semantic vectors** fused via Reciprocal Rank Fusion (`RRF`) for synonym and concept retrieval across Library and Ask AI.
  - **Offline PDF + Image OCR** (`pypdf` + `pytesseract` / `RapidOCR` ONNX fallback) and **Audio Transcription** (`.mp3`, `.wav`, `.m4a`, `.aac`, `.ogg`, `.flac`, `.webm` via `FFmpeg` + `faster-whisper` or BYOK Gemini/OpenAI).
  - Cross-browser offline **Live Microphone** `MediaRecorder` → Whisper fallback alongside live browser dictation.
- **Connected Knowledge, Collections, Tasks & Portability:**
  - Custom Collections, **Connected Knowledge** similarity graph, scoped **Ask AI** with persistent history, inline task editing, duplicate task merging, **Trace** verbatim quote highlighting, live capability diagnostics, and two-way JSON vault export/restore.
