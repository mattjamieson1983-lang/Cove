import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
import unittest
from functools import partial
from http.server import BaseHTTPRequestHandler, HTTPServer, SimpleHTTPRequestHandler
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

import downloader
import engine


class Listener:
    def __init__(self):
        self.saved = []
        self.stop = False

    def progress(self, done, total):
        pass

    def save(self, path):
        self.saved.append(Path(path).read_bytes())

    def cancelled(self):
        return self.stop


class LocalImage(BaseHTTPRequestHandler):
    data = b"\x89PNG\r\n\x1a\n" + bytes(4096)

    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(self.data)))
        self.end_headers()
        self.wfile.write(self.data)

    def log_message(self, *args):
        pass


class LocalVideo(SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


class EngineTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.root = self.folder / "modules"
        self.listener = Listener()

    def run_job(self, url, media="ALL", limit=0):
        return downloader.download(str(self.root), str(self.folder), url, media, limit, self.listener)

    def test_validation(self):
        self.assertIn("HTTP", self.run_job("file:///etc/profile"))
        self.assertIn("Unsupported", self.run_job("https://example.org/unknown/"))

    def test_auto_does_not_fallback_when_gallery_extractor_fails(self):
        with patch.object(downloader, "_video_download") as video:
            issue = downloader.download(str(self.root), str(self.folder),
                                        "http://127.0.0.1:1/test.png", "ALL", 1,
                                        self.listener, "AUTO")
            self.assertTrue(issue)
            video.assert_not_called()

    @unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "Host FFmpeg needed")
    def test_auto_downloads_and_merges_dash(self):
        fixture = self.folder / "fixture"
        fixture.mkdir()
        subprocess.run([
            "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "color=s=128x96:d=1:r=12",
            "-f", "lavfi", "-i", "anullsrc", "-t", "1", "-c:v", "mpeg4",
            "-c:a", "aac", "-f", "dash", "stream.mpd",
        ], cwd=fixture, check=True, timeout=20)
        with HTTPServer(("127.0.0.1", 0), partial(LocalVideo, directory=fixture)) as server:
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                url = f"http://127.0.0.1:{server.server_port}/stream.mpd"
                result = downloader.download(str(self.root), str(self.folder), url, "VIDEOS", 1,
                                             self.listener, "AUTO", shutil.which("ffmpeg"))
                self.assertEqual("", result)
                self.assertEqual(1, len(self.listener.saved))
                streams = subprocess.run([
                    "ffprobe", "-v", "error", "-show_entries", "stream=codec_type",
                    "-of", "json", "pipe:0",
                ], input=self.listener.saved[0], capture_output=True, check=True, timeout=20)
                self.assertEqual({"audio", "video"},
                                 {s["codec_type"] for s in json.loads(streams.stdout)["streams"]})
                self.assertEqual([], list(self.folder.glob("*.mp4")))
            finally:
                server.shutdown()
                thread.join()

    def test_real_directlink_filter_cancel_and_limit(self):
        with HTTPServer(("127.0.0.1", 0), LocalImage) as server:
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                url = f"http://127.0.0.1:{server.server_port}/test.png"
                self.assertIn("No matching", self.run_job(url, "VIDEOS"))
                self.listener.stop = True
                self.assertEqual("", self.run_job(url))
                self.assertFalse(self.listener.saved)
                self.listener.stop = False
                self.assertEqual("", self.run_job(url, "IMAGES", 1))
                self.assertEqual([LocalImage.data], self.listener.saved)
                self.assertEqual([], list(self.folder.glob("*.png")))
            finally:
                server.shutdown()
                thread.join()

    def test_gallery_limit_counts_matching_files(self):
        from gallery_dl.extractor.common import Extractor, Message
        pkg = engine.current(self.root)
        with HTTPServer(("127.0.0.1", 0), LocalImage) as server:
            class LocalAlbum(Extractor):
                category = "local"
                filename_fmt = "{filename}.{extension}"

                def items(self):
                    yield Message.Directory, "", {}
                    for n, ext in enumerate(("mp4", "png", "png", "png")):
                        link = f"http://127.0.0.1:{server.server_port}/{n}.{ext}"
                        yield Message.Url, link, {"filename": str(n), "extension": ext}

            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                url = "https://example.org/test-album"
                album = LocalAlbum(re.match(".*", url))
                with patch.object(pkg.extractor, "find", return_value=album):
                    self.assertEqual("", self.run_job(url, "IMAGES", 2))
                self.assertEqual([LocalImage.data] * 2, self.listener.saved)
            finally:
                server.shutdown()
                worker.join()

    @unittest.skipUnless(os.getenv("COVE_TEST_PYPI"), "Optional online update test")
    def test_live_update_and_rollback(self):
        info = json.loads(engine.manage(self.root, "check"))
        self.assertTrue(info["available"], "Run with an older bundled gallery-dl release")
        try:
            new = json.loads(engine.manage(self.root, "install", info["available"]))
            self.assertEqual(new["version"], info["available"])
            active = engine.current(self.root)
            self.assertEqual(active.__version__, info["available"])
            self.assertIn(".whl/", active.__file__)
            self.test_real_directlink_filter_cancel_and_limit()
        finally:
            engine.manage(self.root, "reset")
        self.assertEqual(engine.current(self.root).__version__, info["bundled"])

    def test_digest_is_checked_before_install(self):
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            engine._commit(self.root, "99", b"bad data", "0" * 64)
        self.assertFalse(self.root.exists())

    def test_incompatible_wheel_keeps_previous_engine(self):
        buff = io.BytesIO()
        with ZipFile(buff, "w") as z:
            z.writestr("gallery_dl/__init__.py", "__version__ = '99'")
        data = buff.getvalue()
        with self.assertRaises(AttributeError):
            engine._commit(self.root, "99", data, hashlib.sha256(data).hexdigest())
        self.assertEqual(engine.current(self.root).__version__, engine.BUNDLED)
        self.assertFalse((self.root / "active.json").exists())

    def test_corrupt_update_is_removed(self):
        self.root.mkdir()
        (self.root / "active.json").write_text('{"version":"99","sha256":"bad"}')
        status = json.loads(engine.manage(self.root, "status"))
        self.assertEqual(status["version"], engine.BUNDLED)
        self.assertIn("verification failed", status["note"])
        self.assertFalse((self.root / "active.json").exists())

    def test_yt_dlp_update_and_rollback_do_not_switch_gallery_dl(self):
        original = engine.current(self.root)
        video_root = self.folder / engine.VIDEO
        wheel = io.BytesIO()
        with ZipFile(wheel, "w") as bundle:
            bundle.writestr("yt_dlp/__init__.py",
                            "class YoutubeDL:\n    def extract_info(self): pass\n")
            bundle.writestr("yt_dlp/version.py", "__version__ = '2099.1.1'")
        data = wheel.getvalue()
        digest = hashlib.sha256(data).hexdigest()
        with patch.object(engine, "_release", return_value=("2099.1.1", "test URL", digest)), \
                patch.object(engine, "_fetch", return_value=data):
            offer = json.loads(engine.manage(video_root, "check", project=engine.VIDEO))
            self.assertEqual("2099.1.1", offer["available"])
            try:
                engine.manage(video_root, "install", offer["available"], engine.VIDEO)
                upgraded = engine.current(video_root, engine.VIDEO)
                self.assertIn(".whl/", upgraded.__file__)
                self.assertIs(original, engine.current(self.root))
            finally:
                rolled_back = json.loads(engine.manage(video_root, "reset", project=engine.VIDEO))
            self.assertEqual(offer["bundled"], rolled_back["version"])
            self.assertFalse(engine.has_update(video_root, engine.VIDEO))
            self.assertIs(original, engine.current(self.root))

    def test_untrusted_origin_is_rejected(self):
        payload = {"info": {"version": "99"}, "urls": [{
            "filename": "gallery_dl-99-py3-none-any.whl", "packagetype": "bdist_wheel",
            "url": "https://example.com/gallery_dl-99-py3-none-any.whl",
            "digests": {"sha256": "0" * 64}}]}
        with patch.object(engine, "_fetch", return_value=json.dumps(payload)):
            with self.assertRaisesRegex(ValueError, "incompatible"):
                engine.manage(self.root, "check")
