# PaceFlix

Netflix-style **One Pace**, **Muhn Pace**, **One Piece**, and **One Piece Manga** client for **Linux**, **Windows**, and **Android / Meta Quest 3S** — with progressive stream-while-downloading, auto-delete on finish, progress saving, intro skipping, subtitles, and automatic startup release checks.

> [!WARNING]
> **Using BitTorrent Magnets? Use a VPN.**
> The optional **BitTorrent** host mode on desktop uses peer-to-peer (P2P) downloads, which makes your public IP address visible to other peers in the swarm unless you are connected to a VPN. If you do not want to use a VPN, leave the One Pace stream host set to **Pixeldrain** (or use **Muhn Pace** via Google Drive).

---

## Player Demo

![PaceFlix player demo showing CC subtitles, progressive buffered seek bar, Skip Intro disappearing after one click with Undo, and Next Episode countdown](docs/media/player_demo.gif)

*Live capture of `PlayerView.qml`: English CC subtitles, live chunk buffering inside the seek bar, **Skip Intro (+85s)** disappearing immediately after clicking once (showing **Undo skip**), and the single end-of-episode **Next Episode** countdown card.*

---

## Screenshots

| Home (One Pace & Muhn Pace Dub) | One Piece (`animesuge.cz` + KiwiSub) |
|---|---|
| ![PaceFlix Home hero billboard and Continue Watching](docs/media/home.png) | ![Normal One Piece tab with 1,180 episodes, range pills, and Dub/Sub badges](docs/media/one_piece.png) |

| One Piece Manga (`atsu.moe/manga/sVC2A`) | Native Manga Reader |
|---|---|
| ![One Piece Manga chapter browser with arc quick-jump pills](docs/media/manga.png) | ![Native Manga Reader displaying Chapter 1](docs/media/manga_reader.png) |

| Settings (Stream Hosts, BitTorrent & Cache) |
|---|
| ![PaceFlix Settings showing One Pace host selector, libtorrent status, and cache controls](docs/media/settings.png) |

---

## Platforms & Downloads

| Directory | Platform | Download / Install |
|---|---|---|
| [`paceflix/`](paceflix/README.md) | **Linux Desktop** (PySide6 + Qt Quick) | Run `cd paceflix && ./install.sh` |
| [`paceflix/windows/`](paceflix/windows/README.md) | **Windows 10 / 11** (`PaceFlix.exe`) | Download `PaceFlix-Windows.zip` from [Releases](../../releases) |
| [`paceflix-android/`](paceflix-android/README.md) | **Android Phones & Meta Quest 3S** (`PaceFlix.apk`) | Download signed `PaceFlix.apk` (~130 KB) from [Releases](../../releases) |

### Key Features

- **Unified One Pace + Muhn Pace Dub** — Auto-merges One Pace official dubs with Muhn Pace Google Drive dubs (with per-arc `Auto Dub` / `One Pace` / `Muhn Pace` overrides).
- **Stream-While-Downloading** — Sparse-file HTTP Range proxy (`127.0.0.1`) bootstraps the MP4 header + tail `moov` atom first so playback starts immediately and seeking prioritizes missing chunks on demand.
- **Optional BitTorrent Magnets (Desktop)** — Switchable in Settings (`Pixeldrain` / `Auto Fallback` / `BitTorrent`) using `libtorrent` with a strict sequential sliding piece window and automatic English audio selection on dual-audio `.mkv` files. *(Always pair with a VPN.)*
- **Normal One Piece Tab (`miruro.cx` — Native Player on Desktop)** — Browse all 1,180 episodes with `DUB`/`SUB` badges, `FILLER` tags, 100-episode range pills, and cross-series search. On desktop, plays natively inside PaceFlix's `PlayerView.qml` via a local `127.0.0.1` HLS proxy with `DUB`/`SUB` switching, exact intro/outro skip times, `.vtt`/`.srt` subtitles, auto-cleaning segment cache, and **isolated progress saving** that never touches One Pace. *(Android currently uses `animesuge.cz` `WebView` + KiwiSub links.)*
- **One Piece Manga Tab & Reader (`atsu.moe/manga/sVC2A`)** — Strictly locked to One Piece, deduplicates chapters preferring official releases, offers arc quick-jump pills, Vertical Strip & Single Page (`RTL`/`LTR`) modes, and caches pages locally.
- **Automatic Release Checks on Startup** — On every launch (Linux, Windows, and Android), PaceFlix silently checks One Pace, Muhn Pace, One Piece, and One Piece Manga in the background and shows a toast whenever new episodes or chapters are added.
- **QoL Extras** — Auto-delete on finish (with per-episode pin), background pre-load of the next episode at `72%`, caught-up progress counters (counting prior episodes/chapters for mid-series switchers), **Auto-Skip Intro** toggle, one-click **Skip Intro** (vanishes after pressing once), and CC/JP subtitles with live sync offset.

---

## Installation

### Linux

Requires Python 3.10+, `PySide6` (including `QtMultimedia` and `QtWebEngineQuick`), `requests`, and `ffmpeg`/`ffprobe` (optional: `libtorrent` for BitTorrent magnets).

```bash
git clone https://github.com/floor2424/paceflix.git
cd paceflix/paceflix
./install.sh
```

Launch **PaceFlix** from your app menu or run `paceflix`. Uninstall with `./install.sh --uninstall`.

### Windows

#### Option 1 — Prebuilt `PaceFlix.exe` (Recommended)
1. Download **`PaceFlix-Windows.zip`** from the latest [GitHub Release](../../releases).
2. Extract the `PaceFlix` folder somewhere permanent (e.g. `C:\Apps\PaceFlix`).
3. Run **`PaceFlix.exe`**.

> **Windows SmartScreen:** Because the open-source build is unsigned, click **More info → Run anyway** on first launch.

#### Option 2 — Run from Source
1. Install **Python 3.12** (check **"Add Python to PATH"** during setup — recommended so `libtorrent` wheels install cleanly).
2. Run `paceflix\windows\install_windows.bat` to install dependencies and create Desktop & Start Menu shortcuts (or `paceflix\windows\run.bat` to launch directly).

#### Data Paths (Windows)
- Database & settings: `%APPDATA%\PaceFlix\paceflix.db`
- Video cache: `%LOCALAPPDATA%\PaceFlix\Cache\episodes\`
- Artwork & manga cache: `%LOCALAPPDATA%\PaceFlix\Cache\artwork\`, `%LOCALAPPDATA%\PaceFlix\Cache\manga\`

> **BitTorrent on Windows:** The prebuilt `PaceFlix-Windows.zip` bundles `libtorrent` (via Python 3.12). Remember to use a **VPN** if you enable BitTorrent magnet streaming.

### Android & Meta Quest 3S

1. Download **`PaceFlix.apk`** from the latest [GitHub Release](../../releases).
2. **Phone:** Open the APK and allow *Install unknown apps* for your file manager/browser.
3. **Quest 3S:** Install via SideQuest or `adb install -r PaceFlix.apk`, then open **Library → Unknown Sources → PaceFlix**.

> Native in-app BitTorrent magnet streaming and 10-bit HEVC software decoding are currently **desktop-only** (Linux & Windows).

---

## External Content Sources & Permissions

PaceFlix does **not** host, upload, or distribute any anime, video, subtitle, or manga content. It acts strictly as a client UI for these publicly accessible third-party services:

| Source | Purpose | Notes |
|---|---|---|
| `onepace.net` | One Pace arc metadata, stills, dub/sub links, and magnet metadata | May occasionally show a `/go/verify` check; PaceFlix hands that off to your browser rather than bypassing it. |
| **Pixeldrain** (`pixeldrain.com`) | Primary HTTP host for One Pace episodes | Free tier enforces a daily IP bandwidth cap (~6 GB/day). Optional API key supported in Settings. |
| **BitTorrent Swarm** *(opt-in)* | Alternative One Pace source (`Auto Fallback` or `BitTorrent` mode) | P2P protocol — **exposes your public IP address unless using a VPN.** Disabled by default. |
| **Google Drive** (`drive.google.com`) | **Muhn Pace** English Dub folders & video streams | Fills arcs not yet dubbed by One Pace. Popular files may hit temporary Drive quotas. |
| `one-pace/one-pace-public-subtitles` (GitHub) | English CC (Dub) & Japanese-translation `.ass` subtitles | Downloaded lazily per episode and cached locally. |
| `miruro.cx` + upstream HLS CDNs | Normal One Piece tab on **Desktop** (1,180 episodes, direct `.m3u8` streams, `.vtt`/`.srt` subs, exact intro/outro `skipTimes`) | Streamed natively via PaceFlix's local `127.0.0.1` HLS proxy with automatic segment cleanup on exit/finish. |
| `animesuge.cz` + `megaplay.buzz` / KiwiSub | Normal One Piece tab on **Android** | Played via `WebView` with popup blocking; KiwiSub links open in external browser. |
| `atsu.moe/manga/sVC2A` + `cdn.atsu.moe` | One Piece Manga tab & reader | Strictly restricted to manga ID `sVC2A` (One Piece only). |
| `image.tmdb.org` | Hero backdrop artwork on the Normal One Piece tab | Cached locally after first fetch. |

### App Permissions

#### Android & Meta Quest 3S (`AndroidManifest.xml`)
| Permission / Feature | Why It Is Needed |
|---|---|
| `INTERNET` | Fetching catalogs, subtitles, manga pages, and streaming episodes. |
| `ACCESS_NETWORK_STATE` | Checking connectivity before streaming/syncing. |
| `WAKE_LOCK` | Keeping the screen awake during video playback. |
| `hardware.touchscreen` *(optional)* | Allows install on Meta Quest 3S and non-touch devices. |
| `hardware.vr.headtracking` *(optional)* | Marks compatibility with Quest 2 / Pro / 3 / 3S 2D panels without requiring VR mode. |

No storage, camera, microphone, location, contacts, or account permissions are requested. All app data and temporary video caches live inside the app's private sandbox directory.

#### Desktop (Linux & Windows)
- **Outbound network access** to the sources listed above.
- **Local loopback socket (`127.0.0.1`)** for the built-in HTTP Range streaming proxy (never exposed on your LAN).
- **Local filesystem read/write** under `~/.local/share/paceflix` & `~/.cache/paceflix` (Linux) or `%APPDATA%\PaceFlix` & `%LOCALAPPDATA%\PaceFlix\Cache` (Windows).
- **BitTorrent peer socket** — opened *only* when you explicitly play an episode using the opt-in BitTorrent magnet mode.

---

## Troubleshooting

### Pixeldrain rate limits (HTTP 429 / 403 / 6 GB cap)
- Lower **Preferred Resolution** in Settings to `720p` or `480p`.
- Switch to **Muhn Pace** for that arc if available.
- On desktop, switch **One Pace Stream Host** to **BitTorrent** or **Auto Fallback** *(use a **VPN** for BitTorrent!)*.
- Optionally add a Pixeldrain Pro API key in **Settings**.

### "`/go/verify` verification required" on One Pace
- One Pace occasionally asks browsers to confirm a link. Click **Open in Browser** inside PaceFlix, complete the check yourself, then paste the resulting Pixeldrain URL back into the prompt.

### Black screen or audio-only on 10-bit HEVC BitTorrent `.mkv` files
- **Linux (Fedora):** Stock `ffmpeg-free` omits HEVC decoding. Install RPM Fusion's `libavcodec-freeworld` (PaceFlix automatically loads `~/.local/share/paceflix/vendor/ffmpeg/usr/lib64/` if vendored there).
- **Windows:** Make sure Windows has HEVC support or play the HTTP Pixeldrain MP4 stream instead.

### BitTorrent shows "Not installed" or connects slowly
- On **Linux (Fedora)**, install `rb_libtorrent-python3`.
- On **Windows** running from source, use **Python 3.12** so `pip install libtorrent` finds a prebuilt wheel (the prebuilt `PaceFlix-Windows.zip` bundles it automatically).
- Initial peer discovery typically takes 5–20 seconds depending on swarm seeders. Always use a **VPN** when torrenting.

### Google Drive (Muhn Pace) download quota exceeded
- Google Drive temporarily throttles heavily downloaded files. Try again later, or check whether One Pace has released an official dub for that episode (PaceFlix re-checks automatically on launch).

### Subtitles missing or out of sync
- Press `C` to toggle subtitles or open the **CC** menu to switch between English CC (Dub), English (JP Sub), or a local `.ass`/`.ssa`/`.srt`/`.vtt` file.
- Use `[` / `]` (or `−0.5s` / `+0.5s` buttons) to nudge sync per episode (useful for minor Muhn Pace timing differences).

### Normal One Piece embedded player fails or shows a blank frame
- Click a different **Server** pill (`Vidstream-2`, `HD-2`, `VidPlay`), or click **Full Page** in the player bar to load the episode page directly.
- Note that **KiwiSub** links are Sub-only and open in your default browser rather than downloading inside the app.

### Windows SmartScreen blocks `PaceFlix.exe`
- Unsigned open-source builds trigger SmartScreen. Click **More info → Run anyway**, or run from source via `paceflix\windows\install_windows.bat`.

### Android / Quest 3S won't install the APK
- On Android, enable *Install unknown apps* for your browser or file manager.
- On Quest 3S, enable Developer Mode and install with SideQuest or `adb install -r PaceFlix.apk`, then check **Library → Unknown Sources**.

---

## Disclaimer

PaceFlix is an unofficial open-source media client. It does not host or distribute copyrighted media and does not bypass CAPTCHAs, access controls, or ad interstitials. All trademarks and content belong to their respective owners. Use BitTorrent mode responsibly and with a VPN.

## License

Licensed under the [GNU General Public License v3.0](LICENSE) (GPL-3.0).
