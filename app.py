"""
Mimir — Intelligent Understanding System
Native Windows Desktop Window Launcher & PyInstaller Entry Point
"""

from __future__ import annotations

import argparse
import ctypes
import os
import socket
import sys
import threading
import time
import urllib.request
import webbrowser
from pathlib import Path


def _is_frozen() -> bool:
    return bool(getattr(sys, "frozen", False))


def get_resource_path(relative_path: str) -> Path:
    if _is_frozen():
        base_dir = Path(getattr(sys, "_MEIPASS", Path(sys.executable).resolve().parent))
    else:
        base_dir = Path(__file__).resolve().parent
    return base_dir / relative_path


def _configure_frozen_environment() -> None:
    if not _is_frozen():
        return
    local_root = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "Mimir"
    data_dir = local_root / "data"
    data_dir.mkdir(parents=True, exist_ok=True)
    os.environ.setdefault("MIMIR_DB_PATH", str(data_dir / "mimir_vault.db"))

    # Add bundled ffmpeg binary dir if present (supports both PyInstaller 6 _internal & exe root)
    exe_dir = Path(sys.executable).resolve().parent
    meipass_dir = Path(getattr(sys, "_MEIPASS", exe_dir))
    for cand in (exe_dir / "bin", meipass_dir / "bin"):
        if cand.is_dir():
            os.environ["PATH"] = str(cand) + os.pathsep + os.environ.get("PATH", "")


class _SafeStream:
    def __init__(self, log_file=None) -> None:
        self.log_file = log_file

    def write(self, data) -> None:
        if self.log_file:
            try:
                self.log_file.write(str(data))
                self.log_file.flush()
            except Exception:
                pass

    def flush(self) -> None:
        if self.log_file:
            try:
                self.log_file.flush()
            except Exception:
                pass

    def isatty(self) -> bool:
        return False


def _redirect_windowed_streams() -> None:
    if sys.platform != "win32":
        return
    log_handle = None
    try:
        log_dir = Path(os.environ.get("LOCALAPPDATA") or Path.home()) / "Mimir"
        log_dir.mkdir(parents=True, exist_ok=True)
        log_handle = open(log_dir / "mimir.log", "a", encoding="utf-8", errors="replace")
    except Exception:
        log_handle = None

    if sys.stdout is None:
        sys.stdout = _SafeStream(log_handle)
    if sys.stderr is None:
        sys.stderr = _SafeStream(log_handle)

    if "--console" not in sys.argv and "--debug" not in sys.argv:
        try:
            hwnd = ctypes.windll.kernel32.GetConsoleWindow()
            if hwnd:
                ctypes.windll.user32.ShowWindow(hwnd, 0)
        except Exception:
            pass


def _find_available_port(preferred: int = 8765) -> int:
    for candidate in (preferred, 0):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                s.bind(("127.0.0.1", candidate))
                return int(s.getsockname()[1])
            except OSError:
                continue
    return preferred


def _wait_for_server(port: int, timeout_s: float = 15.0) -> bool:
    deadline = time.monotonic() + timeout_s
    health_url = f"http://127.0.0.1:{port}/api/health"
    while time.monotonic() < deadline:
        try:
            with urllib.request.urlopen(health_url, timeout=1.0) as resp:
                if resp.status == 200:
                    return True
        except Exception:
            time.sleep(0.2)
    return False


def _close_pyinstaller_splash() -> None:
    try:
        import pyi_splash  # type: ignore

        if pyi_splash.is_alive():
            pyi_splash.close()
    except Exception:
        pass


def main() -> None:
    _redirect_windowed_streams()
    _configure_frozen_environment()

    parser = argparse.ArgumentParser(description="Mimir Local-First Intelligent Understanding System")
    parser.add_argument("--port", type=int, default=8765, help="Preferred local HTTP port")
    parser.add_argument("--browser", action="store_true", help="Open in default web browser instead of native window")
    parser.add_argument("--headless", action="store_true", help="Run API server only without opening a window")
    args, _unknown = parser.parse_known_args()

    import uvicorn
    from backend.app import app

    port = _find_available_port(args.port)
    url = f"http://127.0.0.1:{port}"

    config = uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning")
    server = uvicorn.Server(config)

    server_thread = threading.Thread(target=server.run, daemon=True)
    server_thread.start()

    _wait_for_server(port, timeout_s=15.0)
    _close_pyinstaller_splash()

    if args.headless:
        try:
            while server_thread.is_alive():
                time.sleep(0.5)
        except KeyboardInterrupt:
            server.should_exit = True
        return

    if not args.browser:
        try:
            import webview  # type: ignore

            ico_path = get_resource_path("Mimir.ico")
            window = webview.create_window(
                "Mimir — Understand Everything",
                url=url,
                width=1320,
                height=840,
                min_size=(960, 640),
                background_color="#09090b",
            )
            icon_arg = str(ico_path) if ico_path.exists() else None
            webview.start(icon=icon_arg)
            server.should_exit = True
            return
        except Exception:
            pass

    webbrowser.open(url)
    try:
        while server_thread.is_alive():
            time.sleep(0.5)
    except KeyboardInterrupt:
        server.should_exit = True


if __name__ == "__main__":
    main()
