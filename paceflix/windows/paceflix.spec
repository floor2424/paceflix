# -*- mode: python ; coding: utf-8 -*-
"""PyInstaller spec for building PaceFlix on Windows (onedir bundle -> PaceFlix.exe)."""

import os
from pathlib import Path
from PyInstaller.utils.hooks import collect_submodules

spec_dir = Path(SPECPATH).resolve()
app_dir = spec_dir.parent

datas = [
    (str(app_dir / "qml"), "qml"),
    (str(app_dir / "paceflix.svg"), "."),
    (str(spec_dir / "paceflix.ico"), "windows"),
]

hiddenimports = collect_submodules("core") + [
    "PySide6.QtSvg",
    "PySide6.QtMultimedia",
    "PySide6.QtMultimediaWidgets",
    "PySide6.QtWebEngineQuick",
    "PySide6.QtWebEngineCore",
    "PySide6.QtQuickControls2",
    "PySide6.QtNetwork",
]

try:
    import libtorrent  # noqa: F401
    hiddenimports.append("libtorrent")
except Exception:
    pass

a = Analysis(
    [str(app_dir / "paceflix.py")],
    pathex=[str(app_dir)],
    binaries=[],
    datas=datas,
    hiddenimports=hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=["tkinter", "unittest", "pytest", "matplotlib", "numpy"],
    noarchive=False,
)

pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name="PaceFlix",
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,
    console=False,
    icon=str(spec_dir / "paceflix.ico") if (spec_dir / "paceflix.ico").exists() else None,
)

coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=False,
    name="PaceFlix",
)
