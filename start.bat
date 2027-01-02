@echo off
cd /d "%~dp0"
echo Starting Mimir local server on http://127.0.0.1:8765 ...
start "" /b powershell -NoProfile -Command "for ($i=0; $i -lt 40; $i++) { try { $r = Invoke-WebRequest -UseBasicParsing 'http://127.0.0.1:8765/api/health' -TimeoutSec 1; if ($r.StatusCode -eq 200) { Start-Process 'http://127.0.0.1:8765'; exit 0 } } catch {}; Start-Sleep -Milliseconds 500 }"
python -m uvicorn backend.app:app --host 127.0.0.1 --port 8765
