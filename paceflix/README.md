# PaceFlix

A Netflix-style Linux desktop app for watching **One Pace**, **Muhn Pace**, and the full **One Piece** anime — plus reading the **One Piece Manga** — with progressive download-while-watching streaming, automatic cleanup on finish, watch/read progress saving, intro skipping, subtitles, and automatic startup release checks.

## Features

- **Unified One Pace + Muhn Pace Dub Catalog**
  - Pulls all arcs directly from `https://onepace.net/en/watch` (metadata, backdrops, stills, chapters, English dub links, and BitTorrent magnets).
  - Pulls **Muhn Pace** dubbed folders from Google Drive to fill in arcs where One Pace does not yet have English dubs.
  - Switch between **Auto (Best Dub)**, **One Pace**, and **Muhn Pace** per arc or globally in Settings.
- **Stream-While-Downloading (HTTP Range + Optional BitTorrent)**
  - **Pixeldrain / Google Drive (HTTP):** Bootstraps MP4 header + tail `moov` atom first, then streams immediately through a local `127.0.0.1` HTTP Range server while downloading into a sparse file in the background.
  - **BitTorrent Magnets (Optional Setting):** Configurable One Pace host (`pixeldrain`, `fallback`, or `magnet`) powered by `libtorrent` with a strict sequential sliding piece window (so playback streams forward instead of downloading random chunks) and automatic English track selection on dual-audio `.mkv` files.
- **Normal One Piece Tab (`miruro.cx` — Native Player)**
  - Native episode browser for all 1,180 episodes with `DUB`/`SUB` badges, `FILLER` labels, range pills (`1–100` … `1101–1180`), cross-series search, and **completely separate progress tracking** (`normal_op_progress` — never modifies your One Pace progress or Continue Watching shelf).
  - Plays **natively inside PaceFlix's `PlayerView.qml`** via a local `127.0.0.1` HLS proxy (`Referer`-aware, auto-deletes temporary segments on finish/leave) — with `DUB | SUB` switching, exact intro/outro skip markers from Miruro's `skipTimes`, Auto-Skip Intro, `.vtt`/`.srt` subtitles, playback speed, and Next Episode countdown.
- **One Piece Manga Tab & Native Reader (`atsu.moe/manga/sVC2A`)**
  - Locked strictly to One Piece with chapter deduplication (preferring official releases), arc quick-jump pills, progress strip counting prior chapters, Vertical Strip and Single Page (`RTL`/`LTR`) reading modes, and local page caching.
- **Automatic Release Checks on Startup**
  - On every launch, PaceFlix silently checks **One Pace**, **Muhn Pace**, **One Piece** (`miruro.cx`), and **One Piece Manga** (`atsu.moe/manga/sVC2A`) in the background and notifies you via toast whenever new episodes or chapters are added.
- **Netflix-Style UI & QoL**
  - OLED `#08080A` dark theme, frosted sliding navbar, floating rounded hero billboard, pure 16:9 artwork shelves, smooth transitions, auto-delete on finish (with per-episode pin), pre-load next episode, exact intro/outro markers, **Auto-Skip Intro** toggle, and single end-of-episode Next Episode card.
- **Subtitles**
  - Indexes and lazily downloads `.ass` subtitles from `one-pace/one-pace-public-subtitles`, preferring **English CC (Dub)** dubtitles on One Pace Dub episodes, with local `.ass`/`.ssa`/`.srt`/`.vtt` loading, per-episode sync offset (`−0.5s`/`+0.5s`), size presets, and outlined/boxed styles.

## Requirements (Linux)

- Python 3.10+ with `PySide6` (including `QtMultimedia` and `QtWebEngineQuick`), `requests`
- `ffmpeg` / `ffprobe` (for HEVC 10-bit `.mkv` torrent playback, RPM Fusion's `libavcodec-freeworld` is needed on Fedora; PaceFlix checks `~/.local/share/paceflix/vendor/ffmpeg/` automatically if present)
- Optional: `libtorrent` Python bindings (checked in system Python and `~/.local/share/paceflix/vendor/libtorrent/`)

## Run & Install

```bash
python3 ./paceflix.py
```

Install into your Linux desktop app menu:

```bash
./install.sh
```

Remove launcher with:

```bash
./install.sh --uninstall
```

## Keyboard Shortcuts (Player)

| Key | Action |
|---|---|
| `Space` / `K` | Play / Pause |
| `Left` / `Right` | Seek -10s / +10s |
| `J` / `L` | Seek -30s / +30s |
| `Up` / `Down` | Volume +5% / -5% |
| `M` | Mute / Unmute |
| `C` | Toggle subtitles on / off |
| `[` / `]` | Nudge subtitle sync −0.5s / +0.5s |
| `S` | Skip Intro |
| `I` | Mark Intro Start (first 25s) / Intro End (after 25s) |
| `O` | Mark Outro / Credits Start |
| `N` / `P` | Next / Previous Episode |
| `F` | Toggle Fullscreen |
| `Esc` | Exit Fullscreen / Back |

## Paths & Storage

- Watch/read progress & settings: `~/.local/share/paceflix/paceflix.db`
- Temporary episode cache: `~/.cache/paceflix/episodes/`
- Cached artwork & manga pages: `~/.cache/paceflix/artwork/`, `~/.cache/paceflix/manga/`

## Troubleshooting

- **Pixeldrain free bandwidth limit (429/403):** Lower resolution to `720p`/`480p`, switch One Pace host to **BitTorrent Magnets** in Settings, switch to Muhn Pace where available, or add a Pixeldrain Pro API key.
- **Black screen on 10-bit HEVC torrent `.mkv` files:** Install full HEVC decoding libraries (e.g. `libavcodec-freeworld` on Fedora).
- **Embedded / HLS stream issues:** Try switching `DUB | SUB` in the top bar or re-opening the episode to refresh the HLS token.
