"""LoopCast Studio PC Processing Server — FastAPI + WebSocket + UDP LAN Discovery + Local Dashboard.

Security Guarantees:
- Binds strictly to local LAN / loopback IP by default (never public internet).
- Rejects non-private client IPs.
- Enforces Bearer token authentication on all protected routes and WebSockets.
- Never exposes arbitrary shell execution.
- Confines all media file paths inside configured media_root.
- PC jobs continue running independently even if the Android controller disconnects.
"""

from __future__ import annotations

import asyncio
import hashlib
import html
import json
import os
import signal
import socket
import time
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, HTMLResponse, RedirectResponse
from pydantic import BaseModel

from .database import StudioDatabase
from .ffmpeg_engine import FfmpegPcEngine
from .hardware import HardwareInspector
from .security import (
    SlidingWindowRateLimiter,
    confine_path,
    constant_time_equal,
    detect_primary_lan_ip,
    generate_bearer_token,
    generate_pairing_code,
    hash_token,
    is_private_lan_ip,
    sanitize_filename,
)
from .broadcast_hub import PcBroadcastHub
from .ytdlp_engine import YtDlpPcEngine

DISCOVERY_UDP_PORT = 47821


class PairRequest(BaseModel):
    pairing_code: str
    device_name: str
    device_id: str


class StartStreamRequest(BaseModel):
    task_id: str
    platform: str
    server_url: str
    stream_key: str
    media_sources: list[str]
    resolution: str = "1280x720"
    fps: int = 30
    video_bitrate_kbps: int = 3500
    audio_bitrate_kbps: int = 128
    encoder_preference: str = "AUTOMATIC"
    loop_mode: str = "INFINITE"
    loop_count: int = 0
    transition_type: str = "DIRECT_CUT"
    transition_duration_sec: float = 1.0
    video_audio_enabled: bool = True
    video_volume: float = 1.0
    mic_enabled: bool = False
    mic_volume: float = 0.85
    mic_source: str = "ANDROID_PHONE"
    watermark_enabled: bool = False
    watermark_text: str = ""
    watermark_logo: str = ""
    watermark_position: str = "TOP_RIGHT"
    watermark_opacity: float = 0.8
    watermark_duration_sec: int = 0
    record_simultaneously: bool = False
    recording_format: str = "mp4"


class DownloadProbeRequest(BaseModel):
    url: str


class StartDownloadRequest(BaseModel):
    task_id: str
    url: str
    format_id: str = ""
    audio_only: bool = False
    extract_mp3: bool = False
    remux_mp4: bool = True


class ConvertRequest(BaseModel):
    task_id: str
    input_path: str
    output_format: str = "mp4"
    resolution: str = "1280x720"
    bitrate_kbps: int = 2500
    codec: str = "libx264"
    extract_audio: bool = False


class AudioMixUpdate(BaseModel):
    video_audio_enabled: bool = True
    video_volume: float = 1.0
    video_gain_db: float = 0.0
    mic_enabled: bool = False
    mic_volume: float = 0.85
    mic_gain_db: float = 0.0
    mic_source: str = "ANDROID_PHONE"


class PlaylistSyncPayload(BaseModel):
    playlist_id: int
    name: str
    loop_mode: str
    loop_count: int
    transition_type: str
    transition_duration_sec: float
    video_volume: float
    mic_volume: float
    items: list[dict[str, Any]]


class ScheduleSyncPayload(BaseModel):
    schedule_id: int
    action_type: str
    playlist_id: int | None = None
    start_epoch_ms: int
    duration_minutes: int
    recurrence: str
    enabled: bool = True
    record_stream: bool = False


class _UdpDiscoveryProtocol(asyncio.DatagramProtocol):
    def __init__(self, hostname: str, ip: str, port: int, use_tls: bool):
        self.hostname = hostname
        self.ip = ip
        self.port = port
        self.use_tls = use_tls
        self.transport: asyncio.DatagramTransport | None = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self.transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
        if data.strip() == b"LOOPCAST_DISCOVER_V1" and is_private_lan_ip(addr[0]):
            reply = json.dumps(
                {
                    "service": "loopcast-pc-server",
                    "hostname": self.hostname,
                    "ip": self.ip,
                    "port": self.port,
                    "tls": self.use_tls,
                }
            ).encode("utf-8")
            if self.transport:
                self.transport.sendto(reply, addr)


def create_app(
    data_dir: Path | None = None,
    port: int = 8765,
    use_tls: bool = False,
    enable_discovery: bool = True,
    require_pc_approval: bool = True,
) -> FastAPI:
    root_dir = (data_dir or Path.home() / "LoopCastServer").resolve()
    media_root = root_dir / "media"
    media_root.mkdir(parents=True, exist_ok=True)
    (media_root / "uploads").mkdir(exist_ok=True)
    (media_root / "downloads").mkdir(exist_ok=True)
    (media_root / "recordings").mkdir(exist_ok=True)
    (media_root / "converted").mkdir(exist_ok=True)

    db = StudioDatabase(root_dir / "loopcast_pc.db")
    hostname = socket.gethostname() or "LoopCast-PC"
    lan_ip = detect_primary_lan_ip()
    pc_id = f"pc_{uuid.uuid5(uuid.NAMESPACE_DNS, hostname).hex[:12]}"
    inspector = HardwareInspector(str(media_root))
    rate_limiter = SlidingWindowRateLimiter(max_requests=180, window_seconds=60)
    ws_clients: set[WebSocket] = set()
    pending_pairings: dict[str, dict[str, Any]] = {}
    state: dict[str, Any] = {
        "pairing_code": generate_pairing_code(),
        "port": port,
        "use_tls": use_tls,
        "lan_ip": lan_ip,
        "hostname": hostname,
        "pc_id": pc_id,
        "require_pc_approval": require_pc_approval,
    }

    async def broadcast_event(event: dict[str, Any]) -> None:
        stale = []
        text = json.dumps(event)
        for ws in list(ws_clients):
            try:
                await ws.send_text(text)
            except Exception:
                stale.append(ws)
        for ws in stale:
            ws_clients.discard(ws)

    ffmpeg_engine = FfmpegPcEngine(media_root, db, inspector, broadcast_event)
    ytdlp_engine = YtDlpPcEngine(media_root / "downloads", db, broadcast_event)

    async def scheduler_loop() -> None:
        while True:
            await asyncio.sleep(15.0)
            now_ms = int(time.time() * 1000)
            for sched in db.get_due_schedules(now_ms):
                db.add_log("PCScheduler", "INFO", f"Triggered scheduled job #{sched['schedule_id']} ({sched['action_type']})")
                next_ms: int | None = None
                if sched["recurrence"] == "DAILY":
                    next_ms = sched["start_epoch_ms"] + 86_400_000
                elif sched["recurrence"] == "WEEKLY":
                    next_ms = sched["start_epoch_ms"] + 7 * 86_400_000
                db.mark_schedule_triggered(sched["schedule_id"], now_ms, next_ms)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        udp_transport = None
        sched_task = asyncio.create_task(scheduler_loop())
        if enable_discovery:
            try:
                loop = asyncio.get_running_loop()
                udp_transport, _ = await loop.create_datagram_endpoint(
                    lambda: _UdpDiscoveryProtocol(hostname, lan_ip, port, use_tls),
                    local_addr=("0.0.0.0", DISCOVERY_UDP_PORT),
                    allow_broadcast=True,
                )
            except OSError as exc:
                db.add_log("Discovery", "WARN", f"UDP LAN discovery port {DISCOVERY_UDP_PORT} busy: {exc}")
        db.add_log("Server", "INFO", f"LoopCast PC Server online at {lan_ip}:{port} (pairing code active)")
        try:
            yield
        finally:
            sched_task.cancel()
            if udp_transport:
                udp_transport.close()
            db.close()

    app = FastAPI(title="LoopCast Studio PC Server", version="1.0.0", lifespan=lifespan)
    app.state.loopcast = state
    app.state.db = db
    app.state.media_root = media_root
    app.state.ffmpeg_engine = ffmpeg_engine
    app.state.pending_pairings = pending_pairings

    @app.middleware("http")
    async def lan_and_rate_limit_guard(request: Request, call_next):
        client_ip = request.client.host if request.client else "127.0.0.1"
        if client_ip != "testclient" and not is_private_lan_ip(client_ip):
            raise HTTPException(status_code=403, detail="Remote public access is blocked by default.")
        if not rate_limiter.allow(client_ip):
            raise HTTPException(status_code=429, detail="Rate limit exceeded.")
        return await call_next(request)

    def require_auth(authorization: str | None = Header(default=None)) -> dict[str, Any]:
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=401, detail="Missing Bearer authentication token.")
        raw_token = authorization.removeprefix("Bearer ").strip()
        device = db.find_device_by_token_hash(hash_token(raw_token))
        if not device:
            raise HTTPException(status_code=401, detail="Invalid or revoked authentication token.")
        return device

    # --- PC Local Web Dashboard (localhost / LAN view) ---

    @app.get("/dashboard", response_class=HTMLResponse)
    async def local_dashboard():
        hw = inspector.snapshot()
        qr_uri = f"loopcast://pair?ip={lan_ip}&port={port}&code={state['pairing_code']}&tls={1 if use_tls else 0}"
        pending_rows = "".join(
            f"<tr><td>{html.escape(req['device_name'])}</td><td class='mono'>{html.escape(req['device_id'])}</td>"
            f"<td>{html.escape(req['status'])}</td>"
            f"<td>"
            f"<form method='post' action='/api/v1/auth/pair/approve/{html.escape(rid)}?redirect=1' style='display:inline'>"
            f"<button type='submit' style='background:#16a34a;color:#fff;border:none;padding:6px 12px;border-radius:6px;cursor:pointer'>Approve</button></form> "
            f"<form method='post' action='/api/v1/auth/pair/reject/{html.escape(rid)}?redirect=1' style='display:inline'>"
            f"<button type='submit' style='background:#dc2626;color:#fff;border:none;padding:6px 12px;border-radius:6px;cursor:pointer'>Reject</button></form>"
            f"</td></tr>"
            for rid, req in pending_pairings.items()
            if req["status"] == "PENDING_APPROVAL"
        )
        tasks_rows = "".join(
            f"<tr><td>{html.escape(t['task_id'])}</td><td>{html.escape(t['task_type'])}</td>"
            f"<td>{html.escape(t['status'])}</td><td>{html.escape(t['summary'])}</td></tr>"
            for t in db.list_tasks(15)
        )
        logs_rows = "".join(
            f"<div>[{html.escape(l['level'])}] [{html.escape(l['source'])}] {html.escape(l['message'])}</div>"
            for l in db.get_logs(25)
        )
        return HTMLResponse(
            f"""<!doctype html>
<html><head><meta charset="utf-8"><meta http-equiv="refresh" content="6"><title>LoopCast Studio PC Server</title>
<style>
body{{background:#090c12;color:#f1f5fa;font-family:system-ui,sans-serif;margin:24px;}}
.card{{background:#111622;border:1px solid #263147;border-radius:12px;padding:16px;margin-bottom:16px;}}
.code{{font-family:monospace;font-size:28px;color:#00d4ff;letter-spacing:4px;}}
.mono{{font-family:monospace;font-size:13px;color:#9aa8be;}}
table{{width:100%;border-collapse:collapse;}} td,th{{border-bottom:1px solid #263147;padding:8px;text-align:left;}}
</style></head><body>
<h1>LoopCast Studio — PC Processing Server</h1>
<div class="card">
  <h2>Server &amp; Pairing</h2>
  <p><b>Status:</b> Running &bull; <b>LAN IP:</b> {html.escape(lan_ip)} &bull; <b>Port:</b> {port} &bull; <b>PC Approval Required:</b> {'Yes' if state['require_pc_approval'] else 'Auto-Approve'}</p>
  <p><b>6-Digit Pairing Code:</b> <span class="code">{html.escape(state['pairing_code'])}</span></p>
  <p class="mono"><b>QR Pairing URI:</b> {html.escape(qr_uri)}</p>
</div>
<div class="card">
  <h2>Pending Mobile Connection Approvals</h2>
  <table><tr><th>Device</th><th>Device ID</th><th>Status</th><th>Action</th></tr>{pending_rows or '<tr><td colspan=4>No pending mobile pairing requests</td></tr>'}</table>
</div>
<div class="card">
  <h2>Hardware &amp; Processing Engine</h2>
  <p><b>CPU:</b> {html.escape(hw.cpu_info)} ({hw.cpu_percent:.0f}%)</p>
  <p><b>GPU:</b> {html.escape(hw.gpu_info)} &bull; <b>Encoders:</b> {html.escape(', '.join(hw.available_encoders) or 'libx264')}</p>
  <p><b>RAM:</b> {hw.ram_used_mb} / {hw.ram_total_mb} MB &bull; <b>Storage Free:</b> {hw.storage_free_gb} / {hw.storage_total_gb} GB</p>
  <p><b>FFmpeg:</b> {html.escape(hw.ffmpeg_version)} &bull; <b>yt-dlp:</b> {html.escape(hw.ytdlp_version)}</p>
</div>
<div class="card"><h2>Active &amp; Recent Jobs</h2><table><tr><th>ID</th><th>Type</th><th>Status</th><th>Summary</th></tr>{tasks_rows or '<tr><td colspan=4>No jobs yet</td></tr>'}</table></div>
<div class="card"><h2>Recent Logs</h2><div class="mono">{logs_rows or 'No logs'}</div></div>
</body></html>"""
        )

    # --- Authentication & Pairing (with PC-Side Approval Support) ---

    @app.post("/api/v1/auth/pair")
    async def pair_device(body: PairRequest):
        if not constant_time_equal(body.pairing_code.strip(), state["pairing_code"]):
            db.add_log("Auth", "WARN", f"Rejected pairing attempt from {body.device_name}")
            raise HTTPException(status_code=401, detail="Invalid pairing code.")
        state["pairing_code"] = generate_pairing_code()  # rotate after submission
        if not state["require_pc_approval"]:
            raw_token = generate_bearer_token()
            db.save_trusted_device(body.device_id[:64], body.device_name[:80], hash_token(raw_token))
            db.add_log("Auth", "INFO", f"Paired trusted Android controller: {body.device_name}")
            return {
                "token": raw_token,
                "pc_id": pc_id,
                "hostname": hostname,
                "port": port,
                "status": "APPROVED",
                "request_id": None,
                "message": f"Paired with {hostname}",
            }

        request_id = f"pair_{uuid.uuid4().hex[:12]}"
        pending_pairings[request_id] = {
            "request_id": request_id,
            "device_id": body.device_id[:64],
            "device_name": body.device_name[:80],
            "status": "PENDING_APPROVAL",
            "created_at": time.time(),
            "token": None,
            "message": "Awaiting confirmation on PC Server dashboard.",
        }
        db.add_log("Auth", "INFO", f"Pairing request {request_id} from '{body.device_name}' awaiting PC approval.")
        return {
            "token": "",
            "pc_id": pc_id,
            "hostname": hostname,
            "port": port,
            "status": "PENDING_APPROVAL",
            "request_id": request_id,
            "message": f"Approve '{body.device_name}' in {hostname} dashboard to finish pairing.",
        }

    @app.get("/api/v1/auth/pair/status/{request_id}")
    async def pair_approval_status(request_id: str):
        rec = pending_pairings.get(request_id)
        if not rec:
            raise HTTPException(status_code=404, detail="Pairing request not found.")
        if rec["status"] == "PENDING_APPROVAL" and (time.time() - rec["created_at"]) > 300:
            rec["status"] = "EXPIRED"
            rec["message"] = "Pairing approval timed out."
        return {
            "request_id": request_id,
            "status": rec["status"],
            "token": rec["token"] if rec["status"] == "APPROVED" else None,
            "pc_id": pc_id,
            "hostname": hostname,
            "port": port,
            "message": rec.get("message"),
        }

    @app.post("/api/v1/auth/pair/approve/{request_id}")
    async def approve_pairing(request_id: str, redirect: int = Query(0)):
        rec = pending_pairings.get(request_id)
        if not rec:
            raise HTTPException(status_code=404, detail="Pairing request not found.")
        if rec["status"] != "PENDING_APPROVAL":
            raise HTTPException(status_code=400, detail=f"Pairing request already {rec['status']}.")
        raw_token = generate_bearer_token()
        db.save_trusted_device(rec["device_id"], rec["device_name"], hash_token(raw_token))
        rec["status"] = "APPROVED"
        rec["token"] = raw_token
        rec["message"] = f"Approved by PC Server ({hostname})."
        db.add_log("Auth", "INFO", f"Approved mobile controller '{rec['device_name']}' ({request_id}).")
        if redirect:
            return RedirectResponse(url="/dashboard", status_code=303)
        return {"ok": True, "request_id": request_id, "status": "APPROVED", "message": rec["message"]}

    @app.post("/api/v1/auth/pair/reject/{request_id}")
    async def reject_pairing(request_id: str, redirect: int = Query(0)):
        rec = pending_pairings.get(request_id)
        if not rec:
            raise HTTPException(status_code=404, detail="Pairing request not found.")
        rec["status"] = "REJECTED"
        rec["token"] = None
        rec["message"] = f"Connection request denied by {hostname}."
        db.add_log("Auth", "WARN", f"Rejected mobile controller '{rec['device_name']}' ({request_id}).")
        if redirect:
            return RedirectResponse(url="/dashboard", status_code=303)
        return {"ok": True, "request_id": request_id, "status": "REJECTED", "message": rec["message"]}

    @app.post("/api/v1/auth/revoke")
    async def revoke_token(authorization: str | None = Header(default=None), _dev: dict = Depends(require_auth)):
        raw_token = (authorization or "").removeprefix("Bearer ").strip()
        db.revoke_token_hash(hash_token(raw_token))
        db.add_log("Auth", "INFO", "Revoked controller authentication token.")
        return {"ok": True, "message": "Token revoked."}

    # --- Health & System Telemetry ---

    @app.get("/api/v1/health")
    async def health(_dev: dict = Depends(require_auth)):
        hw = inspector.snapshot()
        active_jobs = sum(1 for t in db.list_tasks(50) if t["status"] in {"QUEUED", "STARTING", "RUNNING"})
        return {
            "status": "Running",
            "hostname": hostname,
            "ip_address": lan_ip,
            "port": port,
            "ffmpeg_version": hw.ffmpeg_version,
            "ytdlp_version": hw.ytdlp_version,
            "cpu_info": hw.cpu_info,
            "gpu_info": hw.gpu_info,
            "available_encoders": hw.available_encoders,
            "active_jobs": active_jobs,
            "media_dir": str(media_root),
            "cpu_percent": hw.cpu_percent,
            "gpu_percent": hw.gpu_percent,
            "ram_used_mb": hw.ram_used_mb,
            "ram_total_mb": hw.ram_total_mb,
            "vram_used_mb": hw.vram_used_mb,
            "vram_total_mb": hw.vram_total_mb,
            "storage_free_gb": hw.storage_free_gb,
            "storage_total_gb": hw.storage_total_gb,
            "gpu_temp_c": hw.gpu_temp_c,
            "net_kbps": hw.net_kbps,
        }

    # --- Streaming, Recording & Audio Mixer ---

    @app.get("/api/v1/stream/status")
    async def stream_status(_dev: dict = Depends(require_auth)):
        return ffmpeg_engine.telemetry.to_dict()

    @app.post("/api/v1/stream/start")
    async def stream_start(body: StartStreamRequest, _dev: dict = Depends(require_auth)):
        ok, msg = await ffmpeg_engine.start_stream(body.model_dump())
        return {"ok": ok, "message": msg, "task_id": body.task_id if ok else None}

    @app.post("/api/v1/stream/stop")
    async def stream_stop(_dev: dict = Depends(require_auth)):
        ok, msg = await ffmpeg_engine.stop_stream()
        return {"ok": ok, "message": msg}

    @app.post("/api/v1/stream/restart")
    async def stream_restart(body: StartStreamRequest, _dev: dict = Depends(require_auth)):
        await ffmpeg_engine.stop_stream()
        ok, msg = await ffmpeg_engine.start_stream(body.model_dump())
        return {"ok": ok, "message": msg, "task_id": body.task_id if ok else None}

    @app.post("/api/v1/recording/start")
    async def recording_start(body: dict[str, str], _dev: dict = Depends(require_auth)):
        task_id = body.get("task_id") or f"rec_{uuid.uuid4().hex[:8]}"
        ok, msg = await ffmpeg_engine.start_recording(
            task_id, body.get("input_path", ""), body.get("format", "mp4")
        )
        return {"ok": ok, "message": msg, "task_id": task_id if ok else None}

    @app.post("/api/v1/recording/stop")
    async def recording_stop(_dev: dict = Depends(require_auth)):
        ok, msg = await ffmpeg_engine.stop_recording()
        return {"ok": ok, "message": msg}

    @app.post("/api/v1/audio/mixer")
    async def audio_mixer_update(body: AudioMixUpdate, _dev: dict = Depends(require_auth)):
        ffmpeg_engine.update_audio_state(body.model_dump())
        return {"ok": True, "message": "Audio mixer updated."}

    # --- Downloader (yt-dlp) ---

    @app.post("/api/v1/downloader/probe")
    async def download_probe(body: DownloadProbeRequest, _dev: dict = Depends(require_auth)):
        try:
            return await ytdlp_engine.probe_url(body.url)
        except Exception as exc:
            raise HTTPException(status_code=400, detail=str(exc))

    @app.post("/api/v1/downloader/start")
    async def download_start(body: StartDownloadRequest, _dev: dict = Depends(require_auth)):
        ok, msg = await ytdlp_engine.start_download(
            body.task_id, body.url, body.format_id, body.audio_only, body.extract_mp3, body.remux_mp4
        )
        return {"ok": ok, "message": msg, "task_id": body.task_id if ok else None}

    @app.post("/api/v1/downloader/update")
    async def download_update(_dev: dict = Depends(require_auth)):
        ok, msg = await ytdlp_engine.update_ytdlp()
        inspector.probe_ytdlp_version(force=True)
        return {"ok": ok, "message": msg}

    # --- Batch Converter ---

    @app.post("/api/v1/converter/start")
    async def converter_start(body: ConvertRequest, _dev: dict = Depends(require_auth)):
        ok, msg = await ffmpeg_engine.start_conversion(body.model_dump())
        return {"ok": ok, "message": msg, "task_id": body.task_id if ok else None}

    # --- Media Library, Verified Upload & Download Back to Phone ---

    @app.get("/api/v1/media/list")
    async def list_media(_dev: dict = Depends(require_auth)):
        items = []
        for path in sorted(media_root.rglob("*")):
            if path.is_file() and not path.name.startswith(".") and ".manifests" not in path.parts:
                rel = path.relative_to(media_root).as_posix()
                stat = path.stat()
                items.append(
                    {
                        "relative_path": rel,
                        "name": path.name,
                        "size_bytes": stat.st_size,
                        "modified_at": int(stat.st_mtime * 1000),
                        "sha256": None,
                    }
                )
        return items

    @app.post("/api/v1/media/upload")
    async def upload_media(
        request: Request,
        filename: str = Query(...),
        folder: str = Query("uploads"),
        _dev: dict = Depends(require_auth),
    ):
        safe_folder = sanitize_filename(folder) or "uploads"
        safe_name = sanitize_filename(filename)
        rel_path = f"{safe_folder}/{safe_name}"
        try:
            dest = confine_path(media_root, rel_path)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))

        dest.parent.mkdir(parents=True, exist_ok=True)
        hasher = hashlib.sha256()
        total = 0
        with dest.open("wb") as fp:
            async for chunk in request.stream():
                fp.write(chunk)
                hasher.update(chunk)
                total += len(chunk)

        sha = hasher.hexdigest()
        db.add_log("MediaTransfer", "INFO", f"Received {rel_path} ({total} bytes, sha256={sha[:12]})")
        return {"ok": True, "relative_path": rel_path, "size_bytes": total, "sha256": sha}

    @app.get("/api/v1/media/download")
    async def download_media_to_phone(relative_path: str = Query(...), _dev: dict = Depends(require_auth)):
        try:
            target = confine_path(media_root, relative_path)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc))
        if not target.is_file():
            raise HTTPException(status_code=404, detail="File not found.")
        return FileResponse(path=str(target), filename=target.name)

    # --- Playlists, Schedules, Tasks & Logs ---

    @app.post("/api/v1/playlists/sync")
    async def sync_playlist(body: PlaylistSyncPayload, _dev: dict = Depends(require_auth)):
        db.save_playlist(body.playlist_id, body.name, body.model_dump())
        db.add_log("Playlists", "INFO", f"Synchronized playlist '{body.name}' ({len(body.items)} items)")
        return {"ok": True, "message": f"Playlist '{body.name}' synced to PC."}

    @app.post("/api/v1/schedules/sync")
    async def sync_schedule(body: ScheduleSyncPayload, _dev: dict = Depends(require_auth)):
        db.save_schedule(body.model_dump())
        db.add_log("PCScheduler", "INFO", f"Saved schedule #{body.schedule_id} ({body.action_type})")
        return {"ok": True, "message": "Schedule synchronized to PC Server."}

    @app.get("/api/v1/tasks")
    async def get_tasks(_dev: dict = Depends(require_auth)):
        return db.list_tasks(100)

    @app.post("/api/v1/tasks/{task_id}/cancel")
    async def cancel_task(task_id: str, _dev: dict = Depends(require_auth)):
        stopped = await ffmpeg_engine.cancel_task(task_id) or await ytdlp_engine.cancel_download(task_id)
        return {"ok": stopped, "message": "Task cancelled." if stopped else "Task not actively running."}

    @app.get("/api/v1/logs")
    async def get_logs(_dev: dict = Depends(require_auth)):
        return db.get_logs(150)

    @app.post("/api/v1/server/restart")
    async def restart_server(_dev: dict = Depends(require_auth)):
        db.add_log("Server", "WARN", "Authorized remote server restart requested.")
        return {"ok": True, "message": "Restart acknowledged. Reload process supervisor if configured."}

    @app.post("/api/v1/server/stop")
    async def stop_server(_dev: dict = Depends(require_auth)):
        db.add_log("Server", "WARN", "Authorized remote server stop requested.")
        await ffmpeg_engine.stop_stream()

        async def _delayed_exit():
            await asyncio.sleep(0.4)
            os.kill(os.getpid(), signal.SIGTERM)

        asyncio.create_task(_delayed_exit())
        return {"ok": True, "message": "LoopCast PC Server shutting down gracefully."}

    # --- Authenticated WebSockets ---

    @app.websocket("/ws/events")
    async def ws_events(websocket: WebSocket):
        auth = websocket.headers.get("authorization", "")
        token = auth.removeprefix("Bearer ").strip()
        if not token or not db.find_device_by_token_hash(hash_token(token)):
            await websocket.close(code=4401)
            return
        await websocket.accept()
        ws_clients.add(websocket)
        try:
            await websocket.send_text(
                json.dumps({"type": "stream_telemetry", "data": ffmpeg_engine.telemetry.to_dict()})
            )
            while True:
                await websocket.receive_text()
        except WebSocketDisconnect:
            ws_clients.discard(websocket)

    @app.websocket("/ws/audio/mic")
    async def ws_audio_mic(websocket: WebSocket):
        auth = websocket.headers.get("authorization", "")
        token = auth.removeprefix("Bearer ").strip()
        if not token or not db.find_device_by_token_hash(hash_token(token)):
            await websocket.close(code=4401)
            return
        await websocket.accept()
        db.add_log("AudioTransport", "INFO", "Phone microphone WebSocket audio channel connected.")
        try:
            while True:
                pcm_frame = await websocket.receive_bytes()
                ffmpeg_engine.push_phone_mic_pcm(pcm_frame)
        except WebSocketDisconnect:
            db.add_log("AudioTransport", "INFO", "Phone microphone WebSocket audio channel disconnected.")

    # --- Only PC Mode Broadcast Hub (Multi-Cam, Scenes, Wireless Cameras, Pro Mixer) ---

    @app.get("/api/v1/broadcast/state")
    async def broadcast_state(_dev: dict = Depends(require_auth)):
        return broadcast_hub.refresh_os_devices()

    @app.post("/api/v1/broadcast/camera/switch")
    async def broadcast_camera_switch(body: dict[str, str], _dev: dict = Depends(require_auth)):
        cid = body.get("channel_id", "")
        ok, msg = broadcast_hub.switch_program_camera(cid)
        if not ok:
            raise HTTPException(status_code=404, detail=msg)
        return {"ok": True, "message": msg}

    @app.post("/api/v1/broadcast/scene")
    async def broadcast_scene(body: dict[str, str], _dev: dict = Depends(require_auth)):
        return broadcast_hub.select_scene(
            body.get("layout_type", "SINGLE_FULL"),
            body.get("transition_mode", "CUT"),
        )

    @app.post("/api/v1/broadcast/audio/channel")
    async def broadcast_audio_channel(body: dict[str, Any], _dev: dict = Depends(require_auth)):
        return broadcast_hub.update_audio_channel(body)

    @app.post("/api/v1/broadcast/audio/dsp")
    async def broadcast_audio_dsp(body: dict[str, Any], _dev: dict = Depends(require_auth)):
        return broadcast_hub.update_mic_dsp(body)

    @app.post("/api/v1/broadcast/wireless/approve/{request_id}")
    async def broadcast_wireless_approve(request_id: str, _dev: dict = Depends(require_auth)):
        ok, data = broadcast_hub.approve_wireless_join(request_id)
        if not ok:
            raise HTTPException(status_code=404, detail=data["message"])
        return {"ok": True, "message": "Wireless camera approved on PC Hub."}

    @app.post("/api/v1/broadcast/wireless/reject/{request_id}")
    async def broadcast_wireless_reject(request_id: str, _dev: dict = Depends(require_auth)):
        ok, data = broadcast_hub.reject_wireless_join(request_id)
        if not ok:
            raise HTTPException(status_code=404, detail=data["message"])
        return {"ok": True, "message": "Wireless camera rejected."}

    @app.get("/cam/join", response_class=HTMLResponse)
    async def pc_wireless_cam_join_page(pin: str = Query("")):
        safe_pin = html.escape("".join(c for c in pin if c.isdigit())[:6])
        return HTMLResponse(
            f"""<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>LoopCast PC Wireless Camera</title>
<style>body{{background:#0b0f17;color:#fff;font-family:system-ui;padding:16px}}.card{{max-width:460px;margin:0 auto;background:#141b29;border:1px solid #263147;border-radius:14px;padding:16px}}input,select,button{{width:100%;margin-top:8px;padding:10px;border-radius:8px;border:1px solid #33415c;background:#0b101b;color:#fff}}button{{background:#00d4ff;color:#04101a;font-weight:700;border:none}}</style>
</head><body><div class="card"><h2>LoopCast PC Wireless Camera</h2>
<input id="pin" maxlength="6" value="{safe_pin}" placeholder="6-digit PC Wireless PIN">
<input id="devName" value="Guest Phone Camera">
<select id="facing"><option value="environment">Rear Camera</option><option value="user">Front Camera</option></select>
<select id="res"><option value="1280x720">720p HD</option><option value="854x480">480p SD</option></select>
<button onclick="reqJoin()">Connect Camera to PC</button><p id="st">Ready</p><video id="v" autoplay playsinline muted style="width:100%;border-radius:8px;background:#000"></video>
</div><script>
async function reqJoin(){{const st=document.getElementById('st');if(!navigator.mediaDevices){{st.textContent='Open via HTTPS to enable camera capture.';return;}}
const ms=await navigator.mediaDevices.getUserMedia({{video:{{facingMode:document.getElementById('facing').value}},audio:true}});document.getElementById('v').srcObject=ms;
const r=await fetch('/api/v1/cam/join-request',{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify({{pin:document.getElementById('pin').value,device_name:document.getElementById('devName').value,camera_facing:document.getElementById('facing').value,resolution:document.getElementById('res').value,mic_enabled:true}})}});
const d=await r.json();st.textContent=d.message||'Submitted';if(!r.ok)return;
const t=setInterval(async()=>{{const sr=await fetch('/api/v1/cam/join-status?request_id='+encodeURIComponent(d.request_id));const sj=await sr.json();
if(sj.status==='APPROVED'){{clearInterval(t);st.textContent='Approved! Streaming to PC';const p=location.protocol==='https:'?'wss:':'ws:';
const ws=new WebSocket(p+'//'+location.host+'/ws/cam/ingest?token='+encodeURIComponent(sj.token));ws.binaryType='arraybuffer';
const c=document.createElement('canvas');c.width=1280;c.height=720;const ctx=c.getContext('2d');const vid=document.getElementById('v');
ws.onopen=()=>setInterval(()=>{{if(ws.readyState!==1||vid.readyState<2)return;ctx.drawImage(vid,0,0,1280,720);c.toBlob(async b=>{{if(!b)return;const ab=await b.arrayBuffer();const pkt=new Uint8Array(ab.byteLength+1);pkt[0]=1;pkt.set(new Uint8Array(ab),1);ws.send(pkt.buffer)}},'image/jpeg',0.72)}},66);
}}else if(sj.status==='REJECTED'){{clearInterval(t);st.textContent='Rejected on PC';}}}},1200);}}
</script></body></html>"""
        )

    @app.post("/api/v1/cam/join-request")
    async def pc_cam_join_request(request: Request, body: dict[str, Any]):
        remote_ip = request.client.host if request.client else "127.0.0.1"
        ok, data = broadcast_hub.submit_wireless_join_request(
            pin=str(body.get("pin", "")),
            device_name=str(body.get("device_name", "")),
            camera_facing=str(body.get("camera_facing", "environment")),
            resolution=str(body.get("resolution", "1280x720")),
            mic_enabled=bool(body.get("mic_enabled", True)),
            remote_addr=remote_ip,
        )
        if not ok:
            raise HTTPException(status_code=401, detail=data["message"])
        return data

    @app.get("/api/v1/cam/join-status")
    async def pc_cam_join_status(request_id: str = Query(...)):
        rec = broadcast_hub.pending_cam_requests.get(request_id)
        if not rec:
            raise HTTPException(status_code=404, detail="Request not found.")
        return {
            "request_id": request_id,
            "status": rec["state"],
            "token": rec["token"] if rec["state"] == "APPROVED" else None,
            "channel_id": rec["channel_id"] if rec["state"] == "APPROVED" else None,
        }

    @app.websocket("/ws/cam/ingest")
    async def ws_pc_cam_ingest(websocket: WebSocket, token: str = Query("")):
        rec = broadcast_hub.register_ws_session(token)
        if not rec:
            await websocket.close(code=4401)
            return
        channel_id = rec["channel_id"]
        await websocket.accept()
        try:
            while True:
                data = await websocket.receive_bytes()
                broadcast_hub.handle_ws_binary_packet(channel_id, data)
        except WebSocketDisconnect:
            broadcast_hub.unregister_ws_session(channel_id)

    return app
