"""Tests for Mode 3 (Only PC Mode) PcBroadcastHub, Mic-Only FFmpeg DSP, and Wireless Camera endpoints."""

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

from loopcast_server.broadcast_hub import PcBroadcastHub
from loopcast_server.database import StudioDatabase
from loopcast_server.hardware import HardwareInspector, HardwareSnapshot


class _FakeInspector(HardwareInspector):
    def __init__(self, ram_mb: int = 32768, encoders: list[str] | None = None) -> None:
        self._snap = HardwareSnapshot(
            cpu_info="Ryzen 9 12-Core",
            gpu_info="NVIDIA RTX 4070",
            ffmpeg_version="6.1",
            ytdlp_version="2025.01.01",
            available_encoders=encoders if encoders is not None else ["h264_nvenc", "libx264"],
            cpu_percent=12.0,
            gpu_percent=8.0,
            ram_used_mb=4096,
            ram_total_mb=ram_mb,
            vram_used_mb=1024,
            vram_total_mb=8192,
            storage_free_gb=250.0,
            storage_total_gb=512.0,
            gpu_temp_c=52.0,
            net_kbps=1200.0,
        )

    def snapshot(self) -> HardwareSnapshot:
        return self._snap


class BroadcastHubTests(unittest.TestCase):
    def test_dynamic_camera_cap_scales_with_ram_and_gpu_encoders(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            db = StudioDatabase(Path(tmp) / "hub.db")
            try:
                hub_high = PcBroadcastHub(
                    lan_ip="192.168.1.10",
                    port=8765,
                    use_tls=False,
                    inspector=_FakeInspector(ram_mb=32768, encoders=["h264_nvenc", "libx264"]),
                    db=db,
                )
                self.assertEqual(hub_high.compute_dynamic_max_cameras(), 12)

                hub_mid = PcBroadcastHub(
                    lan_ip="192.168.1.10",
                    port=8765,
                    use_tls=False,
                    inspector=_FakeInspector(ram_mb=8192, encoders=["libx264"]),
                    db=db,
                )
                self.assertEqual(hub_mid.compute_dynamic_max_cameras(), 6)

                hub_low = PcBroadcastHub(
                    lan_ip="192.168.1.10",
                    port=8765,
                    use_tls=False,
                    inspector=_FakeInspector(ram_mb=4096, encoders=["libx264"]),
                    db=db,
                )
                self.assertEqual(hub_low.compute_dynamic_max_cameras(), 4)
            finally:
                db.close()

    def test_mic_only_dsp_filter_never_applies_to_game_or_main_video_audio(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            db = StudioDatabase(Path(tmp) / "dsp.db")
            try:
                hub = PcBroadcastHub(
                    lan_ip="192.168.1.10",
                    port=8765,
                    use_tls=False,
                    inspector=_FakeInspector(),
                    db=db,
                )
                self.assertFalse(hub.audio_channels["MAIN_VIDEO_AUDIO"]["noise_suppression_applied"])
                self.assertFalse(hub.audio_channels["GAME_SYSTEM_AUDIO"]["noise_suppression_applied"])
                self.assertTrue(hub.audio_channels["BUILT_IN_MIC"]["noise_suppression_applied"])

                # Attempt to force NS on GAME_SYSTEM_AUDIO must remain false
                hub.update_audio_channel({"channel_id": "GAME_SYSTEM_AUDIO", "volume": 0.9, "noise_suppression_applied": True})
                self.assertFalse(hub.audio_channels["GAME_SYSTEM_AUDIO"]["noise_suppression_applied"])

                res = hub.update_mic_dsp({"noise_suppression_enabled": True, "level": "STUDIO_MAX", "high_pass_cutoff_hz": 120.0})
                flt = res["ffmpeg_mic_filter"]
                self.assertIn("highpass=f=120", flt)
                self.assertIn("afftdn=nf=-42", flt)
                self.assertIn("acompressor=", flt)
                self.assertIn("alimiter=", flt)

                off = hub.update_mic_dsp({"noise_suppression_enabled": False})
                self.assertEqual(off["ffmpeg_mic_filter"], "anull")
                self.assertFalse(hub.audio_channels["BUILT_IN_MIC"]["noise_suppression_applied"])
            finally:
                db.close()

    @unittest.skipUnless(HAS_FASTAPI, "fastapi is not installed in this build container")
    def test_fastapi_broadcast_hub_and_wireless_camera_routes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            app = create_app(
                data_dir=Path(tmp),
                port=8770,
                use_tls=False,
                enable_discovery=False,
                require_pc_approval=False,
            )
            with TestClient(app) as client:
                code = app.state.loopcast["pairing_code"]
                pair_resp = client.post(
                    "/api/v1/auth/pair",
                    json={"pairing_code": code, "device_name": "RemotePhone", "device_id": "rem1"},
                )
                self.assertEqual(pair_resp.status_code, 200)
                token = pair_resp.json()["token"]
                headers = {"Authorization": f"Bearer {token}"}

                state_resp = client.get("/api/v1/broadcast/state", headers=headers)
                self.assertEqual(state_resp.status_code, 200)
                state = state_resp.json()
                cam_pin = state["wireless_pin"]
                self.assertEqual(len(cam_pin), 6)
                self.assertEqual(len(state["audio_channels"]), 8)

                # Join HTML page renders cleanly
                join_page = client.get(f"/cam/join?pin={cam_pin}")
                self.assertEqual(join_page.status_code, 200)
                self.assertIn("LoopCast Wireless Camera", join_page.text)

                # Wrong PIN fails with 401
                bad_cam = client.post(
                    "/api/v1/cam/join-request",
                    json={"pin": "000000", "device_name": "FakeCam"},
                )
                self.assertEqual(bad_cam.status_code, 401)

                # Valid PIN enters PENDING_APPROVAL
                good_cam = client.post(
                    "/api/v1/cam/join-request",
                    json={"pin": cam_pin, "device_name": "Pixel Secondary", "camera_facing": "environment", "resolution": "1280x720"},
                )
                self.assertEqual(good_cam.status_code, 200)
                req_id = good_cam.json()["request_id"]
                self.assertEqual(good_cam.json()["status"], "PENDING_APPROVAL")

                # Approve from Remote Controller
                approve = client.post(f"/api/v1/broadcast/wireless/approve/{req_id}", headers=headers)
                self.assertEqual(approve.status_code, 200)
                cam_token = approve.json()["token"]
                cam_chan = approve.json()["channel_id"]

                status_check = client.get(f"/api/v1/cam/join-status/{req_id}")
                self.assertEqual(status_check.status_code, 200)
                self.assertEqual(status_check.json()["status"], "APPROVED")
                self.assertEqual(status_check.json()["token"], cam_token)

                # Stream binary JPEG packet over WebSocket
                with client.websocket_connect(f"/ws/cam/ingest?token={cam_token}") as ws:
                    ws.send_bytes(b"\x01\xff\xd8\xff\xd9")

                # Switch program camera & scene
                switch = client.post(
                    "/api/v1/broadcast/cameras/switch",
                    headers=headers,
                    json={"channel_id": cam_chan},
                )
                self.assertEqual(switch.status_code, 200)
                self.assertTrue(switch.json()["ok"])

                scene = client.post(
                    "/api/v1/broadcast/scene",
                    headers=headers,
                    json={"layout_type": "GAME_WITH_FACECAM", "transition_mode": "FADE"},
                )
                self.assertEqual(scene.status_code, 200)
                self.assertEqual(scene.json()["layout_type"], "GAME_WITH_FACECAM")

                dsp = client.post(
                    "/api/v1/broadcast/audio/dsp",
                    headers=headers,
                    json={"noise_suppression_enabled": True, "level": "HIGH", "audio_ducking_enabled": True},
                )
                self.assertEqual(dsp.status_code, 200)
                self.assertIn("afftdn=nf=-36", dsp.json()["ffmpeg_mic_filter"])


if __name__ == "__main__":
    unittest.main()
