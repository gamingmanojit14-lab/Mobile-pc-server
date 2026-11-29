"""Real hardware, encoder, FFmpeg, and yt-dlp capability detection for LoopCast PC Server.

Never claims GPU encoding is available unless FFmpeg actually reports the encoder.
"""

from __future__ import annotations

import platform
import shutil
import subprocess
from dataclasses import dataclass

try:
    import psutil
except ImportError:  # pragma: no cover
    psutil = None


@dataclass
class HardwareSnapshot:
    cpu_info: str
    gpu_info: str
    ffmpeg_version: str
    ytdlp_version: str
    available_encoders: list[str]
    cpu_percent: float
    gpu_percent: float | None
    ram_used_mb: int
    ram_total_mb: int
    vram_used_mb: int | None
    vram_total_mb: int | None
    storage_free_gb: float
    storage_total_gb: float
    gpu_temp_c: float | None
    net_kbps: float | None


class HardwareInspector:
    CANDIDATE_ENCODERS = [
        "h264_nvenc",
        "hevc_nvenc",
        "h264_qsv",
        "h264_amf",
        "h264_videotoolbox",
        "h264_vaapi",
        "libx264",
        "libx265",
    ]

    def __init__(self, media_dir: str):
        self.media_dir = media_dir
        self._cached_ffmpeg: str | None = None
        self._cached_ytdlp: str | None = None
        self._cached_encoders: list[str] | None = None

    def probe_ffmpeg_version(self, force: bool = False) -> str:
        if self._cached_ffmpeg and not force:
            return self._cached_ffmpeg
        try:
            proc = subprocess.run(
                ["ffmpeg", "-version"],
                capture_output=True,
                text=True,
                timeout=5,
                check=False,
            )
            if proc.returncode == 0 and proc.stdout:
                self._cached_ffmpeg = proc.stdout.splitlines()[0].strip()
                return self._cached_ffmpeg
        except (OSError, subprocess.SubprocessError):
            pass
        return "Not installed"

    def probe_ytdlp_version(self, force: bool = False) -> str:
        if self._cached_ytdlp and not force:
            return self._cached_ytdlp
        try:
            proc = subprocess.run(
                ["yt-dlp", "--version"],
                capture_output=True,
                text=True,
                timeout=5,
                check=False,
            )
            if proc.returncode == 0 and proc.stdout:
                self._cached_ytdlp = proc.stdout.strip()
                return self._cached_ytdlp
        except (OSError, subprocess.SubprocessError):
            pass
        return "Not installed"

    def probe_encoders(self, force: bool = False) -> list[str]:
        if self._cached_encoders is not None and not force:
            return self._cached_encoders
        detected: list[str] = []
        try:
            proc = subprocess.run(
                ["ffmpeg", "-hide_banner", "-encoders"],
                capture_output=True,
                text=True,
                timeout=6,
                check=False,
            )
            if proc.returncode == 0:
                out = proc.stdout
                for enc in self.CANDIDATE_ENCODERS:
                    if enc in out:
                        detected.append(enc)
        except (OSError, subprocess.SubprocessError):
            pass
        self._cached_encoders = detected
        return detected

    def select_encoder(self, preference: str) -> str:
        encoders = self.probe_encoders()
        hw_order = ["h264_nvenc", "h264_qsv", "h264_amf", "h264_videotoolbox", "h264_vaapi"]
        best_hw = next((e for e in hw_order if e in encoders), None)
        pref = preference.upper()
        if pref == "SOFTWARE":
            return "libx264"
        if pref == "HARDWARE":
            return best_hw or "libx264"
        return best_hw or "libx264"

    def _probe_nvidia_gpu(self) -> tuple[str | None, float | None, int | None, int | None, float | None]:
        try:
            proc = subprocess.run(
                [
                    "nvidia-smi",
                    "--query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu",
                    "--format=csv,noheader,nounits",
                ],
                capture_output=True,
                text=True,
                timeout=3,
                check=False,
            )
            if proc.returncode == 0 and proc.stdout.strip():
                parts = [p.strip() for p in proc.stdout.strip().splitlines()[0].split(",")]
                if len(parts) >= 5:
                    return (
                        parts[0],
                        float(parts[1]),
                        int(float(parts[2])),
                        int(float(parts[3])),
                        float(parts[4]),
                    )
        except (OSError, ValueError, subprocess.SubprocessError):
            pass
        return None, None, None, None, None

    def snapshot(self) -> HardwareSnapshot:
        cpu_name = platform.processor() or platform.machine() or "CPU"
        cpu_pct = float(psutil.cpu_percent(interval=None)) if psutil else 0.0
        if psutil:
            vm = psutil.virtual_memory()
            ram_used_mb = int(vm.used / (1024 * 1024))
            ram_total_mb = int(vm.total / (1024 * 1024))
        else:
            ram_used_mb, ram_total_mb = 0, 0

        disk = shutil.disk_usage(self.media_dir)
        free_gb = round(disk.free / (1024 ** 3), 2)
        total_gb = round(disk.total / (1024 ** 3), 2)

        gpu_name, gpu_pct, vram_used, vram_total, gpu_temp = self._probe_nvidia_gpu()
        encoders = self.probe_encoders()
        if not gpu_name:
            if "h264_qsv" in encoders:
                gpu_name = "Intel Quick Sync GPU"
            elif "h264_amf" in encoders:
                gpu_name = "AMD AMF GPU"
            elif "h264_videotoolbox" in encoders:
                gpu_name = "Apple VideoToolbox"
            else:
                gpu_name = "CPU Software Encoding (libx264)"

        return HardwareSnapshot(
            cpu_info=f"{cpu_name} ({platform.system()} {platform.release()})",
            gpu_info=gpu_name,
            ffmpeg_version=self.probe_ffmpeg_version(),
            ytdlp_version=self.probe_ytdlp_version(),
            available_encoders=encoders,
            cpu_percent=cpu_pct,
            gpu_percent=gpu_pct,
            ram_used_mb=ram_used_mb,
            ram_total_mb=ram_total_mb,
            vram_used_mb=vram_used,
            vram_total_mb=vram_total,
            storage_free_gb=free_gb,
            storage_total_gb=total_gb,
            gpu_temp_c=gpu_temp,
            net_kbps=None,
        )
