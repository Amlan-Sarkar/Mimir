# Changelog

All notable releases of Mimir are documented here.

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
