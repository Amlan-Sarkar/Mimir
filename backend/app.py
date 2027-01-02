from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path
from typing import Any

from fastapi import FastAPI, File, Form, HTTPException, Response, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from backend.database import MimirDatabase
from backend.ingestor import extract_from_bytes, fetch_url_content, get_ingestor_capabilities
from backend.intelligence import analyze_with_hybrid_ai, ask_knowledge, quick_live_preview

BASE_DIR = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent.parent))
WEB_DIR = BASE_DIR / "web"
VERSION_FILE = BASE_DIR / "VERSION"
APP_VERSION = VERSION_FILE.read_text(encoding="utf-8").strip() if VERSION_FILE.exists() else "1.0.0"

app = FastAPI(title="Mimir — Intelligent Understanding System", version=APP_VERSION)
app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

db = MimirDatabase()


class TextCaptureRequest(BaseModel):
    title: str = ""
    text: str = ""
    url: str = ""
    input_kind: str = "text"
    output_mode: str = "auto"
    collection_id: int | None = None


class LivePreviewRequest(BaseModel):
    transcript: str = ""


class ItemUpdateRequest(BaseModel):
    title: str | None = None
    user_notes: str | None = None
    summary: str | None = None
    tags: list[str] | None = None
    collection_id: int | None = None
    is_favorite: bool | None = None
    is_archived: bool | None = None


class CollectionCreateRequest(BaseModel):
    name: str
    color: str = "#8b5cf6"


class TaskCreateRequest(BaseModel):
    title: str
    priority: str = "medium"
    due_label: str = ""
    category: str = "General"
    item_id: int | None = None
    source_quote: str = ""


class TaskUpdateRequest(BaseModel):
    title: str | None = None
    priority: str | None = None
    due_label: str | None = None
    category: str | None = None
    status: str | None = None


class TaskMergeRequest(BaseModel):
    keep_task_id: int
    merge_task_ids: list[int]


class AskRequest(BaseModel):
    question: str
    collection_id: int | None = None
    item_ids: list[int] | None = None


class BackupImportRequest(BaseModel):
    vault: dict[str, Any]


class SettingsUpdateRequest(BaseModel):
    ai_provider: str | None = None
    model_name: str | None = None
    api_key: str | None = None
    ollama_url: str | None = None
    default_output_mode: str | None = None


@app.get("/api/health")
def health() -> dict[str, Any]:
    caps = get_ingestor_capabilities()
    caps["semantic_index_count"] = db.embedding_count()
    return {
        "ok": True,
        "app": "Mimir",
        "version": APP_VERSION,
        "fts_enabled": db.fts_enabled,
        "capabilities": caps,
    }


@app.post("/api/index/rebuild")
def rebuild_semantic_index() -> dict[str, int]:
    indexed = db.rebuild_embeddings()
    return {"indexed": indexed}


@app.get("/api/dashboard")
def get_dashboard() -> dict[str, Any]:
    stats = db.dashboard_stats()
    recent_items = db.list_items(limit=5)
    pending_tasks = db.list_tasks("pending")[:8]
    return {
        "stats": stats,
        "recent_items": recent_items,
        "pending_tasks": pending_tasks,
    }


@app.post("/api/capture/live-preview")
def live_preview(payload: LivePreviewRequest) -> dict[str, Any]:
    return quick_live_preview(payload.transcript)


@app.post("/api/capture/text")
async def capture_text_or_link(payload: TextCaptureRequest) -> dict[str, Any]:
    raw_url = payload.url.strip()
    raw_text = payload.text.strip()
    if not raw_url and not raw_text:
        raise HTTPException(status_code=400, detail="Provide text, voice transcript, or a URL to analyze.")

    settings = db.get_settings()
    if raw_url:
        try:
            ingested = await fetch_url_content(raw_url)
        except Exception as exc:
            raise HTTPException(status_code=400, detail=f"Could not fetch URL: {exc}") from exc
        title_hint = payload.title.strip() or ingested.suggested_title
        kind = "link"
        original_input = ingested.original_input
        extracted = ingested.extracted_text
        source_ref = ingested.source_ref
    else:
        title_hint = payload.title.strip()
        kind = payload.input_kind if payload.input_kind in {"voice", "text", "conversation"} else "text"
        original_input = raw_text
        extracted = raw_text
        source_ref = "Live Microphone" if kind == "voice" else "Direct Input"

    analysis = await analyze_with_hybrid_ai(
        text=extracted,
        title_hint=title_hint,
        input_kind=kind,
        output_mode=payload.output_mode,
        settings=settings,
    )

    saved = db.save_knowledge_item(
        title=analysis["title"],
        input_kind=kind,
        output_mode=payload.output_mode,
        detected_domain=analysis["detected_domain"],
        source_ref=source_ref,
        original_input=original_input,
        extracted_text=extracted,
        summary=analysis["summary"],
        user_notes="",
        structured={
            "highlights": analysis["highlights"],
            "decisions": analysis["decisions"],
            "questions": analysis["questions"],
            "insights": analysis["insights"],
            "entities": analysis["entities"],
            "topics": analysis["topics"],
            "adaptive_items": analysis["adaptive_items"],
        },
        tags=analysis["tags"],
        provider_used=analysis["provider_used"],
        extracted_tasks=analysis["tasks"],
        collection_id=payload.collection_id,
    )
    return saved


@app.post("/api/capture/upload")
async def capture_uploads(
    files: list[UploadFile] = File(...),
    output_mode: str = Form("auto"),
    title: str = Form(""),
    collection_id: int | None = Form(None),
) -> dict[str, Any]:
    settings = db.get_settings()
    saved_items: list[dict[str, Any]] = []
    errors: list[dict[str, str]] = []

    for f in files:
        fname = f.filename or "upload.txt"
        try:
            content = await f.read()
            ingested = await asyncio.to_thread(extract_from_bytes, fname, content, f.content_type or "")
            analysis = await analyze_with_hybrid_ai(
                text=ingested.extracted_text,
                title_hint=title.strip() or ingested.suggested_title,
                input_kind=ingested.input_kind,
                output_mode=output_mode,
                settings=settings,
                image_base64=ingested.image_base64,
                image_mime=ingested.image_mime,
                audio_base64=ingested.audio_base64,
                audio_mime=ingested.audio_mime,
                source_filename=fname,
            )
            extracted_final = str(analysis.get("resolved_text") or ingested.extracted_text)
            provider_label = analysis["provider_used"]
            if ingested.processing_engine and ingested.processing_engine not in provider_label:
                provider_label = f"{provider_label} + {ingested.processing_engine}"
            item = db.save_knowledge_item(
                title=analysis["title"],
                input_kind=ingested.input_kind,
                output_mode=output_mode,
                detected_domain=analysis["detected_domain"],
                source_ref=ingested.source_ref,
                original_input=ingested.original_input,
                extracted_text=extracted_final,
                summary=analysis["summary"],
                user_notes="",
                structured={
                    "highlights": analysis["highlights"],
                    "decisions": analysis["decisions"],
                    "questions": analysis["questions"],
                    "insights": analysis["insights"],
                    "entities": analysis["entities"],
                    "topics": analysis["topics"],
                    "adaptive_items": analysis["adaptive_items"],
                },
                tags=analysis["tags"],
                provider_used=provider_label,
                extracted_tasks=analysis["tasks"],
                collection_id=collection_id,
            )
            saved_items.append(item)
        except Exception as exc:
            errors.append({"file": fname, "error": str(exc)})

    return {"items": saved_items, "errors": errors}


@app.get("/api/collections")
def list_collections() -> dict[str, Any]:
    return {"collections": db.list_collections()}


@app.post("/api/collections")
def create_collection(payload: CollectionCreateRequest) -> dict[str, Any]:
    try:
        return db.create_collection(payload.name, payload.color)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


@app.delete("/api/collections/{collection_id}")
def delete_collection(collection_id: int) -> dict[str, bool]:
    if not db.delete_collection(collection_id):
        raise HTTPException(status_code=404, detail="Collection not found")
    return {"deleted": True}


@app.get("/api/items")
def list_items(
    q: str = "",
    kind: str = "all",
    collection_id: int | None = None,
    favorites_only: bool = False,
    include_archived: bool = False,
    mode: str = "hybrid",
) -> dict[str, Any]:
    return {
        "items": db.list_items(
            query=q,
            input_kind=kind,
            collection_id=collection_id,
            favorites_only=favorites_only,
            include_archived=include_archived,
            search_mode=mode,
        )
    }


@app.get("/api/items/{item_id}/related")
def get_related_items(item_id: int) -> dict[str, Any]:
    if not db.get_item(item_id):
        raise HTTPException(status_code=404, detail="Item not found")
    return {"related": db.find_related_items(item_id)}


@app.get("/api/items/{item_id}")
def get_item(item_id: int) -> dict[str, Any]:
    item = db.get_item(item_id)
    if not item:
        raise HTTPException(status_code=404, detail="Item not found")
    return item


@app.patch("/api/items/{item_id}")
def patch_item(item_id: int, payload: ItemUpdateRequest) -> dict[str, Any]:
    updates = {k: v for k, v in payload.model_dump(exclude_unset=True).items()}
    updated = db.update_item(item_id, updates)
    if not updated:
        raise HTTPException(status_code=404, detail="Item not found")
    return updated


@app.delete("/api/items/{item_id}")
def delete_item(item_id: int) -> dict[str, bool]:
    if not db.delete_item(item_id):
        raise HTTPException(status_code=404, detail="Item not found")
    return {"deleted": True}


@app.get("/api/items/{item_id}/export")
def export_item_markdown(item_id: int) -> Response:
    item = db.get_item(item_id)
    if not item:
        raise HTTPException(status_code=404, detail="Item not found")
    st = item.get("structured", {})
    md_lines = [
        f"# {item['title']}",
        f"*Domain: {item['detected_domain']} · Source: {item['source_ref']} · Provider: {item['provider_used']}*",
        "",
        "## Summary",
        item["summary"],
        "",
    ]
    if st.get("highlights"):
        md_lines += ["## Key Points", *[f"- {h}" for h in st["highlights"]], ""]
    if st.get("decisions"):
        md_lines += ["## Decisions", *[f"- {d}" for d in st["decisions"]], ""]
    if item.get("tasks"):
        md_lines += ["## Action Items", *[f"- [{'x' if t['status'] == 'done' else ' '}] {t['title']} ({t['due_label'] or 'No deadline'})" for t in item["tasks"]], ""]
    if item.get("user_notes"):
        md_lines += ["## Personal Notes", item["user_notes"], ""]

    body = "\n".join(md_lines)
    return Response(
        content=body,
        media_type="text/markdown; charset=utf-8",
        headers={"Content-Disposition": f'attachment; filename="mimir-item-{item_id}.md"'},
    )


@app.get("/api/tasks")
def list_tasks(status: str = "all") -> dict[str, Any]:
    return {
        "tasks": db.list_tasks(status),
        "duplicate_groups": db.find_duplicate_task_groups(),
    }


@app.post("/api/tasks/merge")
def merge_tasks(payload: TaskMergeRequest) -> dict[str, Any]:
    merged = db.merge_tasks(payload.keep_task_id, payload.merge_task_ids)
    if not merged:
        raise HTTPException(status_code=404, detail="Target task not found")
    return merged


@app.post("/api/tasks")
def create_task(payload: TaskCreateRequest) -> dict[str, Any]:
    if not payload.title.strip():
        raise HTTPException(status_code=400, detail="Task title is required.")
    return db.create_task(**payload.model_dump())


@app.patch("/api/tasks/{task_id}")
def patch_task(task_id: int, payload: TaskUpdateRequest) -> dict[str, Any]:
    updates = {k: v for k, v in payload.model_dump().items() if v is not None}
    updated = db.update_task(task_id, updates)
    if not updated:
        raise HTTPException(status_code=404, detail="Task not found")
    return updated


@app.delete("/api/tasks/{task_id}")
def delete_task(task_id: int) -> dict[str, bool]:
    if not db.delete_task(task_id):
        raise HTTPException(status_code=404, detail="Task not found")
    return {"deleted": True}


@app.get("/api/ask/history")
def get_ask_history() -> dict[str, Any]:
    return {"history": db.list_ask_history()}


@app.delete("/api/ask/history")
def clear_ask_history() -> dict[str, bool]:
    db.clear_ask_history()
    return {"cleared": True}


@app.post("/api/ask")
async def ask_ai(payload: AskRequest) -> dict[str, Any]:
    q = payload.question.strip()
    if not q:
        raise HTTPException(status_code=400, detail="Ask a question first.")
    items = db.list_items(collection_id=payload.collection_id, limit=200)
    if payload.item_ids:
        id_set = set(payload.item_ids)
        items = [it for it in items if int(it["id"]) in id_set]
    tasks = db.list_tasks("all")
    settings = db.get_settings()
    result = await ask_knowledge(question=q, items=items, tasks=tasks, settings=settings)
    scope_label = f"collection:{payload.collection_id}" if payload.collection_id else "all"
    db.save_ask_exchange(
        question=q,
        answer=result["answer"],
        citations=result.get("citations", []),
        provider_used=result.get("provider_used", "offline-heuristic"),
        scope_label=scope_label,
    )
    return result


@app.get("/api/settings")
def get_settings() -> dict[str, str]:
    s = dict(db.get_settings())
    raw_key = s.get("api_key", "")
    s["api_key_masked"] = f"••••{raw_key[-4:]}" if len(raw_key) >= 4 else ""
    s["has_api_key"] = "true" if raw_key else "false"
    s.pop("api_key", None)
    return s


@app.put("/api/settings")
def update_settings(payload: SettingsUpdateRequest) -> dict[str, str]:
    updates = {k: v for k, v in payload.model_dump().items() if v is not None}
    # Preserve existing key if user didn't overwrite it
    if updates.get("api_key", "").startswith("••••"):
        updates.pop("api_key", None)
    db.update_settings(updates)
    return get_settings()


@app.get("/api/backup/export")
def export_backup() -> Response:
    data = json.dumps(db.export_vault_json(), indent=2, ensure_ascii=False)
    return Response(
        content=data,
        media_type="application/json",
        headers={"Content-Disposition": 'attachment; filename="mimir-vault-backup.json"'},
    )


@app.post("/api/backup/import")
def import_backup(payload: BackupImportRequest) -> dict[str, int]:
    try:
        return db.import_vault_json(payload.vault)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


if WEB_DIR.exists():
    app.mount("/static", StaticFiles(directory=str(WEB_DIR)), name="static")


@app.get("/")
def serve_index() -> FileResponse:
    return FileResponse(WEB_DIR / "index.html")
