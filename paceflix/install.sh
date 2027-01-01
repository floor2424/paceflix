#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN_DIR="${HOME}/.local/bin"
DESKTOP_DIR="${HOME}/.local/share/applications"
ICON_DIR="${HOME}/.local/share/icons/hicolor/scalable/apps"
APP_ID="io.github.paceflix.player"

if [[ "${1:-}" == "--uninstall" ]]; then
    rm -f "${BIN_DIR}/paceflix"
    rm -f "${DESKTOP_DIR}/${APP_ID}.desktop"
    rm -f "${ICON_DIR}/${APP_ID}.svg"
    command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "${DESKTOP_DIR}" || true
    echo "Removed PaceFlix launcher and desktop entry."
    echo "Your watch progress stays in ~/.local/share/paceflix"
    echo "Your temporary video cache stays in ~/.cache/paceflix"
    exit 0
fi

mkdir -p "${BIN_DIR}" "${DESKTOP_DIR}" "${ICON_DIR}"
chmod +x "${APP_DIR}/paceflix.py"

cat > "${BIN_DIR}/paceflix" <<EOF
#!/usr/bin/env bash
FF_DIR="\${HOME}/.local/share/paceflix/vendor/ffmpeg/usr/lib64"
if [[ -d "\${FF_DIR}/ffmpeg" ]]; then
    export LD_LIBRARY_PATH="\${FF_DIR}/ffmpeg:\${FF_DIR}\${LD_LIBRARY_PATH:+:\${LD_LIBRARY_PATH}}"
    export _PACEFLIX_FFMPEG_EXEC=1
fi
exec python3 "${APP_DIR}/paceflix.py" "\$@"
EOF
chmod +x "${BIN_DIR}/paceflix"

cp -f "${APP_DIR}/paceflix.svg" "${ICON_DIR}/${APP_ID}.svg"

cat > "${DESKTOP_DIR}/${APP_ID}.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=PaceFlix
Comment=Watch One Pace & Muhn Pace in English Dub with progress saving, intro skipping, and auto-delete streaming
Exec=${BIN_DIR}/paceflix
Icon=${APP_ID}
Categories=AudioVideo;Video;Player;
Terminal=false
StartupWMClass=${APP_ID}
EOF

command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "${DESKTOP_DIR}" || true
echo "Installed PaceFlix! Launch from your app menu or run: paceflix"
