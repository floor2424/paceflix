# PaceFlix

Netflix-style **One Pace**, **Muhn Pace**, **One Piece**, and **One Piece Manga** client for **Linux**, **Windows**, and **Android / Meta Quest 3S** — with progressive download-while-watching streaming, auto-delete on finish, progress saving, intro skipping, subtitles, and automatic release checks on startup.

## Projects

| Directory | Platform | Highlights |
|---|---|---|
| [`paceflix/`](paceflix/README.md) | **Linux & Windows Desktop** (PySide6 + Qt Quick) | One Pace + Muhn Pace Dub (HTTP Range + optional BitTorrent magnets), Normal One Piece (`animesuge.cz` + KiwiSub links), One Piece Manga (`atsu.moe/manga/sVC2A`), subtitles, auto-skip intro, startup release checks |
| [`paceflix/windows/`](paceflix/windows/README.md) | **Windows Port** (`PaceFlix.exe` + batch installer) | Native `%APPDATA%` / `%LOCALAPPDATA%` storage, `paceflix.ico`, `install_windows.bat` shortcut installer, PyInstaller spec + GitHub Actions CI build |
| [`paceflix-android/`](paceflix-android/README.md) | **Android Phones & Meta Quest 3S** (Native Java APK, ~130 KB) | One Pace + Muhn Pace Dub, Normal One Piece (`animesuge.cz` + embedded `WebView` + KiwiSub links), One Piece Manga (`atsu.moe/manga/sVC2A` + Strip/Page reader), subtitles, auto-skip intro, startup release checks |

## Releases

Download the latest signed **`PaceFlix.apk`** (Android / Quest 3S) and **`PaceFlix-Windows.zip`** (Windows) from the [Releases](../../releases) page.

## Quick Start

- **Linux:** `cd paceflix && ./install.sh`
- **Windows:** Download **`PaceFlix-Windows.zip`** from Releases, extract, and run **`PaceFlix.exe`** (or run `paceflix\windows\install_windows.bat` from source). See [`paceflix/windows/README.md`](paceflix/windows/README.md).
- **Android / Quest 3S:** See [`paceflix-android/README.md`](paceflix-android/README.md) to install `PaceFlix.apk` or rebuild via `./build.sh`.

## Startup Release Checks

Every time PaceFlix launches (Linux, Windows, and Android), it silently checks **One Pace**, **Muhn Pace**, **One Piece** (`animesuge.cz`), and **One Piece Manga** (`atsu.moe/manga/sVC2A`) in the background and pops a toast notification whenever new episodes or chapters are added.

## Disclaimer

PaceFlix does not host any video or manga files. It is a client UI for publicly accessible third-party catalogs and user-initiated downloads.
