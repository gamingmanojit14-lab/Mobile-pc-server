#!/usr/bin/env bash
set -euo pipefail

echo "=== LoopCast Studio PC Server Installer (Linux / macOS) ==="

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: Python 3.10+ is required. Install Python 3 first."
  exit 1
fi

if ! command -v ffmpeg >/dev/null 2>&1; then
  echo "WARNING: ffmpeg not found on PATH."
  echo "  Ubuntu/Debian: sudo apt update && sudo apt install -y ffmpeg"
  echo "  macOS (Homebrew): brew install ffmpeg"
else
  echo "Verified FFmpeg: $(ffmpeg -version | head -n 1)"
fi

python3 -m venv .venv
source .venv/bin/activate
python -m pip install --upgrade pip
pip install -r requirements.txt

echo "Verified yt-dlp: $(yt-dlp --version)"
echo ""
echo "Installation complete! Start the server with:"
echo "  source .venv/bin/activate && python run_server.py"
