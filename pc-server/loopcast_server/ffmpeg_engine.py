"""Real FFmpeg streaming, continuous looping, audio mixing, recording, and batch conversion engine."""

from __future__ import annotations

import asyncio
import re
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable, Coroutine

from .database import StudioDatabase
from .hardware import HardwareInspector
from .security import (
    confine_path,
    sanitize_watermark_text,
    validate_codec,
    validate_format,
    validate_lan_media_url,
    validate_resolution,
    validate_rtmp_url,
)

PROGRESS_FRAME_RE = re.compile(r"frame=\s*(\d+)")
PROGRESS_FPS_RE = re.compile(r"fps=\s*([\d.]+)")
PROGRESS_BITRATE_RE = re.compile(r"bitrate=\s*([\d.]+)kbits/s")
PROGRESS_SPEED_RE = re.compile(r"speed=\s*([\d.]+x)")
PROGRESS_DROP_RE = re.compile(r"drop=\s*(\d+)")
PROGRESS_TIME_RE = re.compile(r"time=(\d+):(\d+):(\d+)")


@dataclass
class StreamTelemetryState:
    is_live: bool = False
    is_recording: bool = False
    task_id: str | None = None
    status: str = "Idle"
    current_media: str = "No media loaded"
    loop_iteration: int = 0
    duration_sec: int = 0
    resolution: str = "—"
    fps: float = 0.0
    bitrate_kbps: float = 0.0
    dropped_frames: int = 0
    speed: str = "0.0x"
    encoder: str = "None"
    recording_bytes: int = 0
    error: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "is_live": self.is_live,
            "is_recording": self.is_recording,
            "task_id": self.task_id,
            "status": self.status,
            "current_media": self.current_media,
            "loop_iteration": self.loop_iteration,
            "duration_sec": self.duration_sec,
            "resolution": self.resolution,
            "fps": self.fps,
            "bitrate_kbps": self.bitrate_kbps,
            "dropped_frames": self.dropped_frames,
            "speed": self.speed,
            "encoder": self.encoder,
            "recording_bytes": self.recording_bytes,
            "error": self.error,
        }


class FfmpegPcEngine:
    def __init__(
        self,
        media_root: Path,
        db: StudioDatabase,
        inspector: HardwareInspector,
        event_broadcaster: Callable[[dict[str, Any]], Coroutine[Any, Any, None]],
    ):
        self.media_root = media_root
        self.db = db
        self.inspector = inspector
        self.broadcast = event_broadcaster
        self.telemetry = StreamTelemetryState()
        self._stream_proc: asyncio.subprocess.Process | None = None
        self._record_proc: asyncio.subprocess.Process | None = None
        self._active_procs: dict[str, asyncio.subprocess.Process] = {}
        self._mic_queue: asyncio.Queue[bytes] = asyncio.Queue(maxsize=128)
        self._recording_path: Path | None = None
        self._audio_state: dict[str, Any] = {
            "video_audio_enabled": True,
            "video_volume": 1.0,
            "mic_enabled": False,
            "mic_volume": 0.85,
        }

    def push_phone_mic_pcm(self, pcm_bytes: bytes) -> None:
        if self._mic_queue.full():
            try:
                self._mic_queue.get_nowait()
            except asyncio.QueueEmpty:
                pass
        try:
            self._mic_queue.put_nowait(pcm_bytes)
        except asyncio.QueueFull:
            pass

    def update_audio_state(self, state: dict[str, Any]) -> None:
        self._audio_state.update(state)
        self.db.add_log("AudioMixer", "INFO", f"Updated mixer parameters: {state}")

    def _resolve_media_source(self, src: str) -> str:
        if src.startswith("http://"):
            if not validate_lan_media_url(src):
                raise ValueError("Direct LAN media URL must point to a private local LAN /media/ endpoint.")
            return src
        confined = confine_path(self.media_root, src)
        if not confined.exists():
            raise FileNotFoundError(f"Media file not found on PC: {src}")
        return str(confined)

    def build_stream_argv(self, req: dict[str, Any]) -> tuple[list[str], str, Path | None]:
        server_url = req["server_url"].strip()
        stream_key = req["stream_key"].strip()
        if not validate_rtmp_url(server_url):
            raise ValueError("Invalid RTMP/RTMPS server URL.")

        sources = [self._resolve_media_source(s) for s in req["media_sources"]]
        if not sources:
            raise ValueError("At least one media source is required.")

        resolution = req.get("resolution", "1280x720")
        if not validate_resolution(resolution):
            resolution = "1280x720"
        width, height = [int(x) for x in resolution.split("x")]
        fps = max(15, min(60, int(req.get("fps", 30))))
        v_bitrate = max(300, min(25000, int(req.get("video_bitrate_kbps", 3500))))
        a_bitrate = max(64, min(320, int(req.get("audio_bitrate_kbps", 128))))

        encoder = self.inspector.select_encoder(req.get("encoder_preference", "AUTOMATIC"))
        loop_mode = req.get("loop_mode", "INFINITE")
        loop_count = int(req.get("loop_count", 0))
        if loop_mode == "SEQUENTIAL":
            stream_loop = "0"
        elif loop_mode == "LIMITED_COUNT":
            stream_loop = str(max(0, loop_count - 1))
        else:
            stream_loop = "-1"

        argv = ["ffmpeg", "-hide_banner", "-loglevel", "warning", "-stats", "-re"]
        if stream_loop != "0":
            argv += ["-fflags", "+genpts"]

        if len(sources) > 1:
            manifest_dir = self.media_root / ".manifests"
            manifest_dir.mkdir(parents=True, exist_ok=True)
            manifest_file = manifest_dir / f"concat_{req['task_id']}.ffconcat"
            lines = ["ffconcat version 1.0"]
            for s in sources:
                escaped = s.replace("'", "'\\''")
                lines.append(f"file '{escaped}'")
            manifest_file.write_text("\n".join(lines), encoding="utf-8")
            argv += ["-f", "concat", "-safe", "0", "-stream_loop", stream_loop, "-i", str(manifest_file)]
        else:
            argv += ["-stream_loop", stream_loop, "-i", sources[0]]

        # Video normalization + optional watermark text filter
        v_filter = (
            f"[0:v]scale={width}:{height}:force_original_aspect_ratio=decrease,"
            f"pad={width}:{height}:(ow-iw)/2:(oh-ih)/2:color=black,"
            f"fps={fps},format=yuv420p"
        )
        if req.get("watermark_enabled") and req.get("watermark_text"):
            safe_txt = sanitize_watermark_text(req["watermark_text"])
            opacity = max(0.1, min(1.0, float(req.get("watermark_opacity", 0.8))))
            if safe_txt:
                v_filter += (
                    f",drawtext=text='{safe_txt}':fontcolor=white@{opacity}:fontsize=28:"
                    f"x=w-tw-24:y=24:box=1:boxcolor=black@0.45:boxborderw=8"
                )
        v_filter += "[vout]"

        use_video_audio = bool(req.get("video_audio_enabled", True))
        video_vol = max(0.0, min(2.0, float(req.get("video_volume", 1.0))))
        if use_video_audio:
            a_filter = f"[0:a]volume={video_vol},aresample=async=1:first_pts=0[aout]"
        else:
            a_filter = "anullsrc=channel_layout=stereo:sample_rate=48000[aout]"

        argv += [
            "-filter_complex",
            f"{v_filter};{a_filter}",
            "-map", "[vout]",
            "-map", "[aout]",
            "-c:v", encoder,
            "-b:v", f"{v_bitrate}k",
            "-maxrate", f"{int(v_bitrate * 1.15)}k",
            "-bufsize", f"{v_bitrate * 2}k",
            "-g", str(fps * 2),
        ]
        if encoder == "libx264":
            argv += ["-preset", "veryfast", "-tune", "zerolatency", "-pix_fmt", "yuv420p"]
        elif "nvenc" in encoder:
            argv += ["-preset", "p4", "-rc", "cbr"]

        argv += ["-c:a", "aac", "-b:a", f"{a_bitrate}k", "-ar", "48000", "-ac", "2"]
        if not use_video_audio:
            argv += ["-shortest"]

        cleaned_key = stream_key.lstrip("/")
        cleaned_base = server_url.rstrip("/")
        if not cleaned_key or cleaned_base.endswith(f"/{cleaned_key}"):
            target_url = cleaned_base
        else:
            target_url = f"{cleaned_base}/{cleaned_key}"
        rec_path: Path | None = None
        if req.get("record_simultaneously"):
            rec_fmt = req.get("recording_format", "mp4").lower()
            if not validate_format(rec_fmt):
                rec_fmt = "mp4"
            rec_dir = self.media_root / "recordings"
            rec_dir.mkdir(parents=True, exist_ok=True)
            rec_path = rec_dir / f"stream_{int(time.time())}.{rec_fmt}"
            argv += [
                "-flags", "+global_header",
                "-f", "tee",
                f"[f=flv:onfail=ignore]{target_url}|[f={rec_fmt}]{rec_path}",
            ]
        else:
            argv += ["-f", "flv", "-flvflags", "no_duration_filesize", target_url]

        return argv, encoder, rec_path

    async def start_stream(self, req: dict[str, Any]) -> tuple[bool, str]:
        if self._stream_proc and self._stream_proc.returncode is None:
            return False, "A live stream is already running on this PC Server. Stop it first."

        try:
            argv, encoder, rec_path = self.build_stream_argv(req)
        except Exception as exc:
            return False, str(exc)

        task_id = req["task_id"]
        self._recording_path = rec_path
        try:
            proc = await asyncio.create_subprocess_exec(
                *argv,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
            )
        except FileNotFoundError:
            return False, "FFmpeg executable not found on PC PATH. Install FFmpeg first."
        except Exception as exc:
            return False, f"Failed to launch FFmpeg: {exc}"

        # Briefly check that FFmpeg doesn't exit immediately (e.g. invalid key or missing audio stream)
        await asyncio.sleep(0.5)
        if proc.returncode is not None:
            _, err_bytes = await proc.communicate()
            err_msg = err_bytes.decode("utf-8", errors="replace").strip()
            if req.get("stream_key"):
                err_msg = err_msg.replace(req["stream_key"], "[REDACTED]")
            if req.get("video_audio_enabled", True) and (":a" in err_msg or "matches no streams" in err_msg):
                # Retry cleanly with silent audio fallback for Video-Only media sources
                fallback_req = dict(req, video_audio_enabled=False)
                argv, encoder, rec_path = self.build_stream_argv(fallback_req)
                self._recording_path = rec_path
                proc = await asyncio.create_subprocess_exec(
                    *argv, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
                )
                await asyncio.sleep(0.5)
            if proc.returncode is not None:
                return False, (err_msg.splitlines()[-1] if err_msg else f"FFmpeg exited with code {proc.returncode}")

        self._stream_proc = proc
        self._active_procs[task_id] = proc
        self.telemetry = StreamTelemetryState(
            is_live=True,
            is_recording=rec_path is not None,
            task_id=task_id,
            status=f"Live ({encoder})",
            current_media=Path(req["media_sources"][0]).name,
            loop_iteration=1,
            resolution=req.get("resolution", "1280x720"),
            encoder=encoder,
        )
        self.db.upsert_task(task_id, "STREAM", "RUNNING", 0.0, f"Live Stream ({encoder})")
        self.db.add_log("PCStream", "INFO", f"Started FFmpeg stream {task_id} with encoder {encoder}")
        asyncio.create_task(self._monitor_stream(task_id, proc, req["stream_key"]))
        return True, f"Streaming started on PC Server using {encoder}."

    async def _monitor_stream(self, task_id: str, proc: asyncio.subprocess.Process, secret_key: str) -> None:
        assert proc.stderr is not None
        last_broadcast = 0.0
        try:
            while True:
                line_bytes = await proc.stderr.readline()
                if not line_bytes:
                    break
                line = line_bytes.decode("utf-8", errors="replace").strip()
                if secret_key:
                    line = line.replace(secret_key, "[REDACTED]")
                self._parse_ffmpeg_stats(line)
                now = time.monotonic()
                if now - last_broadcast >= 1.0:
                    last_broadcast = now
                    await self.broadcast({"type": "stream_telemetry", "data": self.telemetry.to_dict()})
        finally:
            code = await proc.wait()
            self._active_procs.pop(task_id, None)
            self.telemetry.is_live = False
            self.telemetry.is_recording = False
            if code == 0:
                self.telemetry.status = "Completed"
                self.db.upsert_task(task_id, "STREAM", "COMPLETED", 1.0, "Stream finished cleanly")
            else:
                self.telemetry.status = f"Stopped (exit {code})"
                self.telemetry.error = f"FFmpeg exited with code {code}"
                self.db.upsert_task(task_id, "STREAM", "FAILED", 0.0, "Stream ended", self.telemetry.error)
            await self.broadcast({"type": "stream_telemetry", "data": self.telemetry.to_dict()})

    def _parse_ffmpeg_stats(self, line: str) -> None:
        if "fps=" in line or "time=" in line:
            m_fps = PROGRESS_FPS_RE.search(line)
            if m_fps:
                self.telemetry.fps = float(m_fps.group(1))
            m_br = PROGRESS_BITRATE_RE.search(line)
            if m_br:
                self.telemetry.bitrate_kbps = float(m_br.group(1))
            m_spd = PROGRESS_SPEED_RE.search(line)
            if m_spd:
                self.telemetry.speed = m_spd.group(1)
            m_drop = PROGRESS_DROP_RE.search(line)
            if m_drop:
                self.telemetry.dropped_frames = int(m_drop.group(1))
            m_time = PROGRESS_TIME_RE.search(line)
            if m_time:
                h, m, s = int(m_time.group(1)), int(m_time.group(2)), int(m_time.group(3))
                self.telemetry.duration_sec = h * 3600 + m * 60 + s
            if self._recording_path and self._recording_path.exists():
                self.telemetry.recording_bytes = self._recording_path.stat().st_size

    async def stop_stream(self) -> tuple[bool, str]:
        if not self._stream_proc or self._stream_proc.returncode is not None:
            self.telemetry.is_live = False
            self.telemetry.status = "Idle"
            return True, "No active stream to stop."
        self._stream_proc.terminate()
        try:
            await asyncio.wait_for(self._stream_proc.wait(), timeout=5.0)
        except asyncio.TimeoutError:
            self._stream_proc.kill()
        self.telemetry.is_live = False
        self.telemetry.is_recording = False
        self.telemetry.status = "Stopped"
        self.db.add_log("PCStream", "INFO", "Stopped PC live stream on explicit user command.")
        await self.broadcast({"type": "stream_telemetry", "data": self.telemetry.to_dict()})
        return True, "PC live stream stopped."

    async def start_conversion(self, req: dict[str, Any]) -> tuple[bool, str]:
        task_id = req["task_id"]
        try:
            src = confine_path(self.media_root, req["input_path"])
            if not src.exists():
                return False, f"Source media not found on PC: {req['input_path']}"
            out_fmt = req.get("output_format", "mp4").lower()
            if not validate_format(out_fmt):
                return False, f"Unsupported output format: {out_fmt}"
            codec = req.get("codec", "libx264")
            if not validate_codec(codec):
                return False, f"Unsupported codec: {codec}"
            out_dir = self.media_root / "converted"
            out_dir.mkdir(parents=True, exist_ok=True)
            out_file = out_dir / f"{src.stem}_{int(time.time())}.{out_fmt}"

            argv = ["ffmpeg", "-hide_banner", "-y", "-i", str(src)]
            bitrate = max(64, min(25000, int(req.get("bitrate_kbps", 2500))))
            if req.get("extract_audio"):
                argv += ["-vn", "-c:a", codec, "-b:a", f"{min(320, bitrate)}k", str(out_file)]
            else:
                res = req.get("resolution", "source")
                if validate_resolution(res):
                    w, h = res.split("x")
                    argv += ["-vf", f"scale={w}:{h}:force_original_aspect_ratio=decrease,pad={w}:{h}:(ow-iw)/2:(oh-ih)/2"]
                argv += ["-c:v", codec, "-b:v", f"{bitrate}k", "-c:a", "aac", "-b:a", "128k", str(out_file)]

            proc = await asyncio.create_subprocess_exec(
                *argv, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
            )
            self._active_procs[task_id] = proc
            self.db.upsert_task(task_id, "CONVERSION", "RUNNING", 0.1, f"Converting {src.name} -> {out_file.name}")
            asyncio.create_task(self._await_background_proc(task_id, "CONVERSION", proc, f"Converted {out_file.name}"))
            return True, f"Conversion queued: {out_file.name}"
        except Exception as exc:
            return False, str(exc)

    async def start_recording(self, task_id: str, input_rel_path: str, fmt: str) -> tuple[bool, str]:
        try:
            src = confine_path(self.media_root, input_rel_path)
            if not src.exists():
                return False, f"Input media missing on PC: {input_rel_path}"
            if not validate_format(fmt):
                fmt = "mp4"
            rec_dir = self.media_root / "recordings"
            rec_dir.mkdir(parents=True, exist_ok=True)
            out_file = rec_dir / f"rec_{int(time.time())}.{fmt}"
            argv = ["ffmpeg", "-hide_banner", "-y", "-i", str(src), "-c", "copy", "-f", fmt, str(out_file)]
            proc = await asyncio.create_subprocess_exec(
                *argv, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
            )
            self._record_proc = proc
            self._active_procs[task_id] = proc
            self.telemetry.is_recording = True
            self.db.upsert_task(task_id, "RECORDING", "RUNNING", 0.1, f"Recording {out_file.name}")
            asyncio.create_task(self._await_background_proc(task_id, "RECORDING", proc, f"Saved {out_file.name}"))
            return True, f"Recording started -> {out_file.name}"
        except Exception as exc:
            return False, str(exc)

    async def stop_recording(self) -> tuple[bool, str]:
        if self._record_proc and self._record_proc.returncode is None:
            self._record_proc.terminate()
        self.telemetry.is_recording = False
        return True, "PC recording stopped."

    async def cancel_task(self, task_id: str) -> bool:
        proc = self._active_procs.pop(task_id, None)
        if proc and proc.returncode is None:
            proc.terminate()
            self.db.upsert_task(task_id, "TASK", "CANCELLED", 0.0, "Cancelled by user")
            return True
        return False

    async def _await_background_proc(
        self, task_id: str, task_type: str, proc: asyncio.subprocess.Process, success_msg: str
    ) -> None:
        _, stderr = await proc.communicate()
        self._active_procs.pop(task_id, None)
        if task_type == "RECORDING":
            self.telemetry.is_recording = False
        if proc.returncode == 0:
            self.db.upsert_task(task_id, task_type, "COMPLETED", 1.0, success_msg)
        else:
            err = stderr.decode("utf-8", errors="replace").strip()[-300:]
            self.db.upsert_task(task_id, task_type, "FAILED", 0.0, f"{task_type} failed", err)
