from __future__ import annotations

import json
import os
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Any, Iterator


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
                CREATE TABLE IF NOT EXISTS knowledge_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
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

                CREATE TABLE IF NOT EXISTS settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                """
            )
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
    ) -> dict[str, Any]:
        now = int(time.time() * 1000)
        structured_str = json.dumps(structured, ensure_ascii=False)
        tags_str = json.dumps(tags, ensure_ascii=False)
        tags_text = " ".join(tags)

        with self.connect() as conn:
            cur = conn.execute(
                """
                INSERT INTO knowledge_items (
                    title, input_kind, output_mode, detected_domain, source_ref,
                    original_input, extracted_text, summary, user_notes,
                    structured_json, tags_json, provider_used, is_favorite, is_archived,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?)
                """,
                (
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
        favorites_only: bool = False,
        include_archived: bool = False,
        limit: int = 100,
    ) -> list[dict[str, Any]]:
        with self.connect() as conn:
            params: list[Any] = []
            clauses: list[str] = []

            if not include_archived:
                clauses.append("k.is_archived = 0")
            if favorites_only:
                clauses.append("k.is_favorite = 1")
            if input_kind and input_kind != "all":
                clauses.append("k.input_kind = ?")
                params.append(input_kind)

            clean_q = query.strip()
            rows: list[sqlite3.Row]
            if clean_q and self.fts_enabled:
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
                        rows = conn.execute(sql, [*params, fts_expr, limit]).fetchall()
                    except sqlite3.OperationalError:
                        rows = self._fallback_like_search(conn, clauses, params, clean_q, limit)
                else:
                    rows = self._fallback_like_search(conn, clauses, params, clean_q, limit)
            elif clean_q:
                rows = self._fallback_like_search(conn, clauses, params, clean_q, limit)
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
                task_rows = conn.execute(
                    "SELECT * FROM tasks WHERE item_id = ? ORDER BY status ASC, id ASC",
                    (row["id"],),
                ).fetchall()
                items.append(self._row_to_item(row, [dict(t) for t in task_rows]))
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
            is_favorite = int(bool(updates.get("is_favorite", current["is_favorite"])))
            is_archived = int(bool(updates.get("is_archived", current["is_archived"])))
            tags_list = updates.get("tags")
            tags_json = json.dumps(tags_list, ensure_ascii=False) if isinstance(tags_list, list) else current["tags_json"]
            tags_text = " ".join(json.loads(tags_json or "[]"))

            conn.execute(
                """
                UPDATE knowledge_items
                SET title = ?, user_notes = ?, summary = ?, tags_json = ?,
                    is_favorite = ?, is_archived = ?, updated_at = ?
                WHERE id = ?
                """,
                (title, user_notes, summary, tags_json, is_favorite, is_archived, now, item_id),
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
            "items": self.list_items(include_archived=True, limit=5000),
            "tasks": self.list_tasks("all"),
        }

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
