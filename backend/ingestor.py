from __future__ import annotations

import asyncio
import base64
import csv
import html
import io
import os
import re
import shutil
import subprocess
import tempfile
import wave
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Optional

import httpx
from PIL import Image


AUDIO_EXTENSIONS = (".mp3", ".wav", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".webm")
AUDIO_MIME_MAP = {
    ".mp3": "audio/mpeg",
    ".wav": "audio/wav",
    ".m4a": "audio/mp4",
    ".aac": "audio/aac",
    ".ogg": "audio/ogg",
    ".opus": "audio/opus",
    ".flac": "audio/flac",
    ".webm": "audio/webm",
}

_RAPID_OCR_INSTANCE = None
_WHISPER_MODEL_INSTANCE = None


@dataclass
class IngestedContent:
    suggested_title: str
    input_kind: str
    original_input: str
    extracted_text: str
    source_ref: str
    image_base64: Optional[str] = None
    image_mime: Optional[str] = None
    audio_base64: Optional[str] = None
    audio_mime: Optional[str] = None
    processing_engine: Optional[str] = None


def extract_from_bytes(filename: str, content: bytes, content_type: str = "") -> IngestedContent:
    """Auto-detect file format (PDF, DOCX, PPTX, XLSX, CSV, TXT/MD, Image) and extract text."""
    lower = filename.lower()
    stem = filename.rsplit(".", 1)[0].replace("_", " ").replace("-", " ").strip() or "Uploaded Item"

    if lower.endswith((".txt", ".md", ".markdown", ".json", ".log")):
        text = content.decode("utf-8", errors="replace").strip()
        kind = "conversation" if _looks_like_transcript(text) else "document"
        return IngestedContent(stem, kind, text, text, filename)

    if lower.endswith(".csv"):
        text = _parse_csv_bytes(content)
        return IngestedContent(stem, "spreadsheet", text, text, filename)

    if lower.endswith(".xlsx"):
        text = _parse_xlsx_bytes(content)
        return IngestedContent(stem, "spreadsheet", f"[XLSX file: {filename}]", text, filename)

    if lower.endswith(".docx"):
        text = _parse_docx_bytes(content)
        return IngestedContent(stem, "document", f"[DOCX file: {filename}]", text, filename)

    if lower.endswith(".pptx"):
        text = _parse_pptx_bytes(content)
        return IngestedContent(stem, "document", f"[PPTX file: {filename}]", text, filename)

    if lower.endswith(".pdf") or content_type == "application/pdf":
        text = _parse_pdf_bytes(content, filename)
        return IngestedContent(stem, "document", f"[PDF file: {filename}]", text, filename)

    if lower.endswith((".png", ".jpg", ".jpeg", ".webp", ".bmp")) or content_type.startswith("image/"):
        b64, mime, info_text, ocr_engine = _parse_image_bytes(filename, content, content_type)
        return IngestedContent(
            suggested_title=stem,
            input_kind="image",
            original_input=f"[Image: {filename}]",
            extracted_text=info_text,
            source_ref=filename,
            image_base64=b64,
            image_mime=mime,
            processing_engine=ocr_engine,
        )

    if lower.endswith(AUDIO_EXTENSIONS) or content_type.startswith("audio/"):
        b64, mime, transcript, audio_engine = _parse_audio_bytes(filename, content, content_type)
        return IngestedContent(
            suggested_title=stem,
            input_kind="audio",
            original_input=f"[Audio file: {filename} ({mime})]",
            extracted_text=transcript,
            source_ref=filename,
            audio_base64=b64,
            audio_mime=mime,
            processing_engine=audio_engine,
        )

    decoded = content.decode("utf-8", errors="replace").strip()
    return IngestedContent(stem, "document", decoded[:15000], decoded[:15000], filename)


async def fetch_url_content(url: str) -> IngestedContent:
    """Fetch web page or text URL locally and extract readable title + body copy."""
    clean_url = url.strip()
    if not clean_url.startswith(("http://", "https://")):
        clean_url = "https://" + clean_url

    async with httpx.AsyncClient(timeout=15.0, follow_redirects=True) as client:
        resp = await client.get(
            clean_url,
            headers={"User-Agent": "MimirLocalKnowledge/1.0"},
        )
        resp.raise_for_status()
        raw_html = resp.text

    title_match = re.search(r"<title[^>]*>(.*?)</title>", raw_html, re.IGNORECASE | re.DOTALL)
    title = html.unescape(title_match.group(1)).strip() if title_match else clean_url
    title = re.sub(r"\s+", " ", title)[:120] or clean_url

    cleaned = re.sub(r"<(script|style|noscript|svg)[^>]*>.*?</\1>", " ", raw_html, flags=re.IGNORECASE | re.DOTALL)
    cleaned = re.sub(r"</(p|div|li|h[1-6]|tr|br)>", "\n", cleaned, flags=re.IGNORECASE)
    cleaned = re.sub(r"<[^>]+>", " ", cleaned)
    cleaned = html.unescape(cleaned)
    lines = [re.sub(r"\s+", " ", ln).strip() for ln in cleaned.splitlines()]
    extracted = "\n".join(ln for ln in lines if len(ln) > 2)[:24000]

    return IngestedContent(
        suggested_title=title,
        input_kind="link",
        original_input=clean_url,
        extracted_text=extracted or f"Saved link: {clean_url}",
        source_ref=clean_url,
    )


def _looks_like_transcript(text: str) -> bool:
    hits = len(re.findall(r"(?m)^[A-Za-z][A-Za-z0-9 _-]{1,24}:\s+", text))
    return hits >= 3


def _parse_csv_bytes(content: bytes) -> str:
    raw = content.decode("utf-8", errors="replace")
    reader = csv.reader(io.StringIO(raw))
    lines = []
    for idx, row in enumerate(reader):
        if idx >= 150:
            lines.append("... (truncated preview)")
            break
        cells = [c.strip() for c in row if c.strip()]
        if cells:
            lines.append(" | ".join(cells))
    return "\n".join(lines) or raw[:10000]


def _parse_xlsx_bytes(content: bytes) -> str:
    out_lines: list[str] = []
    with zipfile.ZipFile(io.BytesIO(content)) as zf:
        shared_strings: list[str] = []
        if "xl/sharedStrings.xml" in zf.namelist():
            root = ET.fromstring(zf.read("xl/sharedStrings.xml"))
            for si in root.iter():
                if si.tag.endswith("}si") or si.tag == "si":
                    txt = "".join(t.text or "" for t in si.iter() if t.tag.endswith("}t") or t.tag == "t")
                    shared_strings.append(txt)

        sheet_names = sorted(n for n in zf.namelist() if n.startswith("xl/worksheets/sheet") and n.endswith(".xml"))
        for sname in sheet_names[:5]:
            out_lines.append(f"Sheet: {sname.rsplit('/', 1)[-1]}")
            sroot = ET.fromstring(zf.read(sname))
            for row_idx, row in enumerate(sroot.iter()):
                if not (row.tag.endswith("}row") or row.tag == "row"):
                    continue
                if row_idx > 120:
                    break
                vals = []
                for cell in row:
                    ctype = cell.attrib.get("t", "")
                    val_text = ""
                    for child in cell:
                        if child.tag.endswith("}v") or child.tag == "v":
                            val_text = child.text or ""
                            if ctype == "s" and val_text.isdigit():
                                idx = int(val_text)
                                val_text = shared_strings[idx] if idx < len(shared_strings) else val_text
                        elif child.tag.endswith("}is") or child.tag == "is":
                            val_text = "".join(t.text or "" for t in child.iter() if t.tag.endswith("}t") or t.tag == "t")
                    if val_text.strip():
                        vals.append(val_text.strip())
                if vals:
                    out_lines.append(" | ".join(vals))
    return "\n".join(out_lines) or "Spreadsheet uploaded with no readable cell text."


def _parse_docx_bytes(content: bytes) -> str:
    try:
        from docx import Document

        doc = Document(io.BytesIO(content))
        parts = [p.text.strip() for p in doc.paragraphs if p.text.strip()]
        for table in doc.tables:
            for row in table.rows:
                cells = [c.text.strip() for c in row.cells if c.text.strip()]
                if cells:
                    parts.append(" | ".join(cells))
        return "\n".join(parts)[:24000]
    except Exception:
        with zipfile.ZipFile(io.BytesIO(content)) as zf:
            if "word/document.xml" not in zf.namelist():
                return ""
            root = ET.fromstring(zf.read("word/document.xml"))
            texts = [el.text for el in root.iter() if el.tag.endswith("}t") and el.text]
            return " ".join(texts)[:24000]


def _parse_pptx_bytes(content: bytes) -> str:
    slides_text: list[str] = []
    with zipfile.ZipFile(io.BytesIO(content)) as zf:
        slide_files = sorted(
            n for n in zf.namelist() if n.startswith("ppt/slides/slide") and n.endswith(".xml")
        )
        for idx, name in enumerate(slide_files, start=1):
            root = ET.fromstring(zf.read(name))
            texts = [el.text.strip() for el in root.iter() if el.tag.endswith("}t") and el.text and el.text.strip()]
            if texts:
                slides_text.append(f"Slide {idx}: " + " ".join(texts))
    return "\n".join(slides_text)[:24000] or "Presentation uploaded with no readable slide text."


def _parse_pdf_bytes(content: bytes, filename: str) -> str:
    try:
        from pypdf import PdfReader

        reader = PdfReader(io.BytesIO(content))
        pages = []
        ocr_pages = []
        for idx, page in enumerate(reader.pages[:25], start=1):
            txt = (page.extract_text() or "").strip()
            if txt:
                pages.append(f"[Page {idx}]\n{txt}")
            elif idx <= 8:
                try:
                    for img_file in getattr(page, "images", []):
                        with Image.open(io.BytesIO(img_file.data)) as im:
                            ocr_txt, _ = _run_image_ocr(im)
                        if ocr_txt:
                            ocr_pages.append(f"[Page {idx} OCR]\n{ocr_txt}")
                except Exception:
                    pass
        combined_pages = pages + ocr_pages
        if combined_pages:
            return "\n\n".join(combined_pages)[:24000]
    except Exception:
        pass

    # Lightweight literal-string PDF fallback if pypdf isn't installed or text streams are simple
    raw_latin = content.decode("latin-1", errors="ignore")
    chunks = re.findall(r"\(([^()]{3,200})\)", raw_latin)
    printable = [
        c.replace("\\n", " ").strip()
        for c in chunks
        if sum(ch.isalnum() or ch.isspace() for ch in c) > len(c) * 0.75
    ]
    joined = " ".join(printable).strip()
    return joined[:12000] if len(joined) >= 20 else f"Uploaded PDF ({filename}). Scanned PDFs can also be pasted or analyzed with a Vision AI key in Settings."


def _resolve_tesseract_cmd() -> Optional[str]:
    on_path = shutil.which("tesseract")
    if on_path:
        return on_path
    candidates = [
        r"C:\Program Files\Tesseract-OCR\tesseract.exe",
        r"C:\Program Files (x86)\Tesseract-OCR\tesseract.exe",
        os.path.expandvars(r"%LOCALAPPDATA%\Programs\Tesseract-OCR\tesseract.exe"),
    ]
    for cand in candidates:
        if cand and os.path.isfile(cand):
            return cand
    return None


def _get_rapid_ocr():
    global _RAPID_OCR_INSTANCE
    if _RAPID_OCR_INSTANCE is None:
        from rapidocr_onnxruntime import RapidOCR  # type: ignore

        _RAPID_OCR_INSTANCE = RapidOCR()
    return _RAPID_OCR_INSTANCE


def _run_image_ocr(im: Image.Image) -> tuple[str, Optional[str]]:
    # 1. Prefer Tesseract / pytesseract when binary is available
    tess_cmd = _resolve_tesseract_cmd()
    if tess_cmd:
        try:
            import pytesseract  # type: ignore

            pytesseract.pytesseract.tesseract_cmd = tess_cmd
            text = pytesseract.image_to_string(im.convert("RGB")).strip()
            if text:
                return text, "pytesseract"
        except Exception:
            pass

    # 2. Pure-pip ONNX offline OCR fallback (works without separate OS installer)
    try:
        ocr = _get_rapid_ocr()
        buf = io.BytesIO()
        im.convert("RGB").save(buf, format="PNG")
        result, _ = ocr(buf.getvalue())
        if result:
            lines = [str(entry[1]).strip() for entry in result if len(entry) >= 2 and str(entry[1]).strip()]
            joined = "\n".join(lines).strip()
            if joined:
                return joined, "rapidocr-onnx"
    except Exception:
        pass

    return "", None


def _parse_image_bytes(filename: str, content: bytes, content_type: str) -> tuple[str, str, str, Optional[str]]:
    mime = content_type or ("image/png" if filename.lower().endswith(".png") else "image/jpeg")
    width = 0
    height = 0
    img_format = ""
    ocr_text = ""
    ocr_engine: Optional[str] = None
    try:
        with Image.open(io.BytesIO(content)) as im:
            width, height = im.size
            img_format = im.format or ""
            ocr_text, ocr_engine = _run_image_ocr(im)
    except Exception:
        pass

    b64 = base64.b64encode(content).decode("ascii")
    summary_line = f"Image {filename} ({width}x{height} {img_format}) uploaded."
    if ocr_text:
        combined = f"{ocr_text}\n\n[{summary_line} OCR: {ocr_engine}]"
    else:
        combined = f"{summary_line} No readable text detected offline."
    return b64, mime, combined, ocr_engine


def _resolve_ffmpeg_exe() -> Optional[str]:
    on_path = shutil.which("ffmpeg")
    if on_path:
        return on_path
    try:
        import imageio_ffmpeg  # type: ignore

        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        return None


def _convert_audio_to_wav_16k(raw_bytes: bytes, suffix: str, out_wav: Path) -> bool:
    ffmpeg_exe = _resolve_ffmpeg_exe()
    if not ffmpeg_exe:
        return False
    src_path: Optional[Path] = None
    try:
        with tempfile.NamedTemporaryFile(delete=False, suffix=suffix or ".audio") as tmp_src:
            tmp_src.write(raw_bytes)
            src_path = Path(tmp_src.name)
        proc = subprocess.run(
            [
                ffmpeg_exe,
                "-y",
                "-i",
                str(src_path),
                "-vn",
                "-ac",
                "1",
                "-ar",
                "16000",
                "-f",
                "wav",
                str(out_wav),
            ],
            capture_output=True,
            timeout=120,
            check=False,
        )
        return proc.returncode == 0 and out_wav.exists() and out_wav.stat().st_size > 44
    except Exception:
        return False
    finally:
        if src_path and src_path.exists():
            try:
                src_path.unlink()
            except OSError:
                pass


def _read_wav_duration_seconds(wav_path: Path) -> float:
    try:
        with wave.open(str(wav_path), "rb") as wf:
            frames = wf.getnframes()
            rate = wf.getframerate() or 16000
            return round(frames / float(rate), 1)
    except Exception:
        return 0.0


def _get_whisper_model():
    global _WHISPER_MODEL_INSTANCE
    if _WHISPER_MODEL_INSTANCE is None:
        from faster_whisper import WhisperModel  # type: ignore

        model_size = os.environ.get("MIMIR_WHISPER_MODEL", "tiny").strip() or "tiny"
        _WHISPER_MODEL_INSTANCE = WhisperModel(model_size, device="cpu", compute_type="int8")
    return _WHISPER_MODEL_INSTANCE


def _transcribe_audio_local(audio_path: Path) -> tuple[str, Optional[str]]:
    try:
        model = _get_whisper_model()
        segments, _info = model.transcribe(str(audio_path), beam_size=1, vad_filter=True)
        lines = [seg.text.strip() for seg in segments if seg.text and seg.text.strip()]
        transcript = " ".join(lines).strip()
        model_size = os.environ.get("MIMIR_WHISPER_MODEL", "tiny").strip() or "tiny"
        return transcript, f"faster-whisper:{model_size}"
    except Exception:
        return "", None


def _parse_audio_bytes(filename: str, content: bytes, content_type: str) -> tuple[str, str, str, Optional[str]]:
    ext = "." + filename.rsplit(".", 1)[-1].lower() if "." in filename else ""
    mime = content_type if content_type.startswith("audio/") else AUDIO_MIME_MAP.get(ext, "audio/mpeg")
    b64 = base64.b64encode(content).decode("ascii")

    wav_path: Optional[Path] = None
    src_path: Optional[Path] = None
    transcript = ""
    engine: Optional[str] = None
    duration_s = 0.0

    try:
        with tempfile.NamedTemporaryFile(delete=False, suffix=".wav") as tmp_wav:
            wav_path = Path(tmp_wav.name)

        converted = _convert_audio_to_wav_16k(content, ext or ".audio", wav_path)
        if not converted and ext == ".wav":
            wav_path.write_bytes(content)
            converted = True

        if converted and wav_path.exists():
            duration_s = _read_wav_duration_seconds(wav_path)
            transcript, engine = _transcribe_audio_local(wav_path)
        else:
            with tempfile.NamedTemporaryFile(delete=False, suffix=ext or ".audio") as tmp_raw:
                tmp_raw.write(content)
                src_path = Path(tmp_raw.name)
            transcript, engine = _transcribe_audio_local(src_path)
    finally:
        for p in (wav_path, src_path):
            if p and p.exists():
                try:
                    p.unlink()
                except OSError:
                    pass

    dur_label = f" ({duration_s}s)" if duration_s > 0 else ""
    if transcript:
        return b64, mime, transcript, engine

    fallback_msg = (
        f"Audio file {filename}{dur_label} uploaded. "
        "No spoken transcript was extracted offline (check audio volume or configure Gemini/OpenAI in Settings for cloud speech transcription)."
    )
    return b64, mime, fallback_msg, engine


def get_ingestor_capabilities() -> dict[str, object]:
    deps = {}
    for mod in ("pypdf", "docx", "pytesseract", "rapidocr_onnxruntime", "faster_whisper"):
        try:
            __import__(mod)
            deps[mod] = True
        except Exception:
            deps[mod] = False
    tesseract_bin = _resolve_tesseract_cmd()
    ffmpeg_bin = _resolve_ffmpeg_exe()
    return {
        "pdf_ready": deps["pypdf"],
        "tesseract_ready": bool(deps["pytesseract"] and tesseract_bin),
        "rapidocr_ready": deps["rapidocr_onnxruntime"],
        "ocr_ready": bool((deps["pytesseract"] and tesseract_bin) or deps["rapidocr_onnxruntime"]),
        "audio_transcription_ready": deps["faster_whisper"],
        "ffmpeg_ready": bool(ffmpeg_bin),
    }
