from __future__ import annotations

import io
import os
import tempfile
import unittest
import zipfile
from pathlib import Path

from fastapi.testclient import TestClient


class TestMimirSystem(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp_dir = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmp_dir.name) / "test_mimir.db"
        os.environ["MIMIR_DB_PATH"] = str(self.db_path)

        from backend.database import MimirDatabase
        import backend.app as app_module

        app_module.db = MimirDatabase(self.db_path)
        self.client = TestClient(app_module.app)

    def tearDown(self) -> None:
        self.tmp_dir.cleanup()

    def test_blueprint_voice_capture_extracts_tasks_deadline_and_people(self) -> None:
        sample = (
            "I need to finish Droply's new interface by Sunday. "
            "First, fix the download queue. Then test Android compatibility. "
            "I should also ask Rahul to review the new design."
        )
        res = self.client.post(
            "/api/capture/text",
            json={"text": sample, "input_kind": "voice", "output_mode": "auto"},
        )
        self.assertEqual(res.status_code, 200)
        data = res.json()

        self.assertIn("Droply", data["title"])
        self.assertEqual(data["original_input"], sample)
        entities = data["structured"]["entities"]
        self.assertIn("Rahul", entities["people"])
        self.assertIn("Sunday", entities["dates"])

        task_titles = [t["title"].lower() for t in data["tasks"]]
        self.assertTrue(any("download queue" in t for t in task_titles))
        self.assertTrue(any("android compatibility" in t for t in task_titles))
        self.assertTrue(any("rahul" in t for t in task_titles))
        self.assertTrue(all(t["item_id"] == data["id"] for t in data["tasks"]))

    def test_universal_upload_csv_and_pptx_and_immutable_notes(self) -> None:
        # Build minimal in-memory PPTX slide
        pptx_buf = io.BytesIO()
        with zipfile.ZipFile(pptx_buf, "w") as zf:
            zf.writestr(
                "ppt/slides/slide1.xml",
                '<?xml version="1.0" encoding="UTF-8"?>'
                '<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" '
                'xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">'
                '<a:t>Architecture Decision: We decided to use local SQLite for offline speed. Must finalize tests by Friday.</a:t>'
                '</p:sld>',
            )

        files = [
            ("files", ("roadmap.pptx", pptx_buf.getvalue(), "application/vnd.openxmlformats-officedocument.presentationml.presentation")),
            ("files", ("budget.csv", b"Category,Cost\nCloud Hosting,$120\nDomain,$15\n", "text/csv")),
        ]
        res = self.client.post("/api/capture/upload", files=files, data={"output_mode": "auto"})
        self.assertEqual(res.status_code, 200)
        payload = res.json()
        self.assertEqual(len(payload["items"]), 2)
        self.assertEqual(payload["errors"], [])

        pptx_item = payload["items"][0]
        self.assertTrue(len(pptx_item["structured"]["decisions"]) >= 1)

        # Edit user notes without overwriting original_input
        patch = self.client.patch(
            f"/api/items/{pptx_item['id']}",
            json={"user_notes": "Confirmed with core team.", "is_favorite": True},
        )
        self.assertEqual(patch.status_code, 200)
        updated = patch.json()
        self.assertEqual(updated["user_notes"], "Confirmed with core team.")
        self.assertTrue(updated["is_favorite"])
        self.assertIn("pptx", updated["original_input"].lower())

    def test_cross_document_ask_detects_decisions_and_conflicting_figures(self) -> None:
        self.client.post(
            "/api/capture/text",
            json={
                "title": "Vendor Quote A",
                "text": "We agreed on cloud migration scope. Budget estimate is $4,500. Need to finalize contract by Monday.",
                "input_kind": "text",
            },
        )
        self.client.post(
            "/api/capture/text",
            json={
                "title": "Vendor Quote B",
                "text": "Updated cloud migration scope cost estimate is $9,200. Are hardware upgrades included?",
                "input_kind": "text",
            },
        )

        ask_res = self.client.post(
            "/api/ask",
            json={"question": "What decisions did we make and are there any conflicting figures for cloud migration?"},
        )
        self.assertEqual(ask_res.status_code, 200)
        body = ask_res.json()
        self.assertIn("Different figures reported across sources", body["answer"])
        self.assertTrue(len(body["citations"]) >= 2)

    def test_settings_masking_and_vault_backup(self) -> None:
        put_res = self.client.put(
            "/api/settings",
            json={"ai_provider": "gemini", "api_key": "AIzaSecretTestKey9876"},
        )
        self.assertEqual(put_res.status_code, 200)
        masked = put_res.json()
        self.assertEqual(masked["ai_provider"], "gemini")
        self.assertEqual(masked["api_key_masked"], "••••9876")
        self.assertNotIn("api_key", masked)

        export_res = self.client.get("/api/backup/export")
        self.assertEqual(export_res.status_code, 200)
        self.assertIn("mimir-vault-v1", export_res.text)

        self.assertEqual(self.client.get("/").status_code, 200)
        self.assertEqual(self.client.get("/static/app.js").status_code, 200)
        self.assertEqual(self.client.get("/static/styles.css").status_code, 200)

        health = self.client.get("/api/health")
        self.assertEqual(health.status_code, 200)
        caps = health.json()["capabilities"]
        self.assertTrue(caps["pdf_ready"])
        self.assertTrue(caps["ocr_ready"])
        self.assertTrue(caps["audio_transcription_ready"])

    def test_image_ocr_and_audio_upload_pipeline(self) -> None:
        from PIL import Image, ImageDraw
        from unittest.mock import patch
        import wave

        # 1. Create a crisp synthetic PNG with readable text for offline OCR
        img = Image.new("RGB", (640, 140), "white")
        draw = ImageDraw.Draw(img)
        draw.text((24, 52), "Budget $2500 due Friday", fill="black")
        img_buf = io.BytesIO()
        img.save(img_buf, format="PNG")

        res_img = self.client.post(
            "/api/capture/upload",
            files=[("files", ("receipt_note.png", img_buf.getvalue(), "image/png"))],
            data={"output_mode": "auto"},
        )
        self.assertEqual(res_img.status_code, 200)
        img_item = res_img.json()["items"][0]
        self.assertEqual(img_item["input_kind"], "image")
        self.assertIn("2500", img_item["extracted_text"])

        # 2. Upload a real WAV file with offline Whisper mocked for deterministic fast CI
        wav_buf = io.BytesIO()
        with wave.open(wav_buf, "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(16000)
            wf.writeframes(b"\x00\x00" * 8000)

        with patch(
            "backend.ingestor._transcribe_audio_local",
            return_value=(
                "We decided to ship Mimir by Friday. Must ask Priya to test OCR.",
                "faster-whisper:tiny",
            ),
        ):
            res_aud = self.client.post(
                "/api/capture/upload",
                files=[("files", ("standup.wav", wav_buf.getvalue(), "audio/wav"))],
                data={"output_mode": "auto"},
            )
        self.assertEqual(res_aud.status_code, 200)
        aud_item = res_aud.json()["items"][0]
        self.assertEqual(aud_item["input_kind"], "audio")
        self.assertIn("Mimir", aud_item["extracted_text"])
        self.assertIn("faster-whisper:tiny", aud_item["provider_used"])
        self.assertTrue(len(aud_item["structured"]["decisions"]) >= 1)
        self.assertIn("Priya", aud_item["structured"]["entities"]["people"])

    def test_hybrid_semantic_search_collections_related_merge_and_restore(self) -> None:
        # 1. Create a collection and save items with shared entities & synonym terms
        col_res = self.client.post("/api/collections", json={"name": "Utilities & Finance"})
        self.assertEqual(col_res.status_code, 200)
        col_id = col_res.json()["id"]

        bill_res = self.client.post(
            "/api/capture/text",
            json={
                "title": "Electricity Statement August",
                "text": "Monthly kwh energy statement receipt from grid operator for $84.50. Must pay statement by Friday. Ask Rohan about meter.",
                "collection_id": col_id,
            },
        )
        self.assertEqual(bill_res.status_code, 200)
        bill_id = bill_res.json()["id"]

        rel_src = self.client.post(
            "/api/capture/text",
            json={
                "title": "Home Repairs Note",
                "text": "Rohan checked the electrical panel. Must pay statement before Sunday.",
                "collection_id": col_id,
            },
        )
        self.assertEqual(rel_src.status_code, 200)

        # Synonym query: "power utility bill" matches "Electricity Statement August" via semantic concepts
        search_res = self.client.get("/api/items", params={"q": "power utility bill"})
        self.assertEqual(search_res.status_code, 200)
        found_titles = [it["title"] for it in search_res.json()["items"]]
        self.assertIn("Electricity Statement August", found_titles)

        # Related knowledge graph lookup
        related = self.client.get(f"/api/items/{bill_id}/related")
        self.assertEqual(related.status_code, 200)
        self.assertTrue(any(r["title"] == "Home Repairs Note" for r in related.json()["related"]))

        # Scoped Ask AI + history persistence
        ask_scoped = self.client.post(
            "/api/ask",
            json={"question": "How much was the power bill?", "collection_id": col_id},
        )
        self.assertEqual(ask_scoped.status_code, 200)
        self.assertTrue(len(self.client.get("/api/ask/history").json()["history"]) >= 1)

        # Duplicate task merge
        t1 = self.client.post("/api/tasks", json={"title": "Review Q4 Contract", "priority": "medium"}).json()
        t2 = self.client.post(
            "/api/tasks",
            json={"title": "Review Q4 Contract", "priority": "high", "due_label": "Monday"},
        ).json()
        tasks_payload = self.client.get("/api/tasks", params={"status": "pending"}).json()
        self.assertTrue(len(tasks_payload["duplicate_groups"]) >= 1)
        merged = self.client.post(
            "/api/tasks/merge",
            json={"keep_task_id": t1["id"], "merge_task_ids": [t2["id"]]},
        )
        self.assertEqual(merged.status_code, 200)
        self.assertEqual(merged.json()["due_label"], "Monday")
        self.assertEqual(merged.json()["priority"], "high")

        # Export vault -> clear item -> import vault idempotently
        exported = self.client.get("/api/backup/export").json()
        self.client.delete(f"/api/items/{bill_id}")
        reimported = self.client.post("/api/backup/import", json={"vault": exported})
        self.assertEqual(reimported.status_code, 200)
        imp = reimported.json()
        self.assertEqual(imp["imported_items"], 1)
        self.assertGreaterEqual(imp["skipped_items"], 1)

        # Rebuilding semantic index reports all active items
        rebuilt = self.client.post("/api/index/rebuild")
        self.assertEqual(rebuilt.status_code, 200)
        self.assertGreaterEqual(rebuilt.json()["indexed"], 2)


if __name__ == "__main__":
    unittest.main()
