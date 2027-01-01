"""Offline unit & integration tests for PaceFlix core modules and QML UI."""

from __future__ import annotations

import os
import struct
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from core.catalog import (  # noqa: E402
    CatalogService,
    VerificationRequiredError,
    normalize_arc_key,
    parse_duration_seconds,
    parse_episode_number,
    parse_gdrive_folder_html,
    parse_onepace_watch_html,
    pick_best_stream,
)
from core.config import CHUNK_SIZE  # noqa: E402
from core.database import Database  # noqa: E402
from core.downloader import (  # noqa: E402
    DownloadManager,
    EpisodeStream,
    merge_intervals,
    parse_mp4_moov_range,
)
from core.server import LocalStreamServer  # noqa: E402
from core.subtitles import (  # noqa: E402
    _extract_index_from_paths,
    parse_ass,
    parse_srt_or_vtt,
)


def _make_fake_mp4_with_tail_moov(total_size: int = 3 * 1024 * 1024 + 512345) -> bytes:
    """Build a synthetic MP4 byte blob with ftyp + free + mdat + moov at the end."""
    ftyp = struct.pack(">I4s", 32, b"ftyp") + b"isom" + b"\x00" * 20
    free = struct.pack(">I4s", 8, b"free")
    moov_size = 4096
    mdat_size = total_size - len(ftyp) - len(free) - moov_size
    mdat_header = struct.pack(">I4s", mdat_size, b"mdat")
    mdat_body = bytearray(mdat_size - 8)
    # Deterministic pattern for verification
    for i in range(0, len(mdat_body), 4096):
        mdat_body[i : i + 4] = struct.pack(">I", i)
    moov = struct.pack(">I4s", moov_size, b"moov") + b"M" * (moov_size - 8)
    blob = ftyp + free + mdat_header + bytes(mdat_body) + moov
    assert len(blob) == total_size
    return blob


class _RangeMockHandler(BaseHTTPRequestHandler):
    blob: bytes = b""
    requested_ranges: list[str] = []

    def log_message(self, format, *args):  # noqa: A002
        return

    def do_GET(self):
        rng = self.headers.get("Range")
        self.requested_ranges.append(rng or "FULL")
        total = len(self.blob)
        if rng and rng.startswith("bytes="):
            s_str, e_str = rng[6:].split("-", 1)
            start = int(s_str)
            end = int(e_str) if e_str else total - 1
            end = min(end, total - 1)
            body = self.blob[start : end + 1]
            self.send_response(206)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(200)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Length", str(total))
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            self.wfile.write(self.blob)


class TestCatalogParsers(unittest.TestCase):
    def test_helpers(self):
        self.assertEqual(parse_duration_seconds("1 hr, 25 min"), 5100.0)
        self.assertEqual(parse_duration_seconds("17 min"), 1020.0)
        self.assertEqual(normalize_arc_key("29_PunkHazard"), "punkhazard")
        self.assertEqual(normalize_arc_key("20_Post Enies Lobby"), "postenieslobby")
        self.assertEqual(parse_episode_number("[Muhn Pace] Thrillerbark 07.mp4", 1), 7)
        self.assertEqual(parse_episode_number("[Muhn Pace] Dressrosa 38 v2.mp4", 1), 38)
        self.assertEqual(pick_best_stream({"480": "/a", "720": "/b", "1080": "/c"}, 1080), ("/c", 1080))
        self.assertEqual(pick_best_stream({"480": "/a", "720": "/b"}, 1080), ("/b", 720))
        self.assertEqual(pick_best_stream({"720": "/b"}, 480), ("/b", 720))

    def test_parse_real_onepace_html(self):
        path = Path("/tmp/onepace_watch.html")
        if not path.exists():
            self.skipTest("/tmp/onepace_watch.html not present")
        arcs = parse_onepace_watch_html(path.read_text(encoding="utf-8", errors="replace"))
        self.assertGreaterEqual(len(arcs), 35)
        rd = next(a for a in arcs if a["slug"] == "romance-dawn")
        self.assertEqual(len(rd["onepace_parts"]), 4)
        self.assertTrue(rd["onepace_parts"][0]["has_dub"])
        self.assertIn("1080", rd["onepace_parts"][0]["dub_streams"])
        self.assertTrue(rd["backdrop_url"].startswith("https://onepace.net/"))

    def test_parse_real_gdrive_folders(self):
        root_html = Path("/tmp/muhn_gdrive.html")
        if not root_html.exists():
            self.skipTest("/tmp/muhn_gdrive.html not present")
        items = parse_gdrive_folder_html(root_html.read_text(encoding="utf-8", errors="replace"))
        self.assertEqual(len(items), 15)
        self.assertTrue(all(it["mime"] == "application/vnd.google-apps.folder" for it in items))

        tb_html = Path("/tmp/muhn_thriller.html")
        if tb_html.exists():
            tb = parse_gdrive_folder_html(tb_html.read_text(encoding="utf-8", errors="replace"))
            self.assertEqual(len(tb), 22)
            self.assertEqual(tb[0]["name"], "[Muhn Pace] Thrillerbark 01.mp4")

        wano_html = Path("/tmp/muhn_wano.html")
        if wano_html.exists():
            wano = parse_gdrive_folder_html(wano_html.read_text(encoding="utf-8", errors="replace"))
            self.assertEqual(len(wano), 44)


class TestDatabaseAndAutoMerge(unittest.TestCase):
    def test_progress_skips_and_pins(self):
        with tempfile.TemporaryDirectory() as td:
            db = Database(Path(td) / "test.db")
            db.save_progress("onepace:romance-dawn:01", "romance-dawn", "onepace", 1, "RD 1", 420.5, 1077.0, False)
            prog = db.get_progress("onepace:romance-dawn:01")
            self.assertIsNotNone(prog)
            self.assertAlmostEqual(prog["position_sec"], 420.5, places=1)
            self.assertEqual(prog["completed"], 0)

            db.save_arc_skip_rule("romance-dawn", intro_start=5.0, intro_end=95.0, outro_from_end=85.0)
            rule = db.get_arc_skip_rule("romance-dawn")
            self.assertEqual(rule["intro_start"], 5.0)
            self.assertEqual(rule["intro_end"], 95.0)

            self.assertFalse(db.is_pinned("onepace:romance-dawn:01"))
            db.set_pinned("onepace:romance-dawn:01", True)
            self.assertTrue(db.is_pinned("onepace:romance-dawn:01"))
            db.set_pinned("onepace:romance-dawn:01", False)
            self.assertFalse(db.is_pinned("onepace:romance-dawn:01"))

            db.save_muhn_folder_meta("thriller-bark", "183ic9QgxRVD2d25rIG8wmGx50XW-KVyq", "21_Thriller Bark")
            folders = db.get_all_muhn_folders()
            self.assertIn("thriller-bark", folders)
            self.assertEqual(folders["thriller-bark"]["files"], [])
            db.close()

    def test_auto_mode_merges_onepace_and_muhn(self):
        with tempfile.TemporaryDirectory() as td:
            db = Database(Path(td) / "test.db")
            cat = CatalogService(db)
            arc = {
                "slug": "wano",
                "title": "Wano",
                "description": "Wano arc",
                "backdrop_url": "",
                "onepace_parts": [
                    {
                        "slug": "wano-01", "episode_num": 1, "title": "Wano 01",
                        "description": "", "chapters": "", "episodes": "",
                        "duration_label": "20 min", "duration_sec": 1200.0,
                        "still_url": "", "dub_streams": {"1080": "/go/w1"},
                        "cc_streams": {}, "sub_streams": {"1080": "/go/w1s"},
                        "has_dub": True, "has_sub": True, "is_cc": False, "special": False,
                    },
                    {
                        "slug": "wano-02", "episode_num": 2, "title": "Wano 02",
                        "description": "", "chapters": "", "episodes": "",
                        "duration_label": "20 min", "duration_sec": 1200.0,
                        "still_url": "", "dub_streams": {},
                        "cc_streams": {}, "sub_streams": {"1080": "/go/w2s"},
                        "has_dub": False, "has_sub": True, "is_cc": False, "special": False,
                    },
                ],
            }
            muhn = [
                {"id": "g1", "filename": "[Muhn Pace] Wano 01.mp4", "episode_num": 1, "mime": "video/mp4", "download_url": "https://x/1"},
                {"id": "g2", "filename": "[Muhn Pace] Wano 02.mp4", "episode_num": 2, "mime": "video/mp4", "download_url": "https://x/2"},
            ]
            eps = cat.build_arc_episodes(arc, muhn, source_mode="auto", preferred_res=1080)
            self.assertEqual([e["source"] for e in eps], ["onepace", "muhn"])
            self.assertTrue(all(e["is_dub"] for e in eps))
            db.close()

    def test_verify_gate_detection_and_manual_link(self):
        from unittest.mock import MagicMock

        with tempfile.TemporaryDirectory() as td:
            db = Database(Path(td) / "test.db")
            cat = CatalogService(db)
            ep = {
                "source": "onepace",
                "title": "Water Seven 10",
                "go_href": "/go/water-seven-10?lang=en&type=dub&res=720",
            }
            # Pre-seed stale bad relative redirect in cache and ensure it is purged
            db.save_resolved_link(
                ep["go_href"],
                "direct",
                "",
                "/go/verify?next=%2Fgo%2Fwater-seven-10%3Flang%3Den%26type%3Ddub%26res%3D720",
            )
            fake_resp = MagicMock()
            fake_resp.status_code = 302
            fake_resp.headers = {
                "Location": "/go/verify?next=%2Fgo%2Fwater-seven-10%3Flang%3Den%26type%3Ddub%26res%3D720"
            }
            cat.session.get = MagicMock(return_value=fake_resp)
            with self.assertRaises(VerificationRequiredError) as ctx:
                cat.resolve_stream_source(ep)
            self.assertTrue(ctx.exception.verify_url.startswith("https://onepace.net/go/verify?next="))
            self.assertIsNone(db.get_resolved_link(ep["go_href"]))

            # Validate manual Pixeldrain URL saving
            info_resp = MagicMock()
            info_resp.status_code = 200
            info_resp.json.return_value = {"success": True, "name": "WS10.mp4", "size": 123456}
            cat.session.get = MagicMock(return_value=info_resp)
            res = cat.save_manual_pixeldrain_link(ep, "https://pixeldrain.net/u/AbCdEf12")
            self.assertEqual(res["file_url"], "https://pixeldrain.net/api/file/AbCdEf12")
            self.assertEqual(res["file_size"], 123456)
            with self.assertRaises(ValueError):
                cat.save_manual_pixeldrain_link(ep, "https://example.com/not-pixeldrain")
            db.close()


class TestSparseStreamingEngine(unittest.TestCase):
    def test_intervals_and_mp4_moov_parser(self):
        self.assertEqual(merge_intervals([[3, 3], [0, 1], [2, 2], [5, 6]]), [[0, 3], [5, 6]])
        blob = _make_fake_mp4_with_tail_moov()
        ranges = parse_mp4_moov_range(blob[:65536], len(blob))
        self.assertEqual(ranges, [(len(blob) - 4096, len(blob) - 1)])

    def test_bootstrap_range_seek_resume_and_delete(self):
        blob = _make_fake_mp4_with_tail_moov()
        _RangeMockHandler.blob = blob
        _RangeMockHandler.requested_ranges = []
        mock_srv = ThreadingHTTPServer(("127.0.0.1", 0), _RangeMockHandler)
        mock_port = mock_srv.server_address[1]
        t = threading.Thread(target=mock_srv.serve_forever, daemon=True)
        t.start()

        local_srv = LocalStreamServer()
        try:
            with tempfile.TemporaryDirectory() as td:
                cache_dir = Path(td) / "episodes"
                mgr = DownloadManager(cache_dir=cache_dir, prefetch_workers=1)
                ep = {"episode_key": "test:ep1", "title": "Test Ep 1", "arc_slug": "romance-dawn", "source": "onepace"}
                info = {"provider": "direct", "file_url": f"http://127.0.0.1:{mock_port}/ep.mp4", "file_name": "ep.mp4", "file_size": 0}
                stream = mgr.get_or_create_stream(ep, info)
                stream.bootstrap()
                self.assertTrue(stream.moov_ready)
                self.assertTrue(stream.has_chunk(0))
                self.assertTrue(stream.has_chunk(stream.num_chunks - 1))

                url = local_srv.register(stream)
                # Verify tail moov range request serves exact moov bytes immediately
                tail_start = len(blob) - 4096
                r_tail = requests.get(url, headers={"Range": f"bytes={tail_start}-{len(blob)-1}"}, timeout=10)
                self.assertEqual(r_tail.status_code, 206)
                self.assertEqual(r_tail.content, blob[tail_start:])

                # Verify seeking into middle chunk prioritizes & returns exact bytes
                mid_start = 2 * CHUNK_SIZE + 123
                mid_end = mid_start + 50000
                r_mid = requests.get(url, headers={"Range": f"bytes={mid_start}-{mid_end}"}, timeout=10)
                self.assertEqual(r_mid.status_code, 206)
                self.assertEqual(r_mid.content, blob[mid_start : mid_end + 1])

                # Wait for background download to complete
                deadline = time.monotonic() + 10.0
                while not stream.complete and time.monotonic() < deadline:
                    time.sleep(0.05)
                self.assertTrue(stream.complete)
                self.assertTrue(stream.final_path.exists())
                self.assertEqual(stream.final_path.read_bytes(), blob)

                # Verify auto-delete removes files cleanly
                local_srv.unregister("test:ep1")
                freed = mgr.delete_episode("test:ep1")
                self.assertGreater(freed, 0)
                self.assertFalse(stream.final_path.exists())
                self.assertFalse(stream.state_path.exists())
        finally:
            local_srv.stop()
            mock_srv.shutdown()
            mock_srv.server_close()


class TestSubtitles(unittest.TestCase):
    def test_ass_filtering_and_alpha_reveal(self):
        sample = """[Script Info]
Title: Test

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Warning,Arial,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,1,2,10,10,10,1
Style: Karaoke Main,Arial,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,1,7,10,10,10,1
Style: Narrator-207+,Arial,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,-1,0,0,100,100,0,0,1,1,1,8,10,10,10,1
Style: Main-207+,Arial,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,1,2,10,10,10,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:00:05.00,Warning,,0,0,0,,{\\clip(0,0,0,0)}Hidden warning
Dialogue: 1,0:00:01.00,0:00:02.00,Karaoke Main,,0,0,0,fx,We
Dialogue: 0,0:00:01.50,0:00:03.00,Narrator-207+,,0,0,0,,[NARRATOR]\\NWealth... {\\alpha&HFF&}Fame... Power...
Dialogue: 0,0:00:04.00,0:00:06.00,Main-207+,,0,0,0,,<cough> It's {\\i1}Luffy&Friends{\\i0}!
"""
        cues = parse_ass(sample)
        self.assertEqual(len(cues), 2)
        self.assertTrue(cues[0]["top"])
        self.assertIn("Wealth...", cues[0]["text"])
        self.assertNotIn("Fame", cues[0]["text"])
        self.assertFalse(cues[1]["top"])
        self.assertIn("&lt;cough&gt;", cues[1]["text"])
        self.assertIn("<i>Luffy&amp;Friends</i>", cues[1]["text"])

    def test_ass_preserves_transform_fade_alpha_lines(self):
        sample = """[Script Info]
Title: Fade Test

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Main-207+,Arial,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,1,2,10,10,10,1
Style: Captions,Arial,40,&H00FFFFFF,&H00FFFFFF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,1,1,2,10,10,10,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:11:31.17,0:11:32.82,Main-207+,,0,0,0,,{\\t(1460,2410,0.3,\\alpha&HFF&)}We'll settle this before sunset.
Dialogue: 0,0:11:15.52,0:11:17.20,Captions,,0,0,0,,{\\1a&HFF&\\t(355,400,\\1a&H00&)\\t(1360,1405,\\1a&HFF&)}Chimney
"""
        cues = parse_ass(sample)
        self.assertEqual(len(cues), 2)
        self.assertEqual(cues[0]["text"], "Chimney")
        self.assertEqual(cues[1]["text"], "We'll settle this before sunset.")

    def test_series_progress_counts_prior_episodes_for_mid_anime_switch(self):
        import os

        os.environ["QT_QPA_PLATFORM"] = "offscreen"
        from core.controller import PaceFlixController

        with tempfile.TemporaryDirectory() as td:
            old_d = os.environ.get("XDG_DATA_HOME")
            old_c = os.environ.get("XDG_CACHE_HOME")
            os.environ["XDG_DATA_HOME"] = td
            os.environ["XDG_CACHE_HOME"] = td
            try:
                ctrl = PaceFlixController()
                try:
                    def _mk_arc(slug, title, order, ep_count, dur_sec=1200.0):
                        return {
                            "slug": slug,
                            "title": title,
                            "order": order,
                            "saga": "Test",
                            "special": False,
                            "duration_label": f"{int(ep_count * dur_sec // 60)} min",
                            "onepace_parts": [
                                {
                                    "slug": f"{slug}-{i:02d}",
                                    "episode_num": i,
                                    "title": f"{title} {i:02d}",
                                    "description": "",
                                    "chapters": "",
                                    "episodes": "",
                                    "duration_label": "20 min",
                                    "duration_sec": dur_sec,
                                    "still_url": "",
                                    "dub_streams": {"1080": f"/go/{slug}-{i}"},
                                    "cc_streams": {},
                                    "sub_streams": {},
                                    "has_dub": True,
                                    "has_sub": False,
                                    "is_cc": False,
                                    "special": False,
                                }
                                for i in range(1, ep_count + 1)
                            ],
                        }

                    ctrl._arcs = [
                        _mk_arc("arc-one", "Arc One", 0, 4),
                        _mk_arc("arc-two", "Arc Two", 1, 6),
                    ]
                    # User jumped straight into Arc Two Ep 3 halfway through (600s of 1200s)
                    ctrl.db.save_progress("onepace:arc-two:03", "arc-two", "onepace", 3, "Arc Two 03", 600.0, 1200.0, False)
                    ctrl._rebuild_all_views()
                    sp = ctrl.seriesProgress
                    self.assertTrue(sp["hasProgress"])
                    self.assertEqual(sp["totalEpisodes"], 10)
                    # All 4 eps of Arc One + Ep 1 & 2 of Arc Two = 6 counted before Ep 3
                    self.assertEqual(sp["completedEpisodes"], 6)
                    self.assertEqual(sp["episodesLeft"], 4)
                    self.assertEqual(sp["priorAssumedCount"], 6)
                    self.assertEqual(sp["arcsCompleted"], 1)
                    self.assertEqual(sp["arcsLeft"], 1)
                    # 6.5 * 1200s / (10 * 1200s) = 65.0%
                    self.assertAlmostEqual(sp["percentComplete"], 65.0, places=1)
                finally:
                    ctrl.shutdown()
            finally:
                if old_d is None:
                    os.environ.pop("XDG_DATA_HOME", None)
                else:
                    os.environ["XDG_DATA_HOME"] = old_d
                if old_c is None:
                    os.environ.pop("XDG_CACHE_HOME", None)
                else:
                    os.environ["XDG_CACHE_HOME"] = old_c

    def test_srt_parser(self):
        sample = """1
00:00:01,000 --> 00:00:03,500
<i>Hello</i>
Grand Line!

2
00:00:05,000 --> 00:00:07,000
Second line
"""
        cues = parse_srt_or_vtt(sample)
        self.assertEqual(len(cues), 2)
        self.assertEqual(cues[0]["start"], 1.0)
        self.assertEqual(cues[0]["text"], "<i>Hello</i><br/>Grand Line!")

    def test_real_subtitle_tree_index(self):
        import json

        tree_path = Path("/tmp/sub_tree.json")
        if not tree_path.exists():
            self.skipTest("/tmp/sub_tree.json not present")
        with tree_path.open(encoding="utf-8") as fh:
            data = json.load(fh)
        paths = [t["path"] for t in data["tree"] if t["type"] == "blob"]
        idx = _extract_index_from_paths(paths)
        self.assertIn("romance-dawn:01", idx)
        self.assertIn("en_cc", idx["romance-dawn:01"])
        self.assertIn("en_sub", idx["romance-dawn:01"])
        self.assertIn("thriller-bark:01", idx)
        self.assertIn("en_sub", idx["thriller-bark:01"])
        self.assertIn("alabasta:01", idx)
        self.assertIn("long-ring-long-land:01", idx)
        self.assertIn("egghead:01", idx)
        self.assertIn("en_cc", idx["egghead:01"])


class TestQmlLoad(unittest.TestCase):
    def test_main_qml_loads_without_errors(self):
        os.environ["QT_QPA_PLATFORM"] = "offscreen"
        os.environ["QT_QUICK_CONTROLS_STYLE"] = "Basic"
        from PySide6.QtCore import QUrl
        from PySide6.QtGui import QGuiApplication
        from PySide6.QtQml import QQmlApplicationEngine
        from core.controller import PaceFlixController
        from core.icons import SvgIconProvider

        app = QGuiApplication.instance() or QGuiApplication([])
        warnings: list[str] = []
        engine = QQmlApplicationEngine()
        engine.addImageProvider("icon", SvgIconProvider(ROOT / "qml" / "icons"))
        engine.warnings.connect(lambda errs: warnings.extend(e.toString() for e in errs))

        # Use isolated temp DB/cache via XDG env override? Just verify QML compiles & binds!
        ctrl = PaceFlixController()
        try:
            engine.rootContext().setContextProperty("appController", ctrl)
            engine.load(QUrl.fromLocalFile(str(ROOT / "qml" / "Main.qml")))
            self.assertEqual(warnings, [], f"QML warnings/errors: {warnings}")
            self.assertTrue(len(engine.rootObjects()) > 0, "Main.qml did not instantiate root window")
        finally:
            ctrl.shutdown()
            del engine
            _ = app


if __name__ == "__main__":
    unittest.main(verbosity=2)
