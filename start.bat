@echo off
cd /d "%~dp0"
echo Starting Mimir local server on http://127.0.0.1:8765 ...
start "" http://127.0.0.1:8765
python -m uvicorn backend.app:app --host 127.0.0.1 --port 8765
