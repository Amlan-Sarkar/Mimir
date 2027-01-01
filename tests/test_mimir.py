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


if __name__ == "__main__":
    unittest.main()
