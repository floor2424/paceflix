"""Sharp, renderer-independent colored SVG icon provider for QML (image://icon/<name>/<rrggbb>)."""

from __future__ import annotations

from pathlib import Path

from PySide6.QtCore import QSize, Qt
from PySide6.QtGui import QColor, QImage, QPainter
from PySide6.QtQuick import QQuickImageProvider
from PySide6.QtSvg import QSvgRenderer


class SvgIconProvider(QQuickImageProvider):
    def __init__(self, icons_dir: Path) -> None:
        super().__init__(QQuickImageProvider.ImageType.Image)
        self.icons_dir = Path(icons_dir)
        self._raw_cache: dict[str, str] = {}

    def requestImage(self, img_id: str, size: QSize, requested_size: QSize) -> QImage:
        # img_id format: "<name>" or "<name>/<hex>" (without '#')
        parts = img_id.split("/", 1)
        name = parts[0].strip()
        hex_color = f"#{parts[1].strip()}" if len(parts) > 1 and parts[1].strip() else "#FFFFFF"
        if not QColor.isValidColorName(hex_color):
            hex_color = "#FFFFFF"

        raw = self._raw_cache.get(name)
        if raw is None:
            svg_path = self.icons_dir / f"{name}.svg"
            if not svg_path.exists():
                empty = QImage(24, 24, QImage.Format.Format_ARGB32_Premultiplied)
                empty.fill(Qt.GlobalColor.transparent)
                return empty
            raw = svg_path.read_text(encoding="utf-8")
            self._raw_cache[name] = raw

        colored = raw.replace("#FFFFFF", hex_color).replace("currentColor", hex_color)
        w = requested_size.width() if requested_size.width() > 0 else 48
        h = requested_size.height() if requested_size.height() > 0 else w

        img = QImage(w, h, QImage.Format.Format_ARGB32_Premultiplied)
        img.fill(Qt.GlobalColor.transparent)
        renderer = QSvgRenderer(colored.encode("utf-8"))
        painter = QPainter(img)
        renderer.render(painter)
        painter.end()
        return img
