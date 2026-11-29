"""Automated verification tests for LoopCast Studio PC Processing Server."""

from __future__ import annotations

import hashlib
from pathlib import Path
import sys
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from loopcast_server.security import (
    confine_path,
    is_private_lan_ip,
    validate_download_url,
    validate_rtmp_url,
)
from loopcast_server.database import StudioDatabase


def test_security_path_confinement_and_validators(tmp_path: Path):
    base = tmp_path / "media"
    base.mkdir()
    ok = confine_path(base, "uploads/demo.mp4")
    assert ok == (base / "uploads" / "demo.mp4").resolve()

    with pytest.raises(ValueError):
        confine_path(base, "../etc/passwd")
    with pytest.raises(ValueError):
        confine_path(base, "/etc/passwd")

    assert is_private_lan_ip("192.168.1.25")
    assert is_private_lan_ip("10.0.0.5")
    assert not is_private_lan_ip("8.8.8.8")

    assert validate_rtmp_url("rtmps://live-api-s.facebook.com:443/rtmp/")
    assert not validate_rtmp_url("http://example.com")

    assert validate_download_url("https://example.com/video")
    assert not validate_download_url("http://127.0.0.1:8765/api/v1/health")
    assert not validate_download_url("http://192.168.1.1/admin")


def test_sqlite_database_persistence_and_token_revocation(tmp_path: Path):
    db = StudioDatabase(tmp_path / "test.db")
    token_hash = hashlib.sha256(b"secret-token").hexdigest()
    db.save_trusted_device("dev1", "Pixel 9", token_hash)
    found = db.find_device_by_token_hash(token_hash)
    assert found is not None
    assert found["device_name"] == "Pixel 9"

    assert db.revoke_token_hash(token_hash) is True
    assert db.find_device_by_token_hash(token_hash) is None

    db.upsert_task("stream_1", "STREAM", "RUNNING", 0.5, "Live Facebook")
    tasks = db.list_tasks()
    assert len(tasks) == 1
    assert tasks[0]["task_id"] == "stream_1"
    db.close()
