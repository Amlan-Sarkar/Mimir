from __future__ import annotations

import base64
import csv
import html
import io
import re
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from typing import Optional

import httpx
from PIL import Image


@dataclass
class IngestedContent:
    suggested_title: str
    input_kind: str
    original_input: str
    extracted_text: str
    source_ref: str
    image_base64: Optional[str] = None
    image_mime: Optional[str] = None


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
        b64, mime, info_text = _parse_image_bytes(filename, content, content_type)
        return IngestedContent(
            suggested_title=stem,
            input_kind="image",
            original_input=f"[Image: {filename}]",
            extracted_text=info_text,
            source_ref=filename,
            image_base64=b64,
            image_mime=mime,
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
        for idx, page in enumerate(reader.pages[:25], start=1):
            txt = (page.extract_text() or "").strip()
            if txt:
                pages.append(f"[Page {idx}]\n{txt}")
        if pages:
            return "\n\n".join(pages)[:24000]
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


def _parse_image_bytes(filename: str, content: bytes, content_type: str) -> tuple[str, str, str]:
    mime = content_type or ("image/png" if filename.lower().endswith(".png") else "image/jpeg")
    width = 0
    height = 0
    img_format = ""
    try:
        with Image.open(io.BytesIO(content)) as im:
            width, height = im.size
            img_format = im.format or ""
    except Exception:
        pass

    b64 = base64.b64encode(content).decode("ascii")
    ocr_text = ""
    try:
        import pytesseract  # type: ignore

        with Image.open(io.BytesIO(content)) as im:
            ocr_text = pytesseract.image_to_string(im).strip()
    except Exception:
        pass

    summary_line = f"Image {filename} ({width}x{height} {img_format}) uploaded."
    combined = f"{ocr_text}\n\n{summary_line}".strip() if ocr_text else summary_line
    return b64, mime, combined
