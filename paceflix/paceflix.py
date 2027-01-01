#!/usr/bin/env python3
"""PaceFlix — Netflix-style Linux player for One Pace & Muhn Pace (English Dub)."""

from __future__ import annotations

import os
import signal
import sys
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parent
if str(ROOT_DIR) not in sys.path:
    sys.path.insert(0, str(ROOT_DIR))

# Load vendored RPM Fusion libavcodec-freeworld (HEVC 10-bit decoder) before QtMultimedia loads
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

# Use Fusion controls style for clean dark-mode widgets on Wayland/Linux
os.environ.setdefault("QT_QUICK_CONTROLS_STYLE", "Basic")

from PySide6.QtCore import QTimer, QUrl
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
    signal.signal(signal.SIGINT, signal.SIG_DFL)

    app = QGuiApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    app.setDesktopFileName(APP_ID)
    app.setOrganizationName("PaceFlix")

    icon_path = ROOT_DIR / "paceflix.svg"
    if icon_path.exists():
        app.setWindowIcon(QIcon(str(icon_path)))

    controller = PaceFlixController()
    engine = QQmlApplicationEngine()
    engine.addImageProvider("icon", SvgIconProvider(ROOT_DIR / "qml" / "icons"))
    engine.rootContext().setContextProperty("appController", controller)

    qml_path = ROOT_DIR / "qml" / "Main.qml"
    engine.load(QUrl.fromLocalFile(str(qml_path)))
    if not engine.rootObjects():
        controller.shutdown()
        return 1

    # Sync One Pace & Muhn Pace catalogs shortly after first frame paints
    QTimer.singleShot(250, controller.refreshCatalog)

    exit_code = app.exec()
    controller.shutdown()
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
