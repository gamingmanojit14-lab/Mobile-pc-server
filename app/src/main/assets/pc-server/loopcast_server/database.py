"""Persistent SQLite storage for LoopCast PC Processing Server.

Uses strictly parameterized SQL queries for trusted devices, tasks, playlists,
schedules, downloads, and server logs so state persists across restarts and
mobile disconnections.
"""

from __future__ import annotations

import json
import sqlite3
import threading
import time
from pathlib import Path
from typing import Any


class StudioDatabase:
    def __init__(self, db_path: Path):
        self.db_path = db_path
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.Lock()
        self._conn = sqlite3.connect(str(db_path), check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            cur = self._conn.cursor()
            cur.executescript(
                """
                CREATE TABLE IF NOT EXISTS trusted_devices (
                    device_id TEXT PRIMARY KEY,
                    device_name TEXT NOT NULL,
                    token_hash TEXT NOT NULL UNIQUE,
                    created_at INTEGER NOT NULL,
                    revoked INTEGER NOT NULL DEFAULT 0
                );

                CREATE TABLE IF NOT EXISTS tasks (
                    task_id TEXT PRIMARY KEY,
                    task_type TEXT NOT NULL,
                    status TEXT NOT NULL,
                    progress REAL NOT NULL DEFAULT 0.0,
                    started_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    summary TEXT NOT NULL,
                    error TEXT
                );

                CREATE TABLE IF NOT EXISTS playlists (
                    playlist_id INTEGER PRIMARY KEY,
                    name TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    updated_at INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS schedules (
                    schedule_id INTEGER PRIMARY KEY,
                    action_type TEXT NOT NULL,
                    playlist_id INTEGER,
                    start_epoch_ms INTEGER NOT NULL,
                    duration_minutes INTEGER NOT NULL,
                    recurrence TEXT NOT NULL,
                    enabled INTEGER NOT NULL DEFAULT 1,
                    record_stream INTEGER NOT NULL DEFAULT 0,
                    last_triggered_ms INTEGER NOT NULL DEFAULT 0
                );

                CREATE TABLE IF NOT EXISTS server_logs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    timestamp INTEGER NOT NULL,
                    level TEXT NOT NULL,
                    source TEXT NOT NULL,
                    message TEXT NOT NULL
                );
                """
            )
            self._conn.commit()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    # --- Trusted Devices ---

    def save_trusted_device(self, device_id: str, device_name: str, token_hash: str) -> None:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO trusted_devices (device_id, device_name, token_hash, created_at, revoked)
                VALUES (?, ?, ?, ?, 0)
                ON CONFLICT(device_id) DO UPDATE SET
                    device_name = excluded.device_name,
                    token_hash = excluded.token_hash,
                    created_at = excluded.created_at,
                    revoked = 0
                """,
                (device_id, device_name, token_hash, int(time.time() * 1000)),
            )
            self._conn.commit()

    def find_device_by_token_hash(self, token_hash: str) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM trusted_devices WHERE token_hash = ? AND revoked = 0",
                (token_hash,),
            ).fetchone()
            return dict(row) if row else None

    def revoke_token_hash(self, token_hash: str) -> bool:
        with self._lock:
            cur = self._conn.execute(
                "UPDATE trusted_devices SET revoked = 1 WHERE token_hash = ?",
                (token_hash,),
            )
            self._conn.commit()
            return cur.rowcount > 0

    def list_trusted_devices(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT device_id, device_name, created_at, revoked FROM trusted_devices ORDER BY created_at DESC"
            ).fetchall()
            return [dict(r) for r in rows]

    # --- Persistent Tasks ---

    def upsert_task(
        self,
        task_id: str,
        task_type: str,
        status: str,
        progress: float,
        summary: str,
        error: str | None = None,
    ) -> None:
        now = int(time.time() * 1000)
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO tasks (task_id, task_type, status, progress, started_at, updated_at, summary, error)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(task_id) DO UPDATE SET
                    status = excluded.status,
                    progress = excluded.progress,
                    updated_at = excluded.updated_at,
                    summary = excluded.summary,
                    error = excluded.error
                """,
                (task_id, task_type, status, progress, now, now, summary, error),
            )
            self._conn.commit()

    def list_tasks(self, limit: int = 100) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM tasks ORDER BY updated_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [dict(r) for r in rows]

    # --- Playlists & Schedules ---

    def save_playlist(self, playlist_id: int, name: str, payload: dict[str, Any]) -> None:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO playlists (playlist_id, name, payload_json, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(playlist_id) DO UPDATE SET
                    name = excluded.name,
                    payload_json = excluded.payload_json,
                    updated_at = excluded.updated_at
                """,
                (playlist_id, name, json.dumps(payload), int(time.time() * 1000)),
            )
            self._conn.commit()

    def save_schedule(self, schedule: dict[str, Any]) -> None:
        with self._lock:
            self._conn.execute(
                """
                INSERT INTO schedules (
                    schedule_id, action_type, playlist_id, start_epoch_ms,
                    duration_minutes, recurrence, enabled, record_stream
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(schedule_id) DO UPDATE SET
                    action_type = excluded.action_type,
                    playlist_id = excluded.playlist_id,
                    start_epoch_ms = excluded.start_epoch_ms,
                    duration_minutes = excluded.duration_minutes,
                    recurrence = excluded.recurrence,
                    enabled = excluded.enabled,
                    record_stream = excluded.record_stream
                """,
                (
                    schedule["schedule_id"],
                    schedule["action_type"],
                    schedule.get("playlist_id"),
                    schedule["start_epoch_ms"],
                    schedule["duration_minutes"],
                    schedule["recurrence"],
                    1 if schedule.get("enabled", True) else 0,
                    1 if schedule.get("record_stream", False) else 0,
                ),
            )
            self._conn.commit()

    def get_due_schedules(self, now_ms: int) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT * FROM schedules
                WHERE enabled = 1 AND start_epoch_ms <= ? AND last_triggered_ms < start_epoch_ms
                """,
                (now_ms,),
            ).fetchall()
            return [dict(r) for r in rows]

    def mark_schedule_triggered(self, schedule_id: int, now_ms: int, next_start_ms: int | None) -> None:
        with self._lock:
            if next_start_ms is not None:
                self._conn.execute(
                    "UPDATE schedules SET last_triggered_ms = ?, start_epoch_ms = ? WHERE schedule_id = ?",
                    (now_ms, next_start_ms, schedule_id),
                )
            else:
                self._conn.execute(
                    "UPDATE schedules SET last_triggered_ms = ?, enabled = 0 WHERE schedule_id = ?",
                    (now_ms, schedule_id),
                )
            self._conn.commit()

    # --- Logs ---

    def add_log(self, source: str, level: str, message: str) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO server_logs (timestamp, level, source, message) VALUES (?, ?, ?, ?)",
                (int(time.time() * 1000), level, source, message[:1000]),
            )
            self._conn.commit()

    def get_logs(self, limit: int = 120) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT timestamp, level, source, message FROM server_logs ORDER BY id DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [dict(r) for r in reversed(rows)]
