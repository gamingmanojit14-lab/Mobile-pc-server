#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

echo "=== LoopCast Studio — Termux Mobile Processing Engine Setup ==="
mkdir -p ~/.termux ~/loopcast/media ~/loopcast/downloads ~/loopcast/recordings ~/loopcast/converted
touch ~/.termux/termux.properties

# Configure allow-external-apps = true without appending duplicate entries
if grep -Eq '^[[:space:]]*allow-external-apps[[:space:]]*=' ~/.termux/termux.properties; then
  sed -i -E 's/^[[:space:]]*allow-external-apps[[:space:]]*=.*/allow-external-apps = true/' ~/.termux/termux.properties
  echo "Updated existing allow-external-apps entry to true in ~/.termux/termux.properties"
elif grep -Eq '^[[:space:]]*#[[:space:]]*allow-external-apps[[:space:]]*=' ~/.termux/termux.properties; then
  sed -i -E 's/^[[:space:]]*#[[:space:]]*allow-external-apps[[:space:]]*=.*/allow-external-apps = true/' ~/.termux/termux.properties
  echo "Enabled commented allow-external-apps entry in ~/.termux/termux.properties"
else
  echo "allow-external-apps = true" >> ~/.termux/termux.properties
  echo "Added allow-external-apps = true to ~/.termux/termux.properties"
fi

pkg update -y
pkg install -y ffmpeg python
pip install -U yt-dlp
termux-setup-storage || true
termux-reload-settings || true

echo ""
echo "Verification:"
echo "  FFmpeg : $(/data/data/com.termux/files/usr/bin/ffmpeg -version | head -n 1)"
echo "  Python : $(/data/data/com.termux/files/usr/bin/python --version)"
echo "  yt-dlp : $(/data/data/com.termux/files/usr/bin/yt-dlp --version)"
echo "  Dirs   : ~/loopcast/{media,downloads,recordings,converted}"
echo "Setup complete! Return to LoopCast Studio -> Verify Now."
