#!/usr/bin/env python3
"""PaceFlix — Netflix-style desktop player for One Pace, Muhn Pace, One Piece & Manga."""

from __future__ import annotations

import os
import signal
import sys
from pathlib import Path

ROOT_DIR = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
if str(ROOT_DIR) not in sys.path:
    sys.path.insert(0, str(ROOT_DIR))

# Linux: load vendored RPM Fusion libavcodec-freeworld (HEVC 10-bit decoder) before QtMultimedia loads
if sys.platform.startswith("linux"):
    _FF_ROOT = Path.home() / ".local" / "share" / "paceflix" / "vendor" / "ffmpeg" / "usr" / "lib64"
    _FF_DIRS = [str(_FF_ROOT / "ffmpeg"), str(_FF_ROOT)]
    if (
        os.environ.get("_PACEFLIX_FFMPEG_EXEC") != "1"
        and (_FF_ROOT / "ffmpeg" / "libavcodec.so.62").exists()
    ):
        cur_ld = os.environ.get("LD_LIBRARY_PATH", "")
        cur_parts = [p for p in cur_ld.split(":") if p]
        if any(d not in cur_parts for d in _FF_DIRS):
            env = dict(os.environ)
            env["LD_LIBRARY_PATH"] = ":".join(_FF_DIRS + cur_parts)
            env["_PACEFLIX_FFMPEG_EXEC"] = "1"
            os.execvpe(sys.executable, [sys.executable, *sys.argv], env)

# Use Basic controls style for clean dark-mode widgets on Linux & Windows
os.environ.setdefault("QT_QUICK_CONTROLS_STYLE", "Basic")

from PySide6.QtCore import QUrl
from PySide6.QtGui import QGuiApplication, QIcon
from PySide6.QtQml import QQmlApplicationEngine

try:
    from PySide6.QtWebEngineQuick import QtWebEngineQuick
    QtWebEngineQuick.initialize()
except Exception:
    pass

from core.config import APP_ID, APP_NAME
from core.controller import PaceFlixController
from core.icons import SvgIconProvider


def main() -> int:
    if hasattr(signal, "SIGINT"):
        signal.signal(signal.SIGINT, signal.SIG_DFL)

    if sys.platform == "win32":
        try:
            import ctypes
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(APP_ID)
        except Exception:
            pass

    app = QGuiApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    if sys.platform.startswith("linux"):
        app.setDesktopFileName(APP_ID)
    app.setOrganizationName("PaceFlix")

    ico_path = ROOT_DIR / "windows" / "paceflix.ico"
    svg_path = ROOT_DIR / "paceflix.svg"
    if sys.platform == "win32" and ico_path.exists():
        app.setWindowIcon(QIcon(str(ico_path)))
    elif svg_path.exists():
        app.setWindowIcon(QIcon(str(svg_path)))

    controller = PaceFlixController()
    engine = QQmlApplicationEngine()
    engine.addImageProvider("icon", SvgIconProvider(ROOT_DIR / "qml" / "icons"))
    engine.rootContext().setContextProperty("appController", controller)

    qml_path = ROOT_DIR / "qml" / "Main.qml"
    engine.load(QUrl.fromLocalFile(str(qml_path)))
    if not engine.rootObjects():
        controller.shutdown()
        return 1

    # controller.__init__ schedules the silent startup release check across all feeds
    exit_code = app.exec()
    controller.shutdown()
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
