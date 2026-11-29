#!/usr/bin/env python3
"""Cross-platform launcher for LoopCast Studio PC Processing Server (Windows 10/11, Linux, macOS)."""

from __future__ import annotations

import argparse
from pathlib import Path
import uvicorn

from loopcast_server.main import create_app
from loopcast_server.security import detect_primary_lan_ip, is_private_lan_ip


def main() -> None:
    parser = argparse.ArgumentParser(description="LoopCast Studio PC Processing Server")
    parser.add_argument("--host", default=None, help="Local LAN bind IP (defaults to primary private LAN IP)")
    parser.add_argument("--port", type=int, default=8765, help="Server port (default: 8765)")
    parser.add_argument("--data-dir", default=str(Path.home() / "LoopCastServer"), help="Media & DB root directory")
    parser.add_argument("--ssl-certfile", default=None, help="Optional TLS certificate path for HTTPS/WSS")
    parser.add_argument("--ssl-keyfile", default=None, help="Optional TLS private key path for HTTPS/WSS")
    parser.add_argument(
        "--auto-approve",
        action="store_true",
        help="Skip manual approval prompt on PC dashboard after 6-digit pairing verification",
    )
    args = parser.parse_args()

    bind_host = args.host or detect_primary_lan_ip()
    if not is_private_lan_ip(bind_host):
        raise SystemExit(
            f"Refusing to bind LoopCast PC Server to public address '{bind_host}'. "
            "Use a local RFC1918 LAN IP or 127.0.0.1."
        )

    use_tls = bool(args.ssl_certfile and args.ssl_keyfile)
    app = create_app(
        data_dir=Path(args.data_dir),
        port=args.port,
        use_tls=use_tls,
        require_pc_approval=not args.auto_approve,
    )
    scheme = "https" if use_tls else "http"
    code = app.state.loopcast["pairing_code"]

    print("=" * 64)
    print("  LOOPCAST STUDIO — PC PROCESSING SERVER")
    print("=" * 64)
    print(f"  Dashboard URL : {scheme}://{bind_host}:{args.port}/dashboard")
    print(f"  Pairing Code  : {code}")
    print(f"  QR Payload    : loopcast://pair?ip={bind_host}&port={args.port}&code={code}&tls={1 if use_tls else 0}")
    print(f"  Media Root    : {Path(args.data_dir) / 'media'}")
    print("=" * 64)

    uvicorn.run(
        app,
        host=bind_host,
        port=args.port,
        ssl_certfile=args.ssl_certfile,
        ssl_keyfile=args.ssl_keyfile,
        log_level="info",
    )


if __name__ == "__main__":
    main()
