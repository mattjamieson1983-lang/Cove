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
from concurrent.futures import ThreadPoolExecutor
from functools import partial
from http.server import BaseHTTPRequestHandler, HTTPServer, SimpleHTTPRequestHandler
from importlib.metadata import distribution
from importlib.util import find_spec
from pathlib import Path
from unittest.mock import patch
from zipfile import ZIP_DEFLATED, ZipFile

import downloader
import engine
import preview


class Listener:
    def __init__(self):
        self.saved = []
        self.names = []
        self.keys = set()
        self.skipped = []
        self.stop = False
        self.storage_checks = []
        self.storage_error = ""

    def progress(self, done, total):
        pass

    def save(self, paths, key):
        files = [Path(path) for path in json.loads(paths)]
        self.saved.extend(path.read_bytes() for path in files)
        self.names.extend(path.name for path in files)
        self.keys.add(key)

    def shouldSkip(self, key):
        if key in self.keys:
            self.skipped.append(key)
            return True
        return False

    def cancelled(self):
        return self.stop

    def storageIssue(self, staging, output, merge):
        self.storage_checks.append((staging, output, merge))
        return self.storage_error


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


def streamlink_wheel(version="99.0.0", *, dependency="lxml>=5", omit="", extra=""):
    """Build a test update using the installed Streamlink library, without contacting PyPI."""
    dist = distribution("streamlink")
    output = io.BytesIO()
    with ZipFile(output, "w", ZIP_DEFLATED) as wheel:
        for file in dist.files:
            if (file.parts[0] not in ("streamlink", "streamlink_cli") or file.suffix == ".pyc"
                    or str(file) in ("streamlink/_version.py", omit)):
                continue
            wheel.writestr(str(file), file.read_binary())
        if extra:
            wheel.writestr(extra, b"")
        wheel.writestr("streamlink/_version.py", f'__version__ = "{version}"')
        metadata = f"streamlink-{version}.dist-info/"
        wheel.writestr(metadata + "METADATA", f"Name: streamlink\nVersion: {version}\nRequires-Dist: {dependency}\n")
        wheel.writestr(metadata + "WHEEL", "Root-Is-Purelib: true\nTag: py3-none-any\n")
        wheel.writestr(metadata + "RECORD", dist.read_text("RECORD"))
    return output.getvalue()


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
        subprocess.run([
            "ffmpeg", "-v", "error", "-i", "stream.mpd", "-map", "0:v", "-map", "0:a",
            "-c", "copy", "combined.mp4",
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
                result = downloader.download(str(self.root), str(self.folder),
                    f"http://127.0.0.1:{server.server_port}/combined.mp4", "VIDEOS", 1, self.listener,
                    "VIDEO", shutil.which("ffmpeg"), json.dumps({"quality": "AUDIO"}))
                self.assertEqual("", result)
                streams = subprocess.run([
                    "ffprobe", "-v", "error", "-show_entries", "stream=codec_type",
                    "-of", "json", "pipe:0",
                ], input=self.listener.saved[-1], capture_output=True, check=True, timeout=20)
                self.assertEqual(["audio"], [s["codec_type"] for s in json.loads(streams.stdout)["streams"]])
            finally:
                server.shutdown()
                thread.join()

    def test_subscription_revisions_ignore_volatile_fields(self):
        item = {"width": 700, "height": 400, "description": "private notes", "view_count": 4,
                "url": "https://example.org/signed?token=secret"}
        before = preview._revision(item)
        self.assertNotIn("private", before)
        self.assertNotIn("secret", before)
        self.assertEqual(before, preview._revision(dict(item, view_count=90, url="https://example.org/new")))
        self.assertNotEqual(before, preview._revision(dict(item, width=900)))
        self.assertNotEqual(before, preview._revision(dict(item, description="edited")))
        self.assertEqual("", preview._revision({"url": "https://example.org/new"}))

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

    def test_gallery_preview_selection_archive_and_cbz(self):
        from gallery_dl.extractor.common import Extractor, Message

        pkg = engine.current(self.root)
        with HTTPServer(("127.0.0.1", 0), LocalImage) as server:
            class LocalAlbum(Extractor):
                category = "local"
                filename_fmt = "{filename}.{extension}"
                archive_fmt = "{id}"

                def items(self):
                    yield Message.Directory, "", {"title": "Test album"}
                    for n in range(1, 4):
                        link = f"http://127.0.0.1:{server.server_port}/{n}.png"
                        yield Message.Url, link, {"filename": f"page-{n}", "id": n, "extension": "png"}

            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            url = "https://example.org/test-album"
            try:
                with patch.object(pkg.extractor, "find", side_effect=lambda _: LocalAlbum(re.match(".*", url))):
                    info = json.loads(preview.inspect(str(self.root), url, "AUTO", "IMAGES", self.listener, ""))
                    self.assertEqual("Test album", info["title"])
                    self.assertEqual(["page-1", "page-2", "page-3"], [item["title"] for item in info["entries"]])
                    self.assertEqual([], self.listener.names)
                    options = {"selected": [info["entries"][1]["key"]]}
                    self.assertEqual("", downloader.download(str(self.root), str(self.folder), url,
                        "IMAGES", 0, self.listener, settings=json.dumps(options)))
                    self.assertEqual(["page-2.png"], self.listener.names)
                    self.assertEqual("", self.run_job(url, "IMAGES"))
                    self.assertEqual(["page-2.png", "page-1.png", "page-3.png"], self.listener.names)
                    self.assertEqual("", self.run_job(url, "IMAGES"))
                    self.assertEqual(3, len(self.listener.names))

                    options = {"cbz": True, "selected": [info["entries"][0]["key"], info["entries"][2]["key"]]}
                    for _ in range(2):
                        self.assertEqual("", downloader.download(str(self.root), str(self.folder), url,
                            "ALL", 0, self.listener, settings=json.dumps(options)))
                    self.assertEqual(4, len(self.listener.names))
                    self.assertTrue(self.listener.names[-1].endswith(".cbz"))
                    with ZipFile(io.BytesIO(self.listener.saved[-1])) as comic:
                        self.assertEqual(["000001.png", "000002.png"], comic.namelist())
                        self.assertEqual(LocalImage.data, comic.read("000002.png"))
            finally:
                server.shutdown()
                worker.join()

    def test_video_preview_playlist_quality_audio_and_subtitles(self):
        import yt_dlp
        from yt_dlp.extractor.common import InfoExtractor

        fixture = self.folder / "fixture"
        fixture.mkdir()
        (fixture / "sd.mp4").write_bytes(b"synthetic SD video")
        (fixture / "hd.mp4").write_bytes(b"synthetic HD video")
        (fixture / "audio.m4a").write_bytes(b"synthetic audio")
        (fixture / "en.vtt").write_text("WEBVTT\n\n00:00.000 --> 00:01.000\nTest caption\n")
        with HTTPServer(("127.0.0.1", 0), partial(LocalVideo, directory=fixture)) as server:
            base = f"http://127.0.0.1:{server.server_port}"
            root = "https://fixture.invalid/"

            class LocalIE(InfoExtractor):
                _VALID_URL = r"https://fixture\.invalid/(?P<id>playlist|a|b)"

                def _real_extract(self, url):
                    identifier = self._match_id(url)
                    if identifier == "playlist":
                        return self.playlist_result([
                            self.url_result(root + item, self.ie_key(), item, "Clip " + item)
                            for item in ("a", "b")
                        ], identifier, "Test playlist")
                    return {
                        "id": identifier, "title": "Clip " + identifier, "duration": 1,
                        "formats": [
                            {"url": base + "/sd.mp4", "format_id": "sd", "height": 360, "ext": "mp4",
                             "vcodec": "h264", "acodec": "aac", "filesize": 18},
                            {"url": base + "/hd.mp4", "format_id": "hd", "height": 1440, "ext": "mp4",
                             "vcodec": "h264", "acodec": "aac"},
                            {"url": base + "/audio.m4a", "format_id": "audio", "ext": "m4a",
                             "vcodec": "none", "acodec": "aac"},
                        ],
                        "subtitles": {"en": [{"url": base + "/en.vtt", "ext": "vtt"}]},
                    }

            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            original = yt_dlp.YoutubeDL

            def local_downloader(options):
                instance = original(options, auto_init=False)
                instance.add_info_extractor(LocalIE())
                return instance

            def save(link, **options):
                return downloader.download(str(self.root), str(self.folder), root + link,
                    "VIDEOS", 0, self.listener, "VIDEO", settings=json.dumps(options))

            try:
                with patch.object(yt_dlp, "YoutubeDL", side_effect=local_downloader):
                    info = json.loads(preview.inspect(str(self.root), root + "playlist", "VIDEO",
                                                     "ALL", self.listener, ""))
                    self.assertEqual("playlist", info["kind"], info)
                    self.assertEqual(["Clip a", "Clip b"], [entry["title"] for entry in info["entries"]])
                    selected = [info["entries"][1]["key"]]
                    self.assertEqual("", save("playlist", quality="SD", subtitles="en", selected=selected))
                    self.assertEqual(2, len(self.listener.names))
                    self.assertTrue(all("Clip_b" in name for name in self.listener.names), self.listener.names)
                    self.assertEqual(b"synthetic SD video", self.listener.saved[0])
                    self.assertIn(b"Test caption", self.listener.saved[1])
                    self.assertEqual("", save("playlist", quality="SD", subtitles="en", selected=selected))
                    self.assertEqual(2, len(self.listener.names))
                    self.assertEqual("", save("b", quality="AUDIO"))
                    self.assertEqual(b"synthetic audio", self.listener.saved[-1])
                    video = json.loads(preview.inspect(str(self.root), root + "b", "VIDEO",
                                                       "ALL", self.listener, ""))
                    choices = {item["id"]: item for item in video["formats"]}
                    self.assertEqual({"sd", "hd", "audio"}, choices.keys())
                    self.assertEqual("AUDIO", choices["audio"]["kind"])
                    self.assertEqual(18, choices["sd"]["size"])
                    self.assertEqual("", save("b", quality="SD", stream={"id": "hd", "kind": "MUXED"}))
                    self.assertEqual(b"synthetic HD video", self.listener.saved[-1])
                    self.listener.storage_error = "Free up storage before downloading."
                    self.assertEqual(self.listener.storage_error, save("a", quality="SD"))
                    self.assertIn((18, 18, 0), self.listener.storage_checks)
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

    @unittest.skipUnless(find_spec("streamlink"), "Streamlink needed")
    def test_streamlink_update_preflight_activation_and_rollback(self):
        root = self.folder / engine.STREAMLINK
        project = engine.STREAMLINK
        gallery = engine.current(self.root)
        video = engine.current(self.folder / engine.VIDEO, engine.VIDEO)
        bundled = engine.current(root, project).__version__
        data = streamlink_wheel()
        digest = hashlib.sha256(data).hexdigest()
        self.addCleanup(engine.manage, root, "reset", project=project)
        with patch.object(engine, "_release", return_value=("99.0.0", "test URL", digest)), \
                patch.object(engine, "_fetch", return_value=data):
            offer = json.loads(engine.manage(root, "check", project=project))
            self.assertEqual(offer["bundled"], bundled)
            self.assertEqual(offer["available"], "99.0.0")
            self.assertFalse(root.exists())
            engine.manage(root, "install", offer["available"], project)

        # Simulate startup with the installed wheel still selected on disk.
        engine._load(bundled, None, project)
        with engine.streamlink_session(self.root):
            import streamlink
            import streamlink_bridge
            self.assertEqual("99.0.0", streamlink.__version__)
            self.assertTrue(streamlink.__file__.startswith(str(root / (digest + ".whl")) + "/"))
            with streamlink_bridge._session("", 0) as session:
                self.assertIn("dash", session.plugins.get_names())
                self.assertIn("hls", session.plugins.get_names())
                self.assertNotIn("file://", session.http.adapters)
            self.assertIs(gallery, engine.current(self.root))
            self.assertIs(video, engine.current(self.folder / engine.VIDEO, engine.VIDEO))
        # Missing plugins must never displace a working update.
        invalid = streamlink_wheel("99.0.1", omit="streamlink/plugins/dash.py")
        with self.assertRaisesRegex(ValueError, "incompatible"):
            engine._commit(root, "99.0.1", invalid, hashlib.sha256(invalid).hexdigest(), project)
        self.assertEqual(engine.current(root, project).__version__, "99.0.0")
        self.assertEqual([root / (digest + ".whl")], list(root.glob("*.whl")))

        rolled_back = json.loads(engine.manage(root, "reset", project=project))
        self.assertEqual(rolled_back["version"], bundled)
        self.assertEqual(engine.current(root, project).__version__, bundled)
        self.assertFalse(engine.has_update(root, project))
        self.assertFalse(list(root.glob("*.whl")))

    @unittest.skipUnless(find_spec("streamlink"), "Streamlink needed")
    def test_streamlink_cannot_replace_apk_dependencies(self):
        root = self.folder / engine.STREAMLINK
        for case in (dict(dependency="lxml>=99"), dict(extra="streamlink/libxml2.so"),
                     dict(extra="streamlink_cli/../lxml/__init__.py"), dict(extra="lxml/__init__.py")):
            with self.subTest(case=case):
                data = streamlink_wheel(**case)
                with self.assertRaises(ValueError):
                    engine._commit(root, "99.0.0", data, hashlib.sha256(data).hexdigest(), engine.STREAMLINK)
                self.assertFalse(engine.has_update(root, engine.STREAMLINK))
                self.assertFalse(list(root.glob("*.whl")))

    @unittest.skipUnless(find_spec("streamlink"), "Streamlink needed")
    def test_streamlink_previews_can_overlap_recording_and_reset_waits(self):
        root = self.folder / engine.STREAMLINK
        waiting = threading.Event()

        def reset():
            waiting.set()
            return engine.manage(root, "reset", project=engine.STREAMLINK)

        def preview_session():
            with engine.streamlink_session(self.root):
                return engine.current(root, engine.STREAMLINK).__version__

        with ThreadPoolExecutor(max_workers=2) as pool:
            with engine.streamlink_session(self.root):
                reset_job = pool.submit(reset)
                self.assertTrue(waiting.wait(3))
                self.assertEqual(engine._bundled(engine.STREAMLINK), pool.submit(preview_session).result(timeout=5))
                self.assertFalse(reset_job.done())
            self.assertIn("restored", json.loads(reset_job.result(timeout=5))["note"])

    @unittest.skipUnless(find_spec("streamlink"), "Streamlink needed")
    def test_streamlink_corrupt_wheel_restores_bundled_engine(self):
        project = engine.STREAMLINK
        root = self.folder / project
        data = streamlink_wheel()
        digest = hashlib.sha256(data).hexdigest()
        self.addCleanup(engine.manage, root, "reset", project=project)
        engine._commit(root, "99.0.0", data, digest, project)
        (root / (digest + ".whl")).write_bytes(b"interrupted")
        with self.assertRaisesRegex(ValueError, "Bundled engine restored"):
            with engine.streamlink_session(self.root):
                self.fail("An invalid wheel was activated")
        self.assertFalse(engine.has_update(root, project))
        self.assertFalse(list(root.glob("*.whl")))
        self.assertEqual(engine.current(root, project).__version__, engine._bundled(project))
