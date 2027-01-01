# PaceFlix for Windows

## Option 1: Prebuilt `PaceFlix.exe` (Recommended)
1. Download **`PaceFlix-Windows.zip`** from the latest [GitHub Release](../../releases).
2. Extract the entire zip folder somewhere permanent (e.g. `C:\Apps\PaceFlix`).
3. Run **`PaceFlix.exe`** (inside the extracted `PaceFlix` folder).

> **Windows SmartScreen:** Since this open-source build is unsigned, click **More info → Run anyway** on the first launch.

## Option 2: Run from Source
1. Install **Python 3.12** (check **"Add Python to PATH"** during setup — Python 3.12 is recommended so `libtorrent` wheels install cleanly for BitTorrent magnets).
2. Double-click **`install_windows.bat`** to install dependencies and create Desktop + Start Menu shortcuts (or double-click **`run.bat`** to launch without shortcuts).

## Build `PaceFlix.exe` Locally
```bat
pip install -r windows\requirements-windows.txt pyinstaller
pyinstaller --noconfirm windows\paceflix.spec
```
Output is written to `dist\PaceFlix\PaceFlix.exe`.

## Data Paths on Windows
- Watch/read progress & settings: `%APPDATA%\PaceFlix\paceflix.db`
- Temporary episode cache: `%LOCALAPPDATA%\PaceFlix\Cache\episodes\`
- Cached artwork & manga pages: `%LOCALAPPDATA%\PaceFlix\Cache\artwork\`, `%LOCALAPPDATA%\PaceFlix\Cache\manga\`
