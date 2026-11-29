$ErrorActionPreference = "Stop"
Write-Host "=== LoopCast Studio PC Server Installer (Windows 10/11) ===" -ForegroundColor Cyan

if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
    Write-Error "Python 3.10+ is required. Install Python from https://python.org or winget install Python.Python.3.12"
    exit 1
}

if (-not (Get-Command ffmpeg -ErrorAction SilentlyContinue)) {
    Write-Warning "FFmpeg was not found on PATH. Install via: winget install Gyan.FFmpeg"
} else {
    Write-Host "Verified FFmpeg: $((ffmpeg -version | Select-Object -First 1))" -ForegroundColor Green
}

python -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install --upgrade pip
pip install -r requirements.txt

Write-Host "Verified yt-dlp: $(yt-dlp --version)" -ForegroundColor Green
Write-Host ""
Write-Host "Installation complete! Start the server with:" -ForegroundColor Cyan
Write-Host "  .\.venv\Scripts\Activate.ps1; python run_server.py"
