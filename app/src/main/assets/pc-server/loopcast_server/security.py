"""Security primitives for LoopCast Studio PC Processing Server.

Enforces:
- Local LAN / loopback access control (never exposes public interfaces by default)
- Pairing code & cryptographically random 256-bit Bearer tokens stored as SHA-256 digests
- Strict path confinement against path traversal
- URL & codec/format allowlist validation (zero shell execution)
- Sliding-window API rate limiting
"""

from __future__ import annotations

import hashlib
import hmac
import ipaddress
import re
import secrets
import socket
import time
from collections import defaultdict, deque
from pathlib import Path
from urllib.parse import urlparse

ALLOWED_CODECS = {
    "libx264",
    "libx265",
    "h264_nvenc",
    "hevc_nvenc",
    "h264_qsv",
    "h264_amf",
    "h264_videotoolbox",
    "h264_vaapi",
    "copy",
    "aac",
    "libmp3lame",
    "libopus",
}

ALLOWED_FORMATS = {"mp4", "mkv", "flv", "webm", "mov", "mp3", "aac", "m4a", "wav"}
RESOLUTION_RE = re.compile(r"^\d{3,4}x\d{3,4}$")


def generate_pairing_code() -> str:
    return f"{secrets.randbelow(900000) + 100000}"


def generate_bearer_token() -> str:
    return secrets.token_hex(32)


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def constant_time_equal(a: str, b: str) -> bool:
    return hmac.compare_digest(a.encode("utf-8"), b.encode("utf-8"))


def is_private_lan_ip(host: str) -> bool:
    try:
        ip = ipaddress.ip_address(host)
        return ip.is_private or ip.is_loopback or ip.is_link_local
    except ValueError:
        return host in {"localhost"}


def detect_primary_lan_ip() -> str:
    """Detects the primary local LAN IPv4 address without binding publicly."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.168.1.1", 80))
            ip = s.getsockname()[0]
            if is_private_lan_ip(ip):
                return ip
    except OSError:
        pass
    return "127.0.0.1"


def sanitize_filename(name: str) -> str:
    cleaned = re.sub(r"[^a-zA-Z0-9._\- ()]", "_", name.strip())
    cleaned = cleaned.replace("..", "_").lstrip(".")
    return (cleaned or "media_file")[:140]


def confine_path(base_dir: Path, relative_path: str) -> Path:
    """Resolves relative_path strictly inside base_dir, raising ValueError on traversal."""
    if not relative_path or "\x00" in relative_path:
        raise ValueError("Invalid empty or null path.")
    if Path(relative_path).is_absolute():
        raise ValueError("Absolute paths are prohibited.")
    base_resolved = base_dir.resolve()
    target_resolved = (base_resolved / relative_path).resolve()
    if not target_resolved.is_relative_to(base_resolved):
        raise ValueError("Path traversal blocked: path escapes configured media root.")
    return target_resolved


def validate_rtmp_url(url: str) -> bool:
    try:
        parsed = urlparse(url.strip())
        return parsed.scheme.lower() in {"rtmp", "rtmps"} and bool(parsed.hostname)
    except Exception:
        return False


def validate_download_url(url: str) -> bool:
    """Validates external download URLs while blocking loopback/private SSRF targets."""
    cleaned = url.strip()
    if not cleaned or len(cleaned) > 2048 or any(ch.isspace() for ch in cleaned):
        return False
    try:
        parsed = urlparse(cleaned)
        if parsed.scheme.lower() not in {"http", "https"} or not parsed.hostname:
            return False
        host = parsed.hostname.lower()
        if host in {"localhost", "127.0.0.1", "0.0.0.0", "::1"}:
            return False
        try:
            ip = ipaddress.ip_address(host)
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_multicast:
                return False
        except ValueError:
            pass
        return True
    except Exception:
        return False


def validate_lan_media_url(url: str) -> bool:
    """Allows authenticated Direct LAN Media Access URLs pointing strictly to local LAN phone IPs."""
    try:
        parsed = urlparse(url.strip())
        if parsed.scheme.lower() != "http" or not parsed.hostname:
            return False
        return is_private_lan_ip(parsed.hostname) and parsed.path.startswith("/media/")
    except Exception:
        return False


def sanitize_watermark_text(text: str) -> str:
    return re.sub(r"[:'\\;\[\]%]", "", text.strip())[:80]


def validate_resolution(res: str) -> bool:
    return bool(RESOLUTION_RE.match(res.strip()))


def validate_codec(codec: str) -> bool:
    return codec.strip().lower() in ALLOWED_CODECS


def validate_format(fmt: str) -> bool:
    return fmt.strip().lower() in ALLOWED_FORMATS


class SlidingWindowRateLimiter:
    """Per-client sliding-window rate limiter to protect local API endpoints."""

    def __init__(self, max_requests: int = 120, window_seconds: int = 60):
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self._hits: dict[str, deque[float]] = defaultdict(deque)

    def allow(self, client_key: str) -> bool:
        now = time.monotonic()
        bucket = self._hits[client_key]
        cutoff = now - self.window_seconds
        while bucket and bucket[0] < cutoff:
            bucket.popleft()
        if len(bucket) >= self.max_requests:
            return False
        bucket.append(now)
        return True
