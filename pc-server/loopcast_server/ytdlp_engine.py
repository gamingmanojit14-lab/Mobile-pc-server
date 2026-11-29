"""Real yt-dlp downloader engine for LoopCast PC Processing Server."""

from __future__ import annotations

import asyncio
import json
import re
from pathlib import Path
from typing import Any, Awaitable, Callable

from .database import StudioDatabase
from .security import validate_download_url

PCT_RE = re.compile(r"\[download\]\s+([\d.]+)%")
DEST_RE = re.compile(r"^\[download\]\s+Destination:\s+(.+)$")
MERGER_RE = re.compile(r'^\[Merger\]\s+Merging formats into\s+"?(.+?)"?$')
EXTRACT_RE = re.compile(r"^\[ExtractAudio\]\s+Destination:\s+(.+)$")


def _safe_int(val: str) -> int:
    try:
        if not val or val in {"NA", "None", "null"}:
            return 0
        return max(0, int(float(val)))
    except (ValueError, TypeError):
        return 0


def parse_ytdlp_progress_line(line: str) -> dict[str, Any] | None:
    """Parse structured --progress-template or fallback yt-dlp stdout lines into real metrics."""
    s = line.strip()
    if not s:
        return None
    if s.startswith("PROGRESS|"):
        parts = s.split("|", 6)
        while len(parts) < 7:
            parts.append("")
        downloaded = _safe_int(parts[1])
        total = _safe_int(parts[2]) or _safe_int(parts[3])
        speed = _safe_int(parts[4])
        eta = _safe_int(parts[5]) if parts[5] and parts[5] not in {"NA", "None", "null"} else -1
        pct = min(99.0, (downloaded / total) * 100.0) if total > 0 else 0.0
        return {
            "stage": "Downloading",
            "progress_percent": round(pct, 2),
            "downloaded_bytes": downloaded,
            "total_bytes": total,
            "speed_bps": speed,
            "eta_sec": eta,
        }
    m = PCT_RE.search(s)
    if m:
        pct = max(0.0, min(99.0, float(m.group(1))))
        return {
            "stage": "Downloading",
            "progress_percent": round(pct, 2),
            "downloaded_bytes": 0,
            "total_bytes": 0,
            "speed_bps": 0,
            "eta_sec": -1,
        }
    if s.startswith("[Merger]"):
        mm = MERGER_RE.match(s)
        return {
            "stage": "FFmpeg merging video + audio",
            "progress_percent": 95.0,
            "file_path": mm.group(1).strip() if mm else None,
        }
    if s.startswith("[ExtractAudio]"):
        em = EXTRACT_RE.match(s)
        return {
            "stage": "FFmpeg extracting audio",
            "progress_percent": 95.0,
            "file_path": em.group(1).strip() if em else None,
        }
    if s.startswith("[Fixup"):
        return {
            "stage": "Finalizing container",
            "progress_percent": 98.0,
        }
    dm = DEST_RE.match(s)
    if dm:
        return {
            "stage": "Downloading",
            "progress_percent": 1.0,
            "file_path": dm.group(1).strip(),
        }
    return None


class YtDlpPcEngine:
    def __init__(
        self,
        downloads_dir: Path,
        db: StudioDatabase,
        event_cb: Callable[[dict[str, Any]], Awaitable[None]] | None = None,
    ):
        self.downloads_dir = downloads_dir
        self.downloads_dir.mkdir(parents=True, exist_ok=True)
        self.db = db
        self.event_cb = event_cb
        self._active_procs: dict[str, asyncio.subprocess.Process] = {}

    async def _emit_progress(self, payload: dict[str, Any]) -> None:
        if self.event_cb is not None:
            try:
                await self.event_cb({"type": "download_progress", "data": payload})
            except Exception:
                pass

    async def probe_url(self, url: str) -> dict[str, Any]:
        if not validate_download_url(url):
            raise ValueError("Invalid or disallowed URL.")
        proc = await asyncio.create_subprocess_exec(
            "yt-dlp",
            "--dump-single-json",
            "--no-playlist",
            "--no-warnings",
            "--",
            url,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=35.0)
        if proc.returncode != 0:
            err_lines = [ln.strip() for ln in stderr.decode("utf-8", errors="replace").splitlines() if ln.strip()]
            msg = err_lines[-1][:220] if err_lines else f"yt-dlp probe failed (exit {proc.returncode})"
            raise RuntimeError(msg)

        raw = stdout.decode("utf-8", errors="replace").lstrip("\ufeff").strip()
        if not raw or not raw.startswith("{"):
            raise RuntimeError("yt-dlp returned invalid or empty JSON metadata.")
        try:
            data = json.loads(raw)
        except json.JSONDecodeError as exc:
            raise RuntimeError("Failed to decode complete yt-dlp metadata JSON.") from exc
        if not isinstance(data, dict):
            raise RuntimeError("yt-dlp metadata root was not a JSON object.")
        if not data.get("formats") and isinstance(data.get("entries"), list):
            for entry in data["entries"]:
                if isinstance(entry, dict):
                    data = entry
                    break

        def _extract_tracks(raw_tracks: Any, is_auto: bool) -> list[dict[str, Any]]:
            if not isinstance(raw_tracks, dict):
                return []
            result: list[dict[str, Any]] = []
            for lang_code, items in sorted(raw_tracks.items(), key=lambda kv: str(kv[0]).lower()):
                code = str(lang_code).strip()
                if not code:
                    continue
                name = ""
                exts: list[str] = []
                if isinstance(items, list):
                    for item in items:
                        if not isinstance(item, dict):
                            continue
                        if not name and isinstance(item.get("name"), str) and item["name"].strip():
                            name = item["name"].strip()
                        ext_val = item.get("ext")
                        if isinstance(ext_val, str) and ext_val.strip():
                            e = ext_val.strip().lower()
                            if e not in exts:
                                exts.append(e)
                result.append(
                    {
                        "language_code": code,
                        "name": name or code,
                        "extensions": exts,
                        "is_automatic": is_auto,
                    }
                )
            return result

        formats = []
        for f in (data.get("formats") or []):
            if not isinstance(f, dict):
                continue
            ext = str(f.get("ext") or "mp4").strip().lower()
            note = f.get("format_note")
            if ext == "mhtml" or (isinstance(note, str) and note.strip().lower() == "storyboard"):
                continue
            vcodec = str(f.get("vcodec") or "none").strip()
            acodec = str(f.get("acodec") or "none").strip()
            width = int(f["width"]) if isinstance(f.get("width"), (int, float)) and f["width"] > 0 else None
            height = int(f["height"]) if isinstance(f.get("height"), (int, float)) and f["height"] > 0 else None
            has_video = vcodec.lower() != "none" or height is not None
            has_audio = acodec.lower() != "none" or (isinstance(f.get("abr"), (int, float)) and f["abr"] > 0 and not has_video)
            if not has_video and not has_audio:
                continue
            audio_only = not has_video and has_audio
            video_only = has_video and not has_audio
            fps_val = round(f["fps"]) if isinstance(f.get("fps"), (int, float)) and f["fps"] > 0 else None
            filesize_val = f.get("filesize") or f.get("filesize_approx")
            filesize = int(filesize_val) if isinstance(filesize_val, (int, float)) and filesize_val > 0 else None
            rate_raw = (f.get("abr") or f.get("tbr")) if audio_only else (f.get("tbr") or f.get("vbr") or f.get("abr"))
            bitrate_kbps = round(rate_raw) if isinstance(rate_raw, (int, float)) and rate_raw > 0 else None
            res_str = (
                "audio only"
                if audio_only
                else (f"{width}x{height}" if width and height else str(f.get("resolution") or (f"{height}p" if height else "unknown")))
            )
            formats.append(
                {
                    "format_id": str(f.get("format_id") or ""),
                    "ext": ext,
                    "resolution": res_str,
                    "fps": fps_val,
                    "vcodec": vcodec,
                    "acodec": acodec,
                    "filesize": filesize,
                    "audio_only": audio_only,
                    "width": width,
                    "height": height,
                    "bitrate_kbps": bitrate_kbps,
                    "language": f.get("language") if isinstance(f.get("language"), str) else None,
                    "format_note": note if isinstance(note, str) else None,
                    "audio_channels": int(f["audio_channels"]) if isinstance(f.get("audio_channels"), (int, float)) and f["audio_channels"] > 0 else None,
                    "video_only": video_only,
                }
            )

        video_fmts = sorted(
            [f for f in formats if not f["audio_only"]],
            key=lambda x: (x["height"] or 0, x["fps"] or 0, 0 if x["video_only"] else 1, 1 if x["ext"] == "mp4" else 0, x["bitrate_kbps"] or 0),
            reverse=True,
        )
        audio_fmts = sorted(
            [f for f in formats if f["audio_only"]],
            key=lambda x: ((x["language"] or "zzz").lower(), -(x["bitrate_kbps"] or 0)),
        )

        thumb = data.get("thumbnail")
        if not isinstance(thumb, str) or not thumb.strip():
            thumbs = [t for t in (data.get("thumbnails") or []) if isinstance(t, dict) and isinstance(t.get("url"), str)]
            thumb = thumbs[-1]["url"] if thumbs else None

        desc = data.get("description") if isinstance(data.get("description"), str) else ""
        channel = data.get("channel") or data.get("uploader") or data.get("channel_id") or "Unknown"
        dur_raw = data.get("duration")
        duration_sec = max(0, round(dur_raw)) if isinstance(dur_raw, (int, float)) else 0

        return {
            "url": url,
            "video_id": str(data.get("id") or ""),
            "title": str(data.get("title") or data.get("fulltitle") or "Untitled Media"),
            "uploader": str(data.get("uploader") or channel),
            "channel": str(channel),
            "duration": duration_sec,
            "description": desc[:4000],
            "thumbnail": thumb,
            "extractor": str(data.get("extractor") or data.get("extractor_key") or "yt-dlp"),
            "formats": video_fmts + audio_fmts,
            "subtitles": _extract_tracks(data.get("subtitles"), False),
            "automatic_captions": _extract_tracks(data.get("automatic_captions"), True),
        }

    async def start_download(
        self,
        task_id: str,
        url: str,
        format_id: str,
        audio_only: bool,
        extract_mp3: bool,
        remux_mp4: bool,
    ) -> tuple[bool, str]:
        if not validate_download_url(url):
            return False, "Invalid or disallowed download URL."
        out_template = str(self.downloads_dir / "%(title)s.%(ext)s")
        progress_tpl = (
            "download:PROGRESS|%(progress.downloaded_bytes)s|%(progress.total_bytes)s|"
            "%(progress.total_bytes_estimate)s|%(progress.speed)s|%(progress.eta)s|%(info.title)s"
        )
        argv = [
            "yt-dlp",
            "--newline",
            "--no-playlist",
            "--continue",
            "--progress-template",
            progress_tpl,
            "-o",
            out_template,
        ]
        if audio_only:
            argv += ["-f", format_id or "bestaudio/best"]
            if extract_mp3:
                argv += ["-x", "--audio-format", "mp3", "--audio-quality", "0"]
        else:
            argv += ["-f", format_id or "bestvideo+bestaudio/best"]
            if remux_mp4:
                argv += ["--merge-output-format", "mp4"]
        argv.append(url)

        try:
            proc = await asyncio.create_subprocess_exec(
                *argv, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
            )
        except FileNotFoundError:
            return False, "yt-dlp is not installed on PC PATH."
        except Exception as exc:
            return False, str(exc)

        self._active_procs[task_id] = proc
        self.db.upsert_task(task_id, "DOWNLOAD", "RUNNING", 0.0, f"Downloading {url}")
        self.db.add_log("PCDownloader", "INFO", f"Started yt-dlp download {task_id}")
        await self._emit_progress(
            {
                "task_id": task_id,
                "status": "RUNNING",
                "stage": "Starting yt-dlp on PC",
                "progress_percent": 0.0,
                "downloaded_bytes": 0,
                "total_bytes": 0,
                "speed_bps": 0,
                "eta_sec": -1,
            }
        )
        asyncio.create_task(self._monitor_download(task_id, proc, url))
        return True, f"Download started on PC ({task_id})."

    async def _monitor_download(self, task_id: str, proc: asyncio.subprocess.Process, url: str) -> None:
        assert proc.stdout is not None
        last_file_path: str | None = None
        last_total_bytes = 0
        try:
            while True:
                line_bytes = await proc.stdout.readline()
                if not line_bytes:
                    break
                line = line_bytes.decode("utf-8", errors="replace").strip()
                parsed = parse_ytdlp_progress_line(line)
                if parsed:
                    if parsed.get("file_path"):
                        last_file_path = str(parsed["file_path"])
                    if parsed.get("total_bytes", 0) > 0:
                        last_total_bytes = int(parsed["total_bytes"])
                    pct_100 = float(parsed.get("progress_percent", 0.0))
                    pct_norm = max(0.0, min(1.0, pct_100 / 100.0))
                    stage = str(parsed.get("stage", "Downloading"))
                    self.db.upsert_task(task_id, "DOWNLOAD", "RUNNING", pct_norm, f"{stage}: {url} ({int(pct_100)}%)")
                    await self._emit_progress(
                        {
                            "task_id": task_id,
                            "status": "RUNNING",
                            "stage": stage,
                            "progress_percent": pct_100,
                            "downloaded_bytes": int(parsed.get("downloaded_bytes", 0)),
                            "total_bytes": int(parsed.get("total_bytes", 0) or last_total_bytes),
                            "speed_bps": int(parsed.get("speed_bps", 0)),
                            "eta_sec": int(parsed.get("eta_sec", -1)),
                        }
                    )
        finally:
            code = await proc.wait()
            self._active_procs.pop(task_id, None)
            if code == 0:
                rel_path = None
                size_bytes = last_total_bytes
                if last_file_path:
                    p = Path(last_file_path)
                    if p.exists() and p.is_file():
                        size_bytes = p.stat().st_size
                        try:
                            rel_path = f"downloads/{p.relative_to(self.downloads_dir).as_posix()}"
                        except ValueError:
                            rel_path = f"downloads/{p.name}"
                self.db.upsert_task(task_id, "DOWNLOAD", "COMPLETED", 1.0, f"Downloaded {url}")
                self.db.add_log("PCDownloader", "INFO", f"Completed download {task_id}")
                await self._emit_progress(
                    {
                        "task_id": task_id,
                        "status": "COMPLETED",
                        "stage": "Completed on PC",
                        "progress_percent": 100.0,
                        "downloaded_bytes": size_bytes,
                        "total_bytes": size_bytes,
                        "speed_bps": 0,
                        "eta_sec": 0,
                        "relative_path": rel_path,
                    }
                )
            else:
                stderr_text = ""
                if proc.stderr:
                    stderr_text = (await proc.stderr.read()).decode("utf-8", errors="replace").strip()[-300:]
                err_msg = stderr_text or f"Exit {code}"
                self.db.upsert_task(task_id, "DOWNLOAD", "FAILED", 0.0, f"Failed {url}", err_msg)
                await self._emit_progress(
                    {
                        "task_id": task_id,
                        "status": "FAILED",
                        "stage": "Failed on PC",
                        "progress_percent": 0.0,
                        "error": err_msg,
                    }
                )

    async def cancel_download(self, task_id: str) -> bool:
        proc = self._active_procs.pop(task_id, None)
        if proc and proc.returncode is None:
            proc.terminate()
            self.db.upsert_task(task_id, "DOWNLOAD", "CANCELLED", 0.0, "Cancelled by user")
            await self._emit_progress(
                {
                    "task_id": task_id,
                    "status": "CANCELLED",
                    "stage": "Cancelled by user",
                    "progress_percent": 0.0,
                }
            )
            return True
        return False

    async def update_ytdlp(self) -> tuple[bool, str]:
        try:
            proc = await asyncio.create_subprocess_exec(
                "yt-dlp", "-U", stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
            )
            stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=60.0)
            out = (stdout + stderr).decode("utf-8", errors="replace").strip()
            return proc.returncode == 0, out[-240:] or "yt-dlp update completed."
        except Exception as exc:
            return False, str(exc)
