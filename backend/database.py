from __future__ import annotations

import hashlib
import json
import os
import re
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator

from backend.embeddings import (
    LOCAL_VECTOR_DIM,
    cosine_similarity,
    embed_text_local,
    pack_vector,
    reciprocal_rank_fusion,
    unpack_vector,
)


DEFAULT_DB_PATH = Path(
    os.environ.get("MIMIR_DB_PATH")
    or Path(__file__).resolve().parent.parent / "data" / "mimir_vault.db"
)


class MimirDatabase:
    """Local-first SQLite + FTS5 storage preserving immutable inputs separately from edits."""

    def __init__(self, db_path: Path | str = DEFAULT_DB_PATH) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.fts_enabled = True
        self._init_schema()

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(self.db_path, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA foreign_keys = ON;")
        try:
            yield conn
            conn.commit()
        finally:
            conn.close()

    def _init_schema(self) -> None:
        with self.connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS collections (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL UNIQUE,
                    color TEXT NOT NULL DEFAULT '#8b5cf6',
                    created_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS knowledge_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    collection_id INTEGER REFERENCES collections(id) ON DELETE SET NULL,
                    content_hash TEXT NOT NULL DEFAULT '',
                    title TEXT NOT NULL,
                    input_kind TEXT NOT NULL,
                    output_mode TEXT NOT NULL DEFAULT 'auto',
                    detected_domain TEXT NOT NULL DEFAULT 'General',
                    source_ref TEXT NOT NULL DEFAULT '',
                    original_input TEXT NOT NULL,
                    extracted_text TEXT NOT NULL,
                    summary TEXT NOT NULL DEFAULT '',
                    user_notes TEXT NOT NULL DEFAULT '',
                    structured_json TEXT NOT NULL DEFAULT '{}',
                    tags_json TEXT NOT NULL DEFAULT '[]',
                    provider_used TEXT NOT NULL DEFAULT 'offline-heuristic',
                    is_favorite INTEGER NOT NULL DEFAULT 0,
                    is_archived INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_items_updated ON knowledge_items(updated_at DESC);
                CREATE INDEX IF NOT EXISTS idx_items_kind ON knowledge_items(input_kind);

                CREATE TABLE IF NOT EXISTS item_embeddings (
                    item_id INTEGER PRIMARY KEY REFERENCES knowledge_items(id) ON DELETE CASCADE,
                    model TEXT NOT NULL,
                    dims INTEGER NOT NULL,
                    vector_blob BLOB NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS tasks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    item_id INTEGER REFERENCES knowledge_items(id) ON DELETE CASCADE,
                    title TEXT NOT NULL,
                    priority TEXT NOT NULL DEFAULT 'medium',
                    due_label TEXT NOT NULL DEFAULT '',
                    category TEXT NOT NULL DEFAULT 'General',
                    status TEXT NOT NULL DEFAULT 'pending',
                    source_quote TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_tasks_status ON tasks(status, priority);
                CREATE INDEX IF NOT EXISTS idx_tasks_item ON tasks(item_id);

                CREATE TABLE IF NOT EXISTS ask_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    question TEXT NOT NULL,
                    answer TEXT NOT NULL,
                    citations_json TEXT NOT NULL DEFAULT '[]',
                    provider_used TEXT NOT NULL DEFAULT '',
                    scope_label TEXT NOT NULL DEFAULT 'all',
                    created_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                """
            )
            existing_cols = {
                row["name"]
                for row in conn.execute("PRAGMA table_info(knowledge_items)").fetchall()
            }
            if "collection_id" not in existing_cols:
                conn.execute(
                    "ALTER TABLE knowledge_items ADD COLUMN collection_id INTEGER REFERENCES collections(id) ON DELETE SET NULL"
                )
            if "content_hash" not in existing_cols:
                conn.execute(
                    "ALTER TABLE knowledge_items ADD COLUMN content_hash TEXT NOT NULL DEFAULT ''"
                )
            conn.execute("CREATE INDEX IF NOT EXISTS idx_items_collection ON knowledge_items(collection_id)")
            try:
                conn.execute(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING fts5(
                        item_id UNINDEXED,
                        title,
                        detected_domain,
                        summary,
                        user_notes,
                        tags_text,
                        extracted_text,
                        tokenize='unicode61'
                    );
                    """
                )
                self.fts_enabled = True
            except sqlite3.OperationalError:
                self.fts_enabled = False

    def get_settings(self) -> dict[str, str]:
        defaults = {
            "ai_provider": "offline",
            "model_name": "",
            "api_key": "",
            "ollama_url": "http://localhost:11434",
            "default_output_mode": "auto",
        }
        with self.connect() as conn:
            for row in conn.execute("SELECT key, value FROM settings"):
                defaults[row["key"]] = row["value"]
        return defaults

    def update_settings(self, updates: dict[str, str]) -> dict[str, str]:
        allowed = {"ai_provider", "model_name", "api_key", "ollama_url", "default_output_mode"}
        with self.connect() as conn:
            for key, val in updates.items():
                if key in allowed:
                    conn.execute(
                        "INSERT INTO settings(key, value) VALUES(?, ?) "
                        "ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                        (key, str(val)),
                    )
        return self.get_settings()

    @staticmethod
    def _compute_content_hash(title: str, original_input: str, extracted_text: str) -> str:
        raw = f"{title.strip()}\n{original_input.strip()}\n{extracted_text.strip()[:4000]}"
        return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:32]

    @staticmethod
    def _embedding_source_text(
        title: str,
        detected_domain: str,
        summary: str,
        user_notes: str,
        tags_text: str,
        extracted_text: str,
    ) -> str:
        return "\n".join(
            part for part in (title, detected_domain, summary, tags_text, user_notes, extracted_text[:8000]) if part
        )

    def _upsert_embedding_conn(
        self,
        conn: sqlite3.Connection,
        item_id: int,
        text: str,
        now: int,
        model: str = "local-subword-256",
    ) -> None:
        vec = embed_text_local(text, LOCAL_VECTOR_DIM)
        conn.execute(
            """
            INSERT INTO item_embeddings(item_id, model, dims, vector_blob, updated_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(item_id) DO UPDATE SET
                model=excluded.model,
                dims=excluded.dims,
                vector_blob=excluded.vector_blob,
                updated_at=excluded.updated_at
            """,
            (item_id, model, len(vec), pack_vector(vec), now),
        )

    def save_knowledge_item(
        self,
        *,
        title: str,
        input_kind: str,
        output_mode: str,
        detected_domain: str,
        source_ref: str,
        original_input: str,
        extracted_text: str,
        summary: str,
        user_notes: str,
        structured: dict[str, Any],
        tags: list[str],
        provider_used: str,
        extracted_tasks: list[dict[str, str]],
        collection_id: int | None = None,
    ) -> dict[str, Any]:
        now = int(time.time() * 1000)
        structured_str = json.dumps(structured, ensure_ascii=False)
        tags_str = json.dumps(tags, ensure_ascii=False)
        tags_text = " ".join(tags)
        content_hash = self._compute_content_hash(title, original_input, extracted_text)

        with self.connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO knowledge_items (
                    collection_id, content_hash, title, input_kind, output_mode, detected_domain, source_ref,
                    original_input, extracted_text, summary, user_notes,
                    structured_json, tags_json, provider_used, is_favorite, is_archived,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
                """,
                (
                    collection_id,
                    content_hash,
                    title,
                    input_kind,
                    output_mode,
                    detected_domain,
                    source_ref,
                    original_input,
                    extracted_text,
                    summary,
                    user_notes,
                    structured_str,
                    tags_str,
                    provider_used,
                    now,
                    now,
                ),
            )
            item_id = int(cur.lastrowid)

            if self.fts_enabled:
                conn.execute(
                    """
                    INSERT INTO knowledge_fts(item_id, title, detected_domain, summary, user_notes, tags_text, extracted_text)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (item_id, title, detected_domain, summary, user_notes, tags_text, extracted_text),
                )

            emb_text = self._embedding_source_text(
                title, detected_domain, summary, user_notes, tags_text, extracted_text
            )
            self._upsert_embedding_conn(conn, item_id, emb_text, now)

            for t in extracted_tasks:
                conn.execute(
                    """
                    INSERT INTO tasks(item_id, title, priority, due_label, category, status, source_quote, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 'pending', ?, ?, ?)
                    """,
                    (
                        item_id,
                        t.get("title", "").strip(),
                        t.get("priority", "medium"),
                        t.get("due_label", ""),
                        t.get("category", detected_domain),
                        t.get("source_quote", ""),
                        now,
                        now,
                    ),
                )

        return self.get_item(item_id)  # type: ignore[return-value]

    def get_item(self, item_id: int) -> dict[str, Any] | None:
        with self.connect() as conn:
            row = conn.execute(
                "SELECT * FROM knowledge_items WHERE id = ?", (item_id,)
            ).fetchone()
            if not row:
                return None
            task_rows = conn.execute(
                "SELECT * FROM tasks WHERE item_id = ? ORDER BY status ASC, id ASC",
                (item_id,),
            ).fetchall()
            return self._row_to_item(row, [dict(t) for t in task_rows])

    def list_items(
        self,
        *,
        query: str = "",
        input_kind: str = "all",
        collection_id: int | None = None,
        favorites_only: bool = False,
        include_archived: bool = False,
        search_mode: str = "hybrid",
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        with self.connect() as conn:
            params: list[Any] = []
            clauses: list[str] = []

            if not include_archived:
                clauses.append("k.is_archived = 0")
            if favorites_only:
                clauses.append("k.is_favorite = 1")
            if collection_id is not None:
                clauses.append("k.collection_id = ?")
                params.append(collection_id)
            if input_kind and input_kind != "all":
                clauses.append("k.input_kind = ?")
                params.append(input_kind)

            clean_q = query.strip()
            rows: list[sqlite3.Row]
            fusion_meta: dict[int, dict[str, Any]] = {}

            if clean_q:
                if self.fts_enabled:
                    tokens = [
                        "".join(ch for ch in tok.lower() if ch.isalnum())
                        for tok in clean_q.split()
                    ]
                    tokens = [t for t in tokens if len(t) >= 2]
                    if tokens:
                        fts_expr = " OR ".join(f"{t}*" for t in tokens[:10])
                        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
                        sql = f"""
                            SELECT k.* FROM knowledge_fts f
                            JOIN knowledge_items k ON k.id = f.item_id
                            {where_sql + ' AND ' if where_sql else 'WHERE '} knowledge_fts MATCH ?
                            ORDER BY k.is_favorite DESC, k.updated_at DESC
                            LIMIT ?
                        """
                        try:
                            lex_rows = conn.execute(sql, [*params, fts_expr, limit]).fetchall()
                        except sqlite3.OperationalError:
                            lex_rows = self._fallback_like_search(conn, clauses, params, clean_q, limit)
                    else:
                        lex_rows = self._fallback_like_search(conn, clauses, params, clean_q, limit)
                else:
                    lex_rows = self._fallback_like_search(conn, clauses, params, clean_q, limit)

                if search_mode == "lexical":
                    rows = lex_rows
                else:
                    q_vec = embed_text_local(clean_q, LOCAL_VECTOR_DIM)
                    where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
                    emb_rows = conn.execute(
                        f"""
                        SELECT k.*, e.vector_blob
                        FROM knowledge_items k
                        LEFT JOIN item_embeddings e ON e.item_id = k.id
                        {where_sql}
                        """,
                        params,
                    ).fetchall()
                    row_by_id: dict[int, sqlite3.Row] = {int(r["id"]): r for r in lex_rows}
                    sem_scored: list[tuple[int, float]] = []
                    for er in emb_rows:
                        iid = int(er["id"])
                        row_by_id.setdefault(iid, er)
                        blob = er["vector_blob"]
                        if blob:
                            sim = cosine_similarity(q_vec, unpack_vector(blob))
                        else:
                            txt = self._embedding_source_text(
                                er["title"],
                                er["detected_domain"],
                                er["summary"],
                                er["user_notes"],
                                er["tags_json"],
                                er["extracted_text"],
                            )
                            sim = cosine_similarity(q_vec, embed_text_local(txt, LOCAL_VECTOR_DIM))
                        if sim >= 0.14:
                            sem_scored.append((iid, sim))

                    sem_scored.sort(key=lambda pair: pair[1], reverse=True)
                    lex_ids = [int(r["id"]) for r in lex_rows]
                    fusion_meta = reciprocal_rank_fusion(lex_ids, sem_scored[:limit])
                    sorted_ids = sorted(
                        fusion_meta.keys(),
                        key=lambda iid: (
                            fusion_meta[iid]["rrf_score"],
                            1 if int(row_by_id[iid]["is_favorite"]) else 0,
                            int(row_by_id[iid]["updated_at"]),
                        ),
                        reverse=True,
                    )
                    rows = [row_by_id[iid] for iid in sorted_ids[:limit]]
            else:
                where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
                sql = f"""
                    SELECT k.* FROM knowledge_items k
                    {where_sql}
                    ORDER BY k.is_favorite DESC, k.updated_at DESC
                    LIMIT ?
                """
                rows = conn.execute(sql, [*params, limit]).fetchall()

            items: list[dict[str, Any]] = []
            for row in rows:
                iid = int(row["id"])
                task_rows = conn.execute(
                    "SELECT * FROM tasks WHERE item_id = ? ORDER BY status ASC, id ASC",
                    (iid,),
                ).fetchall()
                item_dict = self._row_to_item(row, [dict(t) for t in task_rows])
                if iid in fusion_meta:
                    item_dict["match_mode"] = fusion_meta[iid]["match_mode"]
                    item_dict["relevance_score"] = fusion_meta[iid]["rrf_score"]
                    item_dict["semantic_score"] = fusion_meta[iid]["semantic_score"]
                items.append(item_dict)
            return items

    def _fallback_like_search(
        self,
        conn: sqlite3.Connection,
        clauses: list[str],
        params: list[Any],
        query: str,
        limit: int,
    ) -> list[sqlite3.Row]:
        like = f"%{query}%"
        extra = "(k.title LIKE ? OR k.summary LIKE ? OR k.extracted_text LIKE ? OR k.user_notes LIKE ? OR k.tags_json LIKE ?)"
        all_clauses = [*clauses, extra]
        sql = f"""
            SELECT k.* FROM knowledge_items k
            WHERE {' AND '.join(all_clauses)}
            ORDER BY k.is_favorite DESC, k.updated_at DESC
            LIMIT ?
        """
        return conn.execute(sql, [*params, like, like, like, like, like, limit]).fetchall()

    def update_item(self, item_id: int, updates: dict[str, Any]) -> dict[str, Any] | None:
        now = int(time.time() * 1000)
        with self.connect() as conn:
            current = conn.execute("SELECT * FROM knowledge_items WHERE id = ?", (item_id,)).fetchone()
            if not current:
                return None

            title = updates.get("title", current["title"])
            user_notes = updates.get("user_notes", current["user_notes"])
            summary = updates.get("summary", current["summary"])
            collection_id = updates.get("collection_id", current["collection_id"])
            is_favorite = int(bool(updates.get("is_favorite", current["is_favorite"])))
            is_archived = int(bool(updates.get("is_archived", current["is_archived"])))
            tags_list = updates.get("tags")
            tags_json = json.dumps(tags_list, ensure_ascii=False) if isinstance(tags_list, list) else current["tags_json"]
            tags_text = " ".join(json.loads(tags_json or "[]"))

            conn.execute(
                """
                UPDATE knowledge_items
                SET collection_id = ?, title = ?, user_notes = ?, summary = ?, tags_json = ?,
                    is_favorite = ?, is_archived = ?, updated_at = ?
                WHERE id = ?
                """,
                (collection_id, title, user_notes, summary, tags_json, is_favorite, is_archived, now, item_id),
            )
            if self.fts_enabled:
                conn.execute("DELETE FROM knowledge_fts WHERE item_id = ?", (item_id,))
                conn.execute(
                    """
                    INSERT INTO knowledge_fts(item_id, title, detected_domain, summary, user_notes, tags_text, extracted_text)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        item_id,
                        title,
                        current["detected_domain"],
                        summary,
                        user_notes,
                        tags_text,
                        current["extracted_text"],
                    ),
                )
            emb_text = self._embedding_source_text(
                title,
                current["detected_domain"],
                summary,
                user_notes,
                tags_text,
                current["extracted_text"],
            )
            self._upsert_embedding_conn(conn, item_id, emb_text, now)
        return self.get_item(item_id)

    def delete_item(self, item_id: int) -> bool:
        with self.connect() as conn:
            if self.fts_enabled:
                conn.execute("DELETE FROM knowledge_fts WHERE item_id = ?", (item_id,))
            cur = conn.execute("DELETE FROM knowledge_items WHERE id = ?", (item_id,))
            return cur.rowcount > 0

    def list_tasks(self, status_filter: str = "all") -> list[dict[str, Any]]:
        with self.connect() as conn:
            where = "" if status_filter == "all" else "WHERE t.status = ?"
            params = [] if status_filter == "all" else [status_filter]
            rows = conn.execute(
                f"""
                SELECT t.*, COALESCE(k.title, 'Manual Task') AS item_title,
                       COALESCE(k.input_kind, 'manual') AS item_kind
                FROM tasks t
                LEFT JOIN knowledge_items k ON k.id = t.item_id
                {where}
                ORDER BY
                    CASE t.status WHEN 'pending' THEN 0 ELSE 1 END,
                    CASE t.priority WHEN 'high' THEN 0 WHEN 'medium' THEN 1 ELSE 2 END,
                    t.updated_at DESC
                """,
                params,
            ).fetchall()
            return [dict(r) for r in rows]

    def create_task(
        self,
        *,
        title: str,
        priority: str = "medium",
        due_label: str = "",
        category: str = "General",
        item_id: int | None = None,
        source_quote: str = "",
    ) -> dict[str, Any]:
        now = int(time.time() * 1000)
        with self.connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO tasks(item_id, title, priority, due_label, category, status, source_quote, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'pending', ?, ?, ?)
                """,
                (item_id, title.strip(), priority, due_label.strip(), category, source_quote, now, now),
            )
            tid = int(cur.lastrowid)
            row = conn.execute(
                """
                SELECT t.*, COALESCE(k.title, 'Manual Task') AS item_title,
                       COALESCE(k.input_kind, 'manual') AS item_kind
                FROM tasks t LEFT JOIN knowledge_items k ON k.id = t.item_id
                WHERE t.id = ?
                """,
                (tid,),
            ).fetchone()
            return dict(row)

    def update_task(self, task_id: int, updates: dict[str, Any]) -> dict[str, Any] | None:
        now = int(time.time() * 1000)
        with self.connect() as conn:
            cur = conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if not cur:
                return None
            title = updates.get("title", cur["title"])
            priority = updates.get("priority", cur["priority"])
            due_label = updates.get("due_label", cur["due_label"])
            category = updates.get("category", cur["category"])
            status = updates.get("status", cur["status"])
            conn.execute(
                """
                UPDATE tasks SET title = ?, priority = ?, due_label = ?, category = ?, status = ?, updated_at = ?
                WHERE id = ?
                """,
                (title, priority, due_label, category, status, now, task_id),
            )
            row = conn.execute(
                """
                SELECT t.*, COALESCE(k.title, 'Manual Task') AS item_title,
                       COALESCE(k.input_kind, 'manual') AS item_kind
                FROM tasks t LEFT JOIN knowledge_items k ON k.id = t.item_id
                WHERE t.id = ?
                """,
                (task_id,),
            ).fetchone()
            return dict(row)

    def delete_task(self, task_id: int) -> bool:
        with self.connect() as conn:
            cur = conn.execute("DELETE FROM tasks WHERE id = ?", (task_id,))
            return cur.rowcount > 0

    def dashboard_stats(self) -> dict[str, Any]:
        with self.connect() as conn:
            total_items = conn.execute("SELECT COUNT(*) FROM knowledge_items WHERE is_archived = 0").fetchone()[0]
            voice_count = conn.execute(
                "SELECT COUNT(*) FROM knowledge_items WHERE input_kind IN ('voice', 'audio') AND is_archived = 0"
            ).fetchone()[0]
            pending_tasks = conn.execute("SELECT COUNT(*) FROM tasks WHERE status = 'pending'").fetchone()[0]
            done_tasks = conn.execute("SELECT COUNT(*) FROM tasks WHERE status = 'done'").fetchone()[0]
            high_tasks = conn.execute("SELECT COUNT(*) FROM tasks WHERE status = 'pending' AND priority = 'high'").fetchone()[0]

            decisions_count = 0
            for row in conn.execute("SELECT structured_json FROM knowledge_items WHERE is_archived = 0"):
                try:
                    data = json.loads(row["structured_json"])
                    decisions_count += len(data.get("decisions", []))
                except json.JSONDecodeError:
                    pass

            return {
                "total_items": total_items,
                "voice_sessions": voice_count,
                "pending_tasks": pending_tasks,
                "completed_tasks": done_tasks,
                "high_priority_tasks": high_tasks,
                "decisions_tracked": decisions_count,
            }

    def export_vault_json(self) -> dict[str, Any]:
        return {
            "format": "mimir-vault-v1",
            "exported_at": int(time.time() * 1000),
            "collections": self.list_collections(),
            "items": self.list_items(include_archived=True, limit=5000),
            "tasks": self.list_tasks("all"),
        }

    def import_vault_json(self, payload: dict[str, Any]) -> dict[str, int]:
        """Restore items, collections, and standalone tasks without duplicating existing records."""
        if not isinstance(payload, dict) or not str(payload.get("format", "")).startswith("mimir-vault"):
            raise ValueError("Invalid vault backup format (expected mimir-vault-v1 JSON).")

        now = int(time.time() * 1000)
        imported_collections = 0
        imported_items = 0
        skipped_items = 0
        imported_tasks = 0

        col_id_map: dict[int, int] = {}
        with self.connect() as conn:
            for col in payload.get("collections", []):
                cname = str(col.get("name", "")).strip()
                if not cname:
                    continue
                existing = conn.execute("SELECT id FROM collections WHERE LOWER(name) = LOWER(?)", (cname,)).fetchone()
                if existing:
                    if col.get("id") is not None:
                        col_id_map[int(col["id"])] = int(existing["id"])
                else:
                    cur = conn.execute(
                        "INSERT INTO collections(name, color, created_at) VALUES (?, ?, ?)",
                        (cname[:60], str(col.get("color") or "#8b5cf6")[:24], now),
                    )
                    imported_collections += 1
                    if col.get("id") is not None:
                        col_id_map[int(col["id"])] = int(cur.lastrowid)

            existing_hashes = {
                row["content_hash"]
                for row in conn.execute("SELECT content_hash FROM knowledge_items WHERE content_hash != ''").fetchall()
            }
            existing_fingerprints = {
                (row["title"].strip().lower(), row["original_input"].strip()[:240])
                for row in conn.execute("SELECT title, original_input FROM knowledge_items").fetchall()
            }

        for raw_item in payload.get("items", []):
            title = str(raw_item.get("title", "")).strip() or "Restored Item"
            original_input = str(raw_item.get("original_input", ""))
            extracted_text = str(raw_item.get("extracted_text", ""))
            chash = str(raw_item.get("content_hash") or self._compute_content_hash(title, original_input, extracted_text))
            fp = (title.lower(), original_input.strip()[:240])
            if chash in existing_hashes or fp in existing_fingerprints:
                skipped_items += 1
                continue

            mapped_col = None
            if raw_item.get("collection_id") is not None:
                mapped_col = col_id_map.get(int(raw_item["collection_id"]))

            saved = self.save_knowledge_item(
                title=title,
                input_kind=str(raw_item.get("input_kind") or "text"),
                output_mode=str(raw_item.get("output_mode") or "auto"),
                detected_domain=str(raw_item.get("detected_domain") or "General"),
                source_ref=str(raw_item.get("source_ref") or "Restored Vault"),
                original_input=original_input,
                extracted_text=extracted_text,
                summary=str(raw_item.get("summary") or ""),
                user_notes=str(raw_item.get("user_notes") or ""),
                structured=raw_item.get("structured") if isinstance(raw_item.get("structured"), dict) else {},
                tags=raw_item.get("tags") if isinstance(raw_item.get("tags"), list) else [],
                provider_used=str(raw_item.get("provider_used") or "restored"),
                extracted_tasks=raw_item.get("tasks") if isinstance(raw_item.get("tasks"), list) else [],
                collection_id=mapped_col,
            )
            if raw_item.get("is_favorite") or raw_item.get("is_archived"):
                self.update_item(
                    saved["id"],
                    {
                        "is_favorite": bool(raw_item.get("is_favorite")),
                        "is_archived": bool(raw_item.get("is_archived")),
                    },
                )
            existing_hashes.add(chash)
            existing_fingerprints.add(fp)
            imported_items += 1
            imported_tasks += len(saved.get("tasks", []))

        existing_manual_titles = {t["title"].strip().lower() for t in self.list_tasks("all") if not t.get("item_id")}
        for raw_task in payload.get("tasks", []):
            if raw_task.get("item_id"):
                continue
            ttitle = str(raw_task.get("title", "")).strip()
            if not ttitle or ttitle.lower() in existing_manual_titles:
                continue
            created = self.create_task(
                title=ttitle,
                priority=str(raw_task.get("priority") or "medium"),
                due_label=str(raw_task.get("due_label") or ""),
                category=str(raw_task.get("category") or "General"),
                source_quote=str(raw_task.get("source_quote") or ""),
            )
            if raw_task.get("status") == "done":
                self.update_task(created["id"], {"status": "done"})
            existing_manual_titles.add(ttitle.lower())
            imported_tasks += 1

        return {
            "imported_collections": imported_collections,
            "imported_items": imported_items,
            "skipped_items": skipped_items,
            "imported_tasks": imported_tasks,
        }

    def list_collections(self) -> list[dict[str, Any]]:
        with self.connect() as conn:
            rows = conn.execute(
                """
                SELECT c.*, COUNT(k.id) AS item_count
                FROM collections c
                LEFT JOIN knowledge_items k ON k.collection_id = c.id AND k.is_archived = 0
                GROUP BY c.id
                ORDER BY c.name COLLATE NOCASE ASC
                """
            ).fetchall()
            return [dict(r) for r in rows]

    def create_collection(self, name: str, color: str = "#8b5cf6") -> dict[str, Any]:
        clean = name.strip()[:60]
        if not clean:
            raise ValueError("Collection name is required.")
        now = int(time.time() * 1000)
        with self.connect() as conn:
            existing = conn.execute("SELECT * FROM collections WHERE LOWER(name) = LOWER(?)", (clean,)).fetchone()
            if existing:
                return dict(existing)
            cur = conn.execute(
                "INSERT INTO collections(name, color, created_at) VALUES (?, ?, ?)",
                (clean, color[:24] or "#8b5cf6", now),
            )
            cid = int(cur.lastrowid)
            row = conn.execute("SELECT *, 0 AS item_count FROM collections WHERE id = ?", (cid,)).fetchone()
            return dict(row)

    def delete_collection(self, collection_id: int) -> bool:
        with self.connect() as conn:
            cur = conn.execute("DELETE FROM collections WHERE id = ?", (collection_id,))
            return cur.rowcount > 0

    def rebuild_embeddings(self) -> int:
        now = int(time.time() * 1000)
        updated = 0
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT id, title, detected_domain, summary, user_notes, tags_json, extracted_text FROM knowledge_items"
            ).fetchall()
            for r in rows:
                emb_text = self._embedding_source_text(
                    r["title"],
                    r["detected_domain"],
                    r["summary"],
                    r["user_notes"],
                    r["tags_json"],
                    r["extracted_text"],
                )
                self._upsert_embedding_conn(conn, int(r["id"]), emb_text, now)
                updated += 1
        return updated

    def embedding_count(self) -> int:
        with self.connect() as conn:
            return int(conn.execute("SELECT COUNT(*) FROM item_embeddings").fetchone()[0])

    def find_related_items(self, item_id: int, limit: int = 4) -> list[dict[str, Any]]:
        anchor = self.get_item(item_id)
        if not anchor:
            return []

        with self.connect() as conn:
            emb_row = conn.execute("SELECT vector_blob FROM item_embeddings WHERE item_id = ?", (item_id,)).fetchone()
            anchor_vec = (
                unpack_vector(emb_row["vector_blob"])
                if emb_row and emb_row["vector_blob"]
                else embed_text_local(
                    self._embedding_source_text(
                        anchor["title"],
                        anchor["detected_domain"],
                        anchor["summary"],
                        anchor["user_notes"],
                        " ".join(anchor.get("tags", [])),
                        anchor["extracted_text"],
                    ),
                    LOCAL_VECTOR_DIM,
                )
            )
            others = conn.execute(
                """
                SELECT k.id, k.title, k.detected_domain, k.input_kind, k.summary, k.structured_json, k.tags_json, e.vector_blob
                FROM knowledge_items k
                LEFT JOIN item_embeddings e ON e.item_id = k.id
                WHERE k.id != ? AND k.is_archived = 0
                """,
                (item_id,),
            ).fetchall()

        anchor_people = set(anchor.get("structured", {}).get("entities", {}).get("people", []))
        anchor_topics = set(t.lower() for t in anchor.get("structured", {}).get("topics", []))

        scored: list[tuple[float, dict[str, Any]]] = []
        for row in others:
            try:
                other_st = json.loads(row["structured_json"] or "{}")
            except json.JSONDecodeError:
                other_st = {}
            other_people = set(other_st.get("entities", {}).get("people", []))
            other_topics = set(t.lower() for t in other_st.get("topics", []))

            sim = cosine_similarity(anchor_vec, unpack_vector(row["vector_blob"])) if row["vector_blob"] else 0.0
            shared_people = sorted(anchor_people & other_people)
            shared_topics = sorted(anchor_topics & other_topics)
            bonus = 0.14 * len(shared_people) + 0.08 * len(shared_topics)
            total = sim + bonus
            if total < 0.16 and not shared_people and not shared_topics:
                continue

            reasons: list[str] = []
            if shared_people:
                reasons.append(f"Shared people: {', '.join(shared_people[:2])}")
            if shared_topics:
                reasons.append(f"Shared topics: {', '.join(shared_topics[:2])}")
            if sim >= 0.18:
                reasons.append(f"Semantic similarity: {int(round(sim * 100))}%")

            scored.append(
                (
                    total,
                    {
                        "id": int(row["id"]),
                        "title": row["title"],
                        "detected_domain": row["detected_domain"],
                        "input_kind": row["input_kind"],
                        "summary": row["summary"][:140],
                        "reason": " · ".join(reasons) or row["detected_domain"],
                        "score": round(total, 3),
                    },
                )
            )

        scored.sort(key=lambda pair: pair[0], reverse=True)
        return [entry for _, entry in scored[:limit]]

    def find_duplicate_task_groups(self) -> list[list[dict[str, Any]]]:
        pending = self.list_tasks("pending")
        buckets: dict[str, list[dict[str, Any]]] = {}
        for t in pending:
            norm = re.sub(r"[^a-z0-9]+", " ", t["title"].lower()).strip()
            if norm:
                buckets.setdefault(norm, []).append(t)
        return [grp for grp in buckets.values() if len(grp) > 1]

    def merge_tasks(self, keep_task_id: int, merge_task_ids: list[int]) -> dict[str, Any] | None:
        drop_ids = [int(tid) for tid in merge_task_ids if int(tid) != int(keep_task_id)]
        if not drop_ids:
            return self.update_task(keep_task_id, {})

        now = int(time.time() * 1000)
        with self.connect() as conn:
            keep = conn.execute("SELECT * FROM tasks WHERE id = ?", (keep_task_id,)).fetchone()
            if not keep:
                return None
            placeholders = ",".join("?" for _ in drop_ids)
            merging = conn.execute(f"SELECT * FROM tasks WHERE id IN ({placeholders})", drop_ids).fetchall()

            due_label = keep["due_label"]
            quote_parts = [keep["source_quote"]] if keep["source_quote"] else []
            priority = keep["priority"]
            rank = {"high": 0, "medium": 1, "low": 2}
            for m in merging:
                if not due_label and m["due_label"]:
                    due_label = m["due_label"]
                if m["source_quote"] and m["source_quote"] not in quote_parts:
                    quote_parts.append(m["source_quote"])
                if rank.get(m["priority"], 1) < rank.get(priority, 1):
                    priority = m["priority"]

            conn.execute(
                "UPDATE tasks SET due_label = ?, priority = ?, source_quote = ?, updated_at = ? WHERE id = ?",
                (due_label, priority, " | ".join(quote_parts)[:360], now, keep_task_id),
            )
            conn.execute(f"DELETE FROM tasks WHERE id IN ({placeholders})", drop_ids)

        return self.update_task(keep_task_id, {})

    def save_ask_exchange(
        self,
        *,
        question: str,
        answer: str,
        citations: list[dict[str, Any]],
        provider_used: str,
        scope_label: str = "all",
    ) -> dict[str, Any]:
        now = int(time.time() * 1000)
        with self.connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO ask_history(question, answer, citations_json, provider_used, scope_label, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (question, answer, json.dumps(citations, ensure_ascii=False), provider_used, scope_label, now),
            )
            return {
                "id": int(cur.lastrowid),
                "question": question,
                "answer": answer,
                "citations": citations,
                "provider_used": provider_used,
                "scope_label": scope_label,
                "created_at": now,
            }

    def list_ask_history(self, limit: int = 20) -> list[dict[str, Any]]:
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM ask_history ORDER BY created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            out = []
            for r in rows:
                try:
                    cites = json.loads(r["citations_json"] or "[]")
                except json.JSONDecodeError:
                    cites = []
                out.append(
                    {
                        "id": r["id"],
                        "question": r["question"],
                        "answer": r["answer"],
                        "citations": cites,
                        "provider_used": r["provider_used"],
                        "scope_label": r["scope_label"],
                        "created_at": r["created_at"],
                    }
                )
            return list(reversed(out))

    def clear_ask_history(self) -> None:
        with self.connect() as conn:
            conn.execute("DELETE FROM ask_history")

    def _row_to_item(self, row: sqlite3.Row, tasks: list[dict[str, Any]]) -> dict[str, Any]:
        try:
            structured = json.loads(row["structured_json"] or "{}")
        except json.JSONDecodeError:
            structured = {}
        try:
            tags = json.loads(row["tags_json"] or "[]")
        except json.JSONDecodeError:
            tags = []

        return {
            "id": row["id"],
            "collection_id": row["collection_id"] if "collection_id" in row.keys() else None,
            "content_hash": row["content_hash"] if "content_hash" in row.keys() else "",
            "title": row["title"],
            "input_kind": row["input_kind"],
            "output_mode": row["output_mode"],
            "detected_domain": row["detected_domain"],
            "source_ref": row["source_ref"],
            "original_input": row["original_input"],
            "extracted_text": row["extracted_text"],
            "summary": row["summary"],
            "user_notes": row["user_notes"],
            "structured": structured,
            "tags": tags,
            "provider_used": row["provider_used"],
            "is_favorite": bool(row["is_favorite"]),
            "is_archived": bool(row["is_archived"]),
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
            "tasks": tasks,
        }
