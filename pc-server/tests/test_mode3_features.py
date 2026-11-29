"""Tests for Mode 3 PC Server pairing approval and yt-dlp real-time progress parsing."""

from __future__ import annotations

import asyncio
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

try:
    from fastapi.testclient import TestClient
    from loopcast_server.main import create_app
    HAS_FASTAPI = True
except ImportError:
    HAS_FASTAPI = False

from loopcast_server.database import StudioDatabase
from loopcast_server.security import is_private_lan_ip, validate_download_url
from loopcast_server.ytdlp_engine import YtDlpPcEngine, parse_ytdlp_progress_line


class Mode3PcServerTests(unittest.TestCase):
    @unittest.skipUnless(HAS_FASTAPI, "fastapi is not installed in this build container")
    def test_pairing_requires_pc_approval_and_issues_token_on_approve(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            app = create_app(
                data_dir=Path(tmp),
                port=8765,
                use_tls=False,
                enable_discovery=False,
                require_pc_approval=True,
            )
            with TestClient(app) as client:
                bad_resp = client.post(
                    "/api/v1/auth/pair",
                    json={"pairing_code": "000000", "device_name": "BadPhone", "device_id": "bad1"},
                )
                self.assertEqual(bad_resp.status_code, 401)

                code = app.state.loopcast["pairing_code"]
                pair_resp = client.post(
                    "/api/v1/auth/pair",
                    json={"pairing_code": code, "device_name": "Pixel 9", "device_id": "dev_pixel9"},
                )
                self.assertEqual(pair_resp.status_code, 200)
                body = pair_resp.json()
                self.assertEqual(body["status"], "PENDING_APPROVAL")
                self.assertEqual(body["token"], "")
                request_id = body["request_id"]
                self.assertTrue(request_id)

                dash = client.get("/dashboard")
                self.assertEqual(dash.status_code, 200)
                self.assertIn("Pixel 9", dash.text)
                self.assertIn(f"/api/v1/auth/pair/approve/{request_id}", dash.text)

                status_pending = client.get(f"/api/v1/auth/pair/status/{request_id}")
                self.assertEqual(status_pending.status_code, 200)
                self.assertEqual(status_pending.json()["status"], "PENDING_APPROVAL")
                self.assertIsNone(status_pending.json()["token"])

                approve_resp = client.post(f"/api/v1/auth/pair/approve/{request_id}")
                self.assertEqual(approve_resp.status_code, 200)
                self.assertEqual(approve_resp.json()["status"], "APPROVED")

                status_approved = client.get(f"/api/v1/auth/pair/status/{request_id}")
                self.assertEqual(status_approved.status_code, 200)
                approved_body = status_approved.json()
                self.assertEqual(approved_body["status"], "APPROVED")
                token = approved_body["token"]
                self.assertTrue(token)

                health = client.get("/api/v1/health", headers={"Authorization": f"Bearer {token}"})
                self.assertEqual(health.status_code, 200)
                self.assertIn("pc_id", health.json())

    @unittest.skipUnless(HAS_FASTAPI, "fastapi is not installed in this build container")
    def test_pairing_rejection_flow(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            app = create_app(
                data_dir=Path(tmp),
                port=8766,
                use_tls=False,
                enable_discovery=False,
                require_pc_approval=True,
            )
            with TestClient(app) as client:
                code = app.state.loopcast["pairing_code"]
                pair_resp = client.post(
                    "/api/v1/auth/pair",
                    json={"pairing_code": code, "device_name": "UnknownPhone", "device_id": "dev_x"},
                )
                self.assertEqual(pair_resp.status_code, 200)
                request_id = pair_resp.json()["request_id"]

                reject_resp = client.post(f"/api/v1/auth/pair/reject/{request_id}")
                self.assertEqual(reject_resp.status_code, 200)
                self.assertEqual(reject_resp.json()["status"], "REJECTED")

                status_rejected = client.get(f"/api/v1/auth/pair/status/{request_id}")
                self.assertEqual(status_rejected.status_code, 200)
                self.assertEqual(status_rejected.json()["status"], "REJECTED")
                self.assertIsNone(status_rejected.json()["token"])

    def test_security_guards_work_without_optional_web_deps(self) -> None:
        self.assertTrue(is_private_lan_ip("192.168.1.42"))
        self.assertFalse(is_private_lan_ip("8.8.8.8"))
        self.assertTrue(validate_download_url("https://example.com/watch?v=123"))
        self.assertFalse(validate_download_url("http://127.0.0.1:8765/secret"))

    def test_parse_ytdlp_progress_template_and_stages(self) -> None:
        structured = parse_ytdlp_progress_line("PROGRESS|5242880|10485760|0|1048576|5|downloading")
        self.assertIsNotNone(structured)
        assert structured is not None
        self.assertEqual(structured["downloaded_bytes"], 5242880)
        self.assertEqual(structured["total_bytes"], 10485760)
        self.assertEqual(structured["speed_bps"], 1048576)
        self.assertEqual(structured["eta_sec"], 5)
        self.assertEqual(structured["progress_percent"], 50.0)

        fallback_pct = parse_ytdlp_progress_line("[download]  42.5% of 100.00MiB at 2.00MiB/s ETA 00:28")
        self.assertIsNotNone(fallback_pct)
        assert fallback_pct is not None
        self.assertAlmostEqual(fallback_pct["progress_percent"], 42.5, places=1)

        merger = parse_ytdlp_progress_line('[Merger] Merging formats into "/tmp/out.mp4"')
        self.assertIsNotNone(merger)
        assert merger is not None
        self.assertEqual(merger["stage"], "FFmpeg merging video + audio")
        self.assertEqual(merger["file_path"], "/tmp/out.mp4")

        extractor = parse_ytdlp_progress_line("[ExtractAudio] Destination: /tmp/audio.mp3")
        self.assertIsNotNone(extractor)
        assert extractor is not None
        self.assertEqual(extractor["stage"], "FFmpeg extracting audio")
        self.assertEqual(extractor["file_path"], "/tmp/audio.mp3")

    def test_ytdlp_engine_emits_download_progress_events(self) -> None:
        events: list[dict] = []

        async def _collect(evt: dict) -> None:
            events.append(evt)

        with tempfile.TemporaryDirectory() as tmp:
            db = StudioDatabase(Path(tmp) / "test.db")
            engine = YtDlpPcEngine(Path(tmp) / "downloads", db, event_cb=_collect)
            asyncio.run(
                engine._emit_progress(
                    {
                        "task_id": "dl_123",
                        "status": "RUNNING",
                        "stage": "Downloading",
                        "progress_percent": 65.0,
                        "downloaded_bytes": 6500,
                        "total_bytes": 10000,
                        "speed_bps": 1000,
                        "eta_sec": 3,
                    }
                )
            )
            db.close()

        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["type"], "download_progress")
        self.assertEqual(events[0]["data"]["task_id"], "dl_123")
        self.assertEqual(events[0]["data"]["downloaded_bytes"], 6500)


if __name__ == "__main__":
    unittest.main()
