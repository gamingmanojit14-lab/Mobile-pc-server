# LoopCast Studio — Installation, Configuration & Troubleshooting Guide

## 1. Architecture Overview
LoopCast Studio unifies three components into a single dual-mode streaming platform:
1. **LoopCast Android Controller (`app/`)** — Kotlin, Jetpack Compose, Material 3, Room Database, DataStore, AndroidKeyStore AES-256-GCM credential vault, Foreground Service, WorkManager, Android Photo Picker / SAF, and embedded LAN Media Server.
2. **LoopCast Mobile Processing Engine (`termux-scripts/`)** — Official Termux `RUN_COMMAND` integration running FFmpeg, yt-dlp, and Python directly on Android (Mobile Only Mode).
3. **LoopCast PC Processing Server (`pc-server/`)** — Cross-platform Python FastAPI + WebSocket + SQLite server running native FFmpeg (with NVIDIA NVENC / Intel QSV / AMD AMF / VideoToolbox / CPU libx264 detection) and yt-dlp on Windows 10/11, Linux, or macOS (Mobile + PC Mode).

---

## 2. Mode A — Mobile Only Setup (Android + Termux)
1. Install **Termux** from F-Droid (`https://f-droid.org/en/packages/com.termux/`). Avoid outdated Play Store builds.
2. Open Termux and run the bootstrap script (`termux-scripts/setup_loopcast_termux.sh` or copy it directly from **Engine Manager** in LoopCast Studio):
   ```bash
   mkdir -p ~/.termux ~/loopcast/media ~/loopcast/downloads ~/loopcast/recordings ~/loopcast/converted
   echo "allow-external-apps = true" >> ~/.termux/termux.properties
   pkg update -y && pkg install -y ffmpeg python
   pip install -U yt-dlp
   termux-setup-storage
   termux-reload-settings
   ```
3. In LoopCast Studio, open **Engine Manager**, tap **Grant Permission** (`com.termux.permission.RUN_COMMAND`), then tap **Verify**.
4. For uninterrupted background operation, disable battery optimization for both **LoopCast Studio** and **Termux** via Android Settings. Note: aggressive OEM battery killers may still pause background processes under extreme memory pressure.

---

## 3. Mode B — Mobile + PC Server Setup (Windows / Linux / macOS)
### Windows 10 / 11
1. Install Python 3.10+ and FFmpeg (`winget install Gyan.FFmpeg`).
2. Open PowerShell inside `pc-server/` and run:
   ```powershell
   .\install_windows.ps1
   .\.venv\Scripts\Activate.ps1
   python run_server.py
   ```

### Linux / macOS
1. Install Python 3.10+ and FFmpeg (`sudo apt install ffmpeg` or `brew install ffmpeg`).
2. Run inside `pc-server/`:
   ```bash
   chmod +x install_linux_mac.sh
   ./install_linux_mac.sh
   source .venv/bin/activate
   python run_server.py
   ```

### Optional Local TLS (HTTPS / WSS)
Generate a local self-signed certificate and pass `--ssl-certfile cert.pem --ssl-keyfile key.pem` to `run_server.py`, then toggle **Use TLS** in the Android Remote PC screen.

---

## 4. Mobile-to-PC Pairing & Network Configuration
- Connect both the Android phone and the PC to the **same local Wi-Fi network**.
- The PC server binds strictly to your private RFC1918 LAN IP (never public internet interfaces) on TCP port `8765` and listens for LAN discovery on UDP port `47821`.
- Open the PC local dashboard printed in the terminal (`http://<LAN_IP>:8765/dashboard`) to view the **6-Digit Pairing Code** and **QR Pairing URI**.
- On Android, open **Remote PC** -> tap **Discover** (or paste the QR URI / enter LAN IP + Port + Pairing Code) -> tap **Pair & Connect PC**.
- Allow inbound TCP `8765` and UDP `47821` on Private networks in Windows Defender Firewall / `ufw`.

---

## 5. Streaming Destinations & Continuous Looping
- Supported destinations: **Facebook Live** (`rtmps://live-api-s.facebook.com:443/rtmp/`), **Custom RTMP**, and **Custom RTMPS**.
- All stream keys are encrypted at rest via `AndroidKeyStore` AES-256-GCM and redacted from logs.
- Continuous loops use FFmpeg `-stream_loop -1` and `ffconcat` manifests to keep **one continuous RTMP/RTMPS connection** open across video repetitions without reconnecting.
- Simultaneous streaming + local recording uses FFmpeg's `-f tee` muxer to write both outputs from a single encoded bitstream.

---

## 6. Troubleshooting
- **Termux RUN_COMMAND timed out**: Confirm `allow-external-apps = true` is inside `~/.termux/termux.properties` and run `termux-reload-settings`.
- **PC Server unreachable**: Verify both devices share the same Wi-Fi subnet and local firewall allows TCP `8765`.
- **Media unavailable on PC**: Upload videos via **Playlists -> PC Transfer** (Method A, recommended for 24/7 loops) or toggle **Direct LAN Media Endpoint** (Method B).
- **GPU encoder fallback**: LoopCast Studio probes `ffmpeg -encoders` on the active machine and only activates `h264_nvenc` / `h264_qsv` / `h264_amf` / `h264_videotoolbox` when verified; otherwise it falls back safely to `libx264`.

---

## 7. Build & Release Guide
- **Android Debug APK**: `gradle :app:assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`
- **Android Unit Tests**: `gradle :app:testDebugUnitTest`
- **PC Server Tests**: `pytest pc-server/tests/test_server.py`
