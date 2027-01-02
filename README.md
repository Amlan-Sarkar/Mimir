<div align="center">

<img src="assets/logo_banner.png" width="560" alt="Mimir Logo">

# Mimir

> **Understand everything.**  
> Give it information. Get understanding.

[![Latest Release](https://img.shields.io/badge/Release-v1.0.0-8b5cf6.svg?style=flat-square)](https://github.com/Amlan-Sarkar/Mimir/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-38bdf8.svg?style=flat-square)](LICENSE)
[![Platform: Windows](https://img.shields.io/badge/Windows-10%20%7C%2011-0078d4.svg?style=flat-square&logo=windows)](https://github.com/Amlan-Sarkar/Mimir/releases)
[![Execution: Local-First](https://img.shields.io/badge/Privacy-Local--First-10b981.svg?style=flat-square)](https://github.com/Amlan-Sarkar/Mimir)

</div>

Mimir is a local-first intelligent understanding desktop application built with **FastAPI + SQLite FTS5 + Hybrid Semantic Retrieval & AI**. It turns voice sessions, audio recordings, documents, spreadsheets, images, web links, and pasted thoughts into structured notes, decisions, highlights, citations, and actionable tasks.

---

## Core Architecture (Local-First & Hybrid AI)

- **Local Storage:** SQLite + `FTS5` (`unicode61`) in `data/mimir_vault.db`, strictly separating **immutable original inputs**, **extracted text/transcripts**, **AI structured outputs**, and **user-editable notes**.
- **Works Zero-Cost Out of the Box:** Built-in offline heuristic understanding engine extracts topics, summaries, key highlights, decisions, questions, entities (people/dates/figures), and tasks with deadlines + source quotes — plus local **PDF** (`pypdf`), **Image OCR** (`pytesseract` + `RapidOCR` ONNX fallback), and **Audio transcription** (`FFmpeg` + `faster-whisper`) pipelines.
- **Pluggable AI Backends:** Switch seamlessly inside **AI & Vault Settings** between:
  - **Offline Heuristic Engine** (100% local, zero API keys)
  - **Local Ollama** (`llama3.2`, etc.)
  - **Google Gemini API** (BYOK, including Vision on uploaded images & audio transcription)
  - **OpenAI API** (BYOK, including Vision on uploaded images & Whisper audio transcription)

---

## Core Capabilities (`v1.0.0`)

1. **Home:** Live metrics (`Knowledge Items`, `Voice & Audio Sessions`, `Pending Actions`, `Decisions`), pending action snapshots, and recent sessions.
2. **Capture:**
   - **Live Microphone Intelligence & Offline Fallback:** Browser `SpeechRecognition` live dictation with pause/resume + cross-browser `MediaRecorder` → `faster-whisper` audio capture.
   - **Universal Input:** Multi-file drag-and-drop (`PDF` + scanned-page OCR, `DOCX`, `PPTX`, `XLSX`, `CSV`, `TXT`/`MD`, Images via `pytesseract`/`RapidOCR`, Audio `.mp3`/`.wav`/`.m4a`/`.ogg`/`.flac` via `FFmpeg`/`faster-whisper`), URL fetching, and pasted text/chat exports.
3. **Library & Collections:** Hybrid retrieval (**SQLite FTS5 + 256-dim semantic vectors via Reciprocal Rank Fusion**), collections, Connected Knowledge cross-links, 4-tab inspector with verbatim quote highlighting, and `.md` export.
4. **Tasks:** Inline task editing, duplicate task merging, priority & status tracking, and **Trace to Source** jump to the exact quote.
5. **Ask AI & Portability:** Scoped cross-document reasoning, conflict detection, persisted Ask history, live engine capability diagnostics, and two-way JSON vault export/restore.

---

## Download or Run

- **Windows Desktop Installer (Recommended):** Download **`Mimir-Setup.exe`** or portable **`Mimir-Windows-x64.zip`** from [**GitHub Releases**](https://github.com/Amlan-Sarkar/Mimir/releases/tag/v1.0.0).
- **Run from Source:**

```sh
pip install -r requirements.txt
python app.py
```

Or run `start.bat` on Windows to open in your browser (`http://127.0.0.1:8765`).

### Running Tests

```sh
python -m unittest discover -s tests -v
```
