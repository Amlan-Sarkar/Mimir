<div align="center">

<img src="assets/logo_banner.png" width="560" alt="Mimir Logo">

# Mimir

> **Understand everything.**  
> Give it information. Get understanding.

[![Latest Release](https://img.shields.io/badge/Release-v1.1.0-8b5cf6.svg?style=flat-square)](https://github.com/Amlan-Sarkar/Mimir/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-38bdf8.svg?style=flat-square)](LICENSE)
[![Platform: Windows](https://img.shields.io/badge/Windows-10%20%7C%2011-0078d4.svg?style=flat-square&logo=windows)](https://github.com/Amlan-Sarkar/Mimir/releases/tag/v1.1.0)
[![Platform: Android](https://img.shields.io/badge/Android-7.0%2B-3ddc84.svg?style=flat-square&logo=android)](https://github.com/Amlan-Sarkar/Mimir/releases/tag/v1.1.0)
[![Execution: Local-First](https://img.shields.io/badge/Privacy-Local--First-10b981.svg?style=flat-square)](#core-architecture-local-first--hybrid-ai)

[**Download**](#download-or-run) · [**Core Architecture**](#core-architecture-local-first--hybrid-ai) · [**Capabilities**](#core-capabilities-v100) · [**Project Structure**](#project-structure)

</div>

Mimir is a local-first intelligent understanding desktop application built with **FastAPI + SQLite FTS5 + Hybrid Semantic Retrieval & AI**. It turns voice sessions, audio recordings, documents, spreadsheets, images, web links, and pasted thoughts into structured notes, decisions, highlights, citations, and actionable tasks.

---

## Core Architecture (Local-First & Hybrid AI)

- **Local Vault Storage:** SQLite + `FTS5` (`unicode61`) + `256`-dim semantic embeddings (`item_embeddings`) stored locally (`%LOCALAPPDATA%\Mimir\data\mimir_vault.db` in the packaged desktop app, or `data/mimir_vault.db` when run from source). Strictly separates **immutable original inputs**, **extracted text/transcripts**, **AI structured outputs**, and **user-editable notes**.
- **Works Zero-Cost Out of the Box:** Built-in offline heuristic understanding engine extracts topics, summaries, key highlights, decisions, questions, entities (people/dates/figures), and tasks with deadlines + source quotes — alongside local **PDF** (`pypdf` + scanned-page OCR), **Image OCR** (`RapidOCR` ONNX zero-config fallback, with automatic `pytesseract` priority when Tesseract OCR is installed), and **Audio transcription** (`FFmpeg` via `imageio-ffmpeg` + `faster-whisper`).
- **Pluggable AI Backends:** Switch seamlessly inside **AI & Vault Settings** between:
  - **Offline Heuristic Engine** (100% local, zero API keys)
  - **Local Ollama** (`llama3.2`, etc.)
  - **Google Gemini API** (BYOK, including Vision on uploaded images & audio transcription)
  - **OpenAI API** (BYOK, including Vision on uploaded images & Whisper audio transcription)

---

## Core Capabilities (`v1.1.0`)

1. **Home:** Live metrics (`Knowledge Items`, `Voice & Audio Sessions`, `Pending Actions`, `Decisions`), pending action snapshots, and recent sessions.
2. **Capture:**
   - **Live Microphone Intelligence & Offline Fallback:** Browser `SpeechRecognition` live dictation with pause/resume + cross-browser `MediaRecorder` → `faster-whisper` audio capture.
   - **Universal Input:** Multi-file drag-and-drop (`PDF`, `DOCX`, `PPTX`, `XLSX`, `CSV`, `TXT`/`MD`, Images via `pytesseract`/`RapidOCR`, Audio `.mp3`/`.wav`/`.m4a`/`.aac`/`.ogg`/`.opus`/`.flac`/`.webm` via `FFmpeg`/`faster-whisper`), URL fetching, and pasted text/chat exports.
3. **Library & Collections:** Hybrid retrieval (**SQLite FTS5 + semantic vectors fused via Reciprocal Rank Fusion**), collections, **Connected Knowledge** cross-links, 4-tab inspector with verbatim quote highlighting, and `.md` export.
4. **Tasks:** Inline task editing, duplicate task merging (`POST /api/tasks/merge`), priority & status tracking, and **Trace to Source** jump directly to the extracted quote.
5. **Ask AI & Portability:** Collection-scoped cross-document reasoning, conflict/numeric discrepancy detection, persisted Ask history, live engine capability diagnostics (`/api/health`), and two-way deduplicated JSON vault export/restore.

---

## Download or Run

### Windows Desktop & Android (`v1.1.0`)

| Package | Platform / Format | Direct Download (`v1.1.0`) | Latest Mirror |
| :--- | :--- | :--- | :--- |
| **Mimir for Android** | Signed `.apk` (`Android 7.0+`) | [**Download Mimir-Android.apk**](https://github.com/Amlan-Sarkar/Mimir/releases/download/v1.1.0/Mimir-Android.apk) | [Latest APK Mirror](https://github.com/Amlan-Sarkar/Mimir/releases/latest/download/Mimir-Android.apk) |
| **Mimir Setup** *(Recommended)* | Windows `.exe` Installer | [**Download Mimir-Setup.exe**](https://github.com/Amlan-Sarkar/Mimir/releases/download/v1.1.0/Mimir-Setup.exe) | [Latest Installer Mirror](https://github.com/Amlan-Sarkar/Mimir/releases/latest/download/Mimir-Setup.exe) |
| **Mimir Portable** | Windows Standalone `.zip` | [**Download Mimir-Windows-x64.zip**](https://github.com/Amlan-Sarkar/Mimir/releases/download/v1.1.0/Mimir-Windows-x64.zip) | [Latest ZIP Mirror](https://github.com/Amlan-Sarkar/Mimir/releases/latest/download/Mimir-Windows-x64.zip) |
| **Checksums** | `SHA256SUMS.txt` | [**Verify Hashes**](https://github.com/Amlan-Sarkar/Mimir/releases/download/v1.1.0/SHA256SUMS.txt) | — |

### Run from Source

```sh
pip install -r requirements.txt
python app.py
```

- **Launch options:** `python app.py` opens a native desktop `PyWebView` window (falling back to browser if needed); pass `--browser` to open in your default browser, `--headless` for API-only mode, or run `start.bat` on Windows to wait on `/api/health` (`http://127.0.0.1:8765`) before opening the browser.

### Running Tests

```sh
python -m unittest discover -s tests -v
```

---

## Project Structure

```text
Mimir/
├── .github/workflows/
│   ├── ci.yml                     # Desktop pytest/unittest + Android APK & unit tests
│   └── release.yml                # Windows Setup/ZIP + Android APK + SHA256SUMS
├── android/                       # Standalone native Kotlin + Jetpack Compose Android app
│   └── app/src/main/java/com/mimir/app/
│       ├── data/                  # Local SQLite FTS5/FTS4 + vector embeddings database
│       ├── engine/                # Offline NLP, RRF search, OCR, PDF, Office & BYOK AI
│       ├── voice/                 # SpeechRecognizer dictation & .m4a MediaRecorder
│       └── ui/                    # 5-screen Material 3 Compose UI + Settings sheet
├── assets/                        # App icons (logo.png, logo_banner.png, Mimir.ico, splash.png)
├── backend/
│   ├── app.py                     # FastAPI routes, file uploads, collections, tasks, backup
│   ├── database.py                # SQLite + FTS5 + item_embeddings, collections & merge logic
│   ├── embeddings.py              # 256-dim local subword/concept vectors & RRF fusion
│   ├── ingestor.py                # PDF, DOCX, PPTX, XLSX, CSV, URL, OCR & FFmpeg/Whisper audio
│   └── intelligence.py            # Offline extractor, Gemini/OpenAI/Ollama hybrid AI & Ask AI
├── web/                           # Vanilla HTML/CSS/JS 5-view UI + favicon/logo assets
├── tests/test_mimir.py            # End-to-end API, OCR, WAV, RRF search & restore tests
├── app.py                         # Native PyWebView window launcher + splash handoff
├── installer.iss                  # Non-admin Inno Setup 6 Windows installer definition
└── start.bat                      # Windows browser-mode launcher with health wait
```

---

## License

Released under the [MIT License](LICENSE).
