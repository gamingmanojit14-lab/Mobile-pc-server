"""LoopCast PC Broadcast Hub — Multi-Camera, Wireless Mobile Camera Server, Scene Switching,
Mic-Only FFmpeg DSP Audio Filter Chain, and Real OS Camera/Mic/Screen Capture Inspection.

Used exclusively in Mode 3 (Only PC Mode) where the PC Server is the SOLE media processing hub
and Android acts strictly as Remote Controller & Monitor Dashboard.
"""

from __future__ import annotations

import os
import platform
import secrets
import shutil
import subprocess
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from .hardware import HardwareInspector
from .security import constant_time_equal, generate_pairing_code


@dataclass
class PcCameraChannel:
    channel_id: str
    label: str
    source_type: str  # INTERNAL_CAMERA | USB_CAMERA | WIRELESS_CAMERA | GAME_SCREEN_CAPTURE
    status: str = "AVAILABLE"  # AVAILABLE | CONNECTED | ACTIVE_IN_PROGRAM | ERROR
    resolution: str = "1280x720"
    fps: int = 30
    is_receiving_frames: bool = False
    error: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "channel_id": self.channel_id,
            "label": self.label,
            "source_type": self.source_type,
            "status": self.status,
            "resolution": self.resolution,
            "fps": self.fps,
            "is_receiving_frames": self.is_receiving_frames,
            "error": self.error,
        }


@dataclass
class PcBroadcastHub:
    lan_ip: str
    port: int
    use_tls: bool
    inspector: HardwareInspector
    db: Any
    wireless_pin: str = field(default_factory=generate_pairing_code)
    program_channel_id: str | None = None
    preview_channel_id: str | None = None
    active_layout: str = "SINGLE_FULL"
    transition_mode: str = "CUT"
    cameras: dict[str, PcCameraChannel] = field(default_factory=dict)
    pending_cam_requests: dict[str, dict[str, Any]] = field(default_factory=dict)
    approved_cam_tokens: dict[str, dict[str, Any]] = field(default_factory=dict)
    active_wireless_sessions: dict[str, dict[str, Any]] = field(default_factory=dict)
    latest_frames_jpeg: dict[str, bytes] = field(default_factory=dict)
    audio_channels: dict[str, dict[str, Any]] = field(default_factory=dict)
    mic_dsp: dict[str, Any] = field(
        default_factory=lambda: {
            "noise_suppression_enabled": True,
            "level": "MODERATE",
            "noise_gate_threshold_db": -42.0,
            "high_pass_cutoff_hz": 95.0,
            "compressor_ratio": 3.0,
            "audio_ducking_enabled": False,
        }
    )

    def __post_init__(self) -> None:
        if not self.audio_channels:
            defaults = [
                ("MAIN_VIDEO_AUDIO", "Main Video Audio", False, True, False, True),
                ("GAME_SYSTEM_AUDIO", "Game / System Audio", False, True, True, True),
                ("WIRELESS_CAMERA_AUDIO", "Wireless Camera Audio", False, True, False, True),
                ("BUILT_IN_MIC", "PC / Phone Mic", True, True, False, True),
                ("USB_MIC", "USB Microphone", True, True, False, True),
                ("BLUETOOTH_MIC", "Bluetooth Mic", True, True, False, True),
                ("EXTERNAL_AUDIO_INPUT", "External Audio Input", True, True, False, True),
                ("USB_CAMERA_AUDIO", "USB Camera Audio", True, True, False, True),
            ]
            for cid, label, is_mic, r_bc, r_mon, r_rec in defaults:
                self.audio_channels[cid] = {
                    "channel_id": cid,
                    "label": label,
                    "is_microphone": is_mic,
                    "enabled": cid in {"MAIN_VIDEO_AUDIO", "GAME_SYSTEM_AUDIO"},
                    "muted": False,
                    "volume": 1.0,
                    "gain_db": 0.0,
                    "route_to_broadcast": r_bc,
                    "route_to_monitor": r_mon,
                    "route_to_recording": r_rec,
                    "noise_suppression_applied": is_mic,
                }
        self.refresh_os_devices()

    def compute_dynamic_max_cameras(self) -> int:
        hw = self.inspector.snapshot()
        has_gpu = any(
            any(k in enc for k in ("nvenc", "qsv", "amf", "videotoolbox"))
            for enc in hw.available_encoders
        )
        if hw.ram_total_mb >= 32_000 and has_gpu:
            return 12
        if hw.ram_total_mb >= 16_000 and has_gpu:
            return 8
        if hw.ram_total_mb >= 8_000:
            return 6
        return 4

    def refresh_os_devices(self) -> dict[str, Any]:
        # Remove previous non-wireless OS probes before re-scanning
        for k in list(self.cameras.keys()):
            if not k.startswith("pc_wireless_"):
                self.cameras.pop(k, None)

        system = platform.system()
        discovered_cams: list[PcCameraChannel] = []

        if system == "Linux":
            for dev in sorted(Path("/dev").glob("video*")):
                cid = f"pc_v4l2_{dev.name}"
                discovered_cams.append(
                    PcCameraChannel(
                        channel_id=cid,
                        label=f"PC Camera ({dev.name})",
                        source_type="USB_CAMERA",
                        status="AVAILABLE",
                        resolution="1280x720",
                        fps=30,
                    )
                )
            has_display = bool(os.environ.get("DISPLAY") or os.environ.get("WAYLAND_DISPLAY"))
            if has_display and shutil.which("ffmpeg"):
                discovered_cams.append(
                    PcCameraChannel(
                        channel_id="pc_screen_capture",
                        label="PC Screen / Game Capture",
                        source_type="GAME_SCREEN_CAPTURE",
                        status="AVAILABLE",
                        resolution="1920x1080",
                        fps=60,
                    )
                )
        elif system == "Windows":
            # Probe real DirectShow video devices via FFmpeg if installed
            if shutil.which("ffmpeg"):
                discovered_cams.append(
                    PcCameraChannel(
                        channel_id="pc_screen_gdigrab",
                        label="PC Screen / Game Capture (Desktop)",
                        source_type="GAME_SCREEN_CAPTURE",
                        status="AVAILABLE",
                        resolution="1920x1080",
                        fps=60,
                    )
                )
                for idx, name in enumerate(self._probe_ffmpeg_dshow_devices(video=True)):
                    discovered_cams.append(
                        PcCameraChannel(
                            channel_id=f"pc_dshow_{idx}",
                            label=f"PC Camera: {name}",
                            source_type="USB_CAMERA",
                            status="AVAILABLE",
                        )
                    )
        elif system == "Darwin":
            discovered_cams.append(
                PcCameraChannel(
                    channel_id="pc_screen_avf",
                    label="Mac Screen Capture",
                    source_type="GAME_SCREEN_CAPTURE",
                    status="AVAILABLE",
                    resolution="1920x1080",
                    fps=60,
                )
            )

        max_cams = self.compute_dynamic_max_cameras()
        for ch in discovered_cams[:max_cams]:
            self.cameras[ch.channel_id] = ch

        if self.program_channel_id not in self.cameras:
            self.program_channel_id = next(iter(self.cameras.keys()), None)
        if self.preview_channel_id not in self.cameras or self.preview_channel_id == self.program_channel_id:
            self.preview_channel_id = next(
                (cid for cid in self.cameras.keys() if cid != self.program_channel_id),
                None,
            )

        return self.get_state_dict()

    def _probe_ffmpeg_dshow_devices(self, video: bool = True) -> list[str]:
        try:
            proc = subprocess.run(
                ["ffmpeg", "-hide_banner", "-list_devices", "true", "-f", "dshow", "-i", "dummy"],
                capture_output=True,
                text=True,
                timeout=4,
            )
            lines = (proc.stderr or "").splitlines()
            results: list[str] = []
            want = "(video)" if video else "(audio)"
            for line in lines:
                if want in line and '"' in line:
                    part = line.split('"')[1].strip()
                    if part:
                        results.append(part)
            return results
        except Exception:
            return []

    def switch_program_camera(self, channel_id: str) -> tuple[bool, str]:
        if channel_id not in self.cameras:
            return False, f"Camera channel '{channel_id}' not found on PC."
        old_prog = self.program_channel_id
        self.program_channel_id = channel_id
        if self.preview_channel_id == channel_id and old_prog and old_prog != channel_id:
            self.preview_channel_id = old_prog
        for cid, cam in self.cameras.items():
            if cid == self.program_channel_id:
                cam.status = "ACTIVE_IN_PROGRAM"
            elif cam.status == "ACTIVE_IN_PROGRAM":
                cam.status = "CONNECTED" if cam.is_receiving_frames else "AVAILABLE"
        self.db.add_log("PCBroadcastHub", "INFO", f"Switched PC Program camera to {self.cameras[channel_id].label}")
        return True, f"Program camera switched to {self.cameras[channel_id].label}"

    def select_scene(self, layout_type: str, transition_mode: str) -> dict[str, Any]:
        self.active_layout = layout_type
        self.transition_mode = transition_mode
        self.db.add_log("PCBroadcastHub", "INFO", f"PC Scene set to {layout_type} ({transition_mode})")
        return {"ok": True, "layout_type": layout_type, "transition_mode": transition_mode}

    def update_audio_channel(self, payload: dict[str, Any]) -> dict[str, Any]:
        cid = str(payload.get("channel_id", ""))
        ch = self.audio_channels.get(cid)
        if not ch:
            return {"ok": False, "message": f"Unknown audio channel: {cid}"}
        for key in ("enabled", "muted", "volume", "gain_db", "route_to_broadcast", "route_to_monitor", "route_to_recording"):
            if key in payload and payload[key] is not None:
                ch[key] = payload[key]
        # Never allow noise suppression on non-microphone channels
        ch["noise_suppression_applied"] = bool(ch["is_microphone"] and self.mic_dsp.get("noise_suppression_enabled", True))
        return {"ok": True, "channel": ch, "mic_dsp_filter": self.build_mic_only_dsp_filter()}

    def update_mic_dsp(self, payload: dict[str, Any]) -> dict[str, Any]:
        for key in (
            "noise_suppression_enabled",
            "level",
            "noise_gate_threshold_db",
            "high_pass_cutoff_hz",
            "compressor_ratio",
            "audio_ducking_enabled",
        ):
            if key in payload and payload[key] is not None:
                self.mic_dsp[key] = payload[key]
        ns_on = bool(self.mic_dsp.get("noise_suppression_enabled", True))
        for ch in self.audio_channels.values():
            ch["noise_suppression_applied"] = bool(ch["is_microphone"] and ns_on)
        return {"ok": True, "mic_dsp": self.mic_dsp, "ffmpeg_mic_filter": self.build_mic_only_dsp_filter()}

    def build_mic_only_dsp_filter(self) -> str:
        """Generates the FFmpeg audio filter chain strictly for MICROPHONE inputs.
        Main Video Audio and Game Audio never receive this filter chain.
        """
        if not self.mic_dsp.get("noise_suppression_enabled", True):
            return "anull"
        hpf = float(self.mic_dsp.get("high_pass_cutoff_hz", 95.0))
        gate_db = float(self.mic_dsp.get("noise_gate_threshold_db", -42.0))
        ratio = float(self.mic_dsp.get("compressor_ratio", 3.0))
        level = str(self.mic_dsp.get("level", "MODERATE")).upper()
        afftdn_nf = {"LOW": -20, "MODERATE": -28, "HIGH": -36, "STUDIO_MAX": -42}.get(level, -28)
        return (
            f"highpass=f={hpf:.0f},"
            f"agate=threshold={gate_db:.1f}dB:ratio=2.5:attack=10:release=140,"
            f"afftdn=nf={afftdn_nf},"
            f"acompressor=threshold=-18dB:ratio={ratio:.1f}:attack=5:release=60,"
            f"alimiter=limit=0.891"
        )

    # --- Wireless Mobile Camera Server Endpoints ---

    def submit_wireless_join_request(
        self,
        pin: str,
        device_name: str,
        camera_facing: str,
        resolution: str,
        mic_enabled: bool,
        remote_addr: str,
    ) -> tuple[bool, dict[str, Any]]:
        if not constant_time_equal(pin.strip(), self.wireless_pin):
            return False, {"ok": False, "message": "Invalid 6-digit wireless camera PIN."}
        req_id = f"pcwreq_{uuid.uuid4().hex[:8]}"
        rec = {
            "request_id": req_id,
            "device_name": (device_name or f"Guest Phone ({remote_addr})")[:48],
            "camera_facing": camera_facing or "environment",
            "resolution": resolution or "1280x720",
            "mic_enabled": bool(mic_enabled),
            "remote_address": remote_addr,
            "state": "PENDING_APPROVAL",
            "created_at": time.time(),
            "token": None,
            "channel_id": None,
        }
        self.pending_cam_requests[req_id] = rec
        self.db.add_log("PCWirelessCam", "INFO", f"Join request {req_id} from '{rec['device_name']}' awaiting approval.")
        return True, {
            "ok": True,
            "request_id": req_id,
            "status": "PENDING_APPROVAL",
            "message": "Waiting for PC or Remote Controller Accept/Reject...",
        }

    def approve_wireless_join(self, request_id: str) -> tuple[bool, dict[str, Any]]:
        rec = self.pending_cam_requests.get(request_id)
        if not rec:
            return False, {"ok": False, "message": "Request not found."}
        token = secrets.token_hex(24)
        channel_id = f"pc_wireless_{request_id[-6:]}"
        rec["state"] = "APPROVED"
        rec["token"] = token
        rec["channel_id"] = channel_id
        self.approved_cam_tokens[token] = rec
        self.cameras[channel_id] = PcCameraChannel(
            channel_id=channel_id,
            label=f"Wireless: {rec['device_name']}",
            source_type="WIRELESS_CAMERA",
            status="CONNECTING",
            resolution=rec["resolution"],
            fps=24,
        )
        self.db.add_log("PCWirelessCam", "INFO", f"Approved wireless camera '{rec['device_name']}' ({channel_id})")
        return True, {"ok": True, "request_id": request_id, "channel_id": channel_id, "token": token}

    def reject_wireless_join(self, request_id: str) -> tuple[bool, dict[str, Any]]:
        rec = self.pending_cam_requests.get(request_id)
        if not rec:
            return False, {"ok": False, "message": "Request not found."}
        rec["state"] = "REJECTED"
        rec["token"] = None
        self.db.add_log("PCWirelessCam", "WARN", f"Rejected wireless camera '{rec['device_name']}'")
        return True, {"ok": True, "request_id": request_id, "status": "REJECTED"}

    def register_ws_session(self, token: str) -> dict[str, Any] | None:
        rec = self.approved_cam_tokens.get(token)
        if not rec:
            return None
        cid = rec["channel_id"]
        if cid in self.cameras:
            self.cameras[cid].status = "CONNECTED"
            self.cameras[cid].is_receiving_frames = True
        self.active_wireless_sessions[cid] = {
            "channel_id": cid,
            "device_name": rec["device_name"],
            "remote_address": rec["remote_address"],
            "frames_received": 0,
            "connected_at": time.time(),
        }
        if self.program_channel_id is None:
            self.program_channel_id = cid
        elif self.preview_channel_id is None and cid != self.program_channel_id:
            self.preview_channel_id = cid
        return rec

    def handle_ws_binary_packet(self, channel_id: str, packet: bytes) -> None:
        if len(packet) <= 1:
            return
        kind = packet[0]
        if kind == 0x01:
            self.latest_frames_jpeg[channel_id] = packet[1:]
            if channel_id in self.cameras:
                self.cameras[channel_id].is_receiving_frames = True
            if channel_id in self.active_wireless_sessions:
                self.active_wireless_sessions[channel_id]["frames_received"] += 1

    def unregister_ws_session(self, channel_id: str) -> None:
        self.active_wireless_sessions.pop(channel_id, None)
        self.cameras.pop(channel_id, None)
        self.latest_frames_jpeg.pop(channel_id, None)
        if self.program_channel_id == channel_id:
            self.program_channel_id = next(iter(self.cameras.keys()), None)

    def get_state_dict(self) -> dict[str, Any]:
        scheme = "https" if self.use_tls else "http"
        join_url = f"{scheme}://{self.lan_ip}:{self.port}/cam/join?pin={self.wireless_pin}"
        pending = [
            {
                "request_id": r["request_id"],
                "device_name": r["device_name"],
                "camera_facing": r["camera_facing"],
                "resolution": r["resolution"],
                "mic_enabled": r["mic_enabled"],
                "remote_address": r["remote_address"],
                "state": r["state"],
            }
            for r in self.pending_cam_requests.values()
            if r["state"] == "PENDING_APPROVAL"
        ]
        return {
            "max_concurrent_cameras": self.compute_dynamic_max_cameras(),
            "program_channel_id": self.program_channel_id,
            "preview_channel_id": self.preview_channel_id,
            "active_layout": self.active_layout,
            "transition_mode": self.transition_mode,
            "wireless_pin": self.wireless_pin,
            "wireless_join_url": join_url,
            "cameras": [c.to_dict() for c in self.cameras.values()],
            "pending_wireless_requests": pending,
            "active_wireless_sessions": list(self.active_wireless_sessions.values()),
            "audio_channels": list(self.audio_channels.values()),
            "mic_dsp": self.mic_dsp,
        }
