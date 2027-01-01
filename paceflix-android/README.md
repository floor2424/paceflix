# PaceFlix for Android & Meta Quest 3S

A lightweight (~130 KB), zero-bloat native Android APK port of **PaceFlix** (v1.1.0) built for **Android phones** and **Meta Quest 3S** (Horizon OS 2D theater panel app).

## Features Included
- **One Pace + Muhn Pace English Dub catalog** (auto-merged with per-arc `Auto Dub` / `One Pace` / `Muhn Pace` switcher)
- **Normal One Piece tab (`animesuge.cz`)** with all episodes, `DUB`/`SUB` badges, 100-episode range pills, cross-series search, caught-up progress counter, embedded `WebView` player (`DUB`/`SUB` server switcher, `Full Page` toggle, popup blocking, fullscreen), and **KiwiSub** download links (opened in browser)
- **One Piece Manga tab & native reader (`atsu.moe/manga/sVC2A`)** with chapter deduplication (preferring official releases), arc quick-jump pills, range pills, search, sort toggle, progress tracking, **Vertical Strip** & **Single Page (`RTL`/`LTR`)** reader modes, and local page caching
- **Automatic release checks on startup** — silently checks One Pace, Muhn Pace, One Piece, and One Piece Manga on every launch and notifies you when new episodes or chapters drop
- **Stream-while-downloading** sparse-file HTTP Range engine (`moov`-at-end MP4 bootstrap + local `127.0.0.1` proxy + live buffered seekbar)
- **Auto-delete on finish** (with per-episode `☆`/`★` pin toggle) and background pre-load of the next episode at `72%`
- **Subtitles** from `one-pace/one-pace-public-subtitles` (English CC dubtitles + JP subs + Muhn Pace timing + local `.ass`/`.srt`/`.vtt` loader + `−0.5s`/`+0.5s` sync + `Box`/size settings)
- **Modern OLED Netflix-style UI**, one-click `Auto-Skip` intro toggle, custom per-arc Intro/Outro markers, playback speed (`0.75x–2.0x`), single end-of-episode Next Episode card, and `/go/verify` browser handoff
- **Quest 3S & keyboard controls**: touch/laser-friendly pill buttons, `Space` play/pause, `D-Pad Left/Right` ±10s, `C` subtitles, `S` skip intro, `N` next episode

> **Note:** Native in-app BitTorrent magnet streaming and 10-bit HEVC software decoding require large native C++ libraries (`libtorrent` + FFmpeg) and are currently desktop-only.

## Install on Android Phone
1. Download `PaceFlix.apk` from the latest GitHub Release (or build it below).
2. Open it and allow "Install unknown apps" for your file manager/browser.
3. Launch **PaceFlix**.

## Install on Meta Quest 3S
- Via **SideQuest**: connect your Quest 3S with Developer Mode enabled and drag-and-drop `PaceFlix.apk`.
- Or via **adb**:
  ```bash
  adb install -r ./PaceFlix.apk
  ```
- Open **Library → Unknown Sources → PaceFlix** inside Quest 3S.

## Rebuild
```bash
./build.sh
```
Uses JDK 17 & Android SDK (`android-35` / `build-tools 35.0.0`) under `~/.cache/paceflix-build` (or set `PACEFLIX_TOOLCHAIN`), with no Android Studio or Gradle required.
