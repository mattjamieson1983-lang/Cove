"""Exercise the real Streamlink API with synthetic streams served on loopback."""
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from importlib.util import find_spec
import json
import os
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread, enumerate as active_threads
import unittest
from unittest.mock import patch

import streamlink_bridge


class Cancelled(BaseException):
    pass


class Listener:
    def __init__(self, folder):
        self.target = self
        self.folder = folder
        self.media = "ALL"
        self.settings = {}
        self.saved = 0
        self.stop_on_data = False
        self.cancel_on_data = False
        self.stop_on_start = False
        self.cancel_on_start = False
        self.started = False
        self.bytes = 0
        self.files = []
        self.keys = set()

    def cancelled(self):
        return (self.cancel_on_data and self.bytes > 0) or (self.cancel_on_start and self.started)

    def stopRequested(self):
        return (self.stop_on_data and self.bytes > 0) or (self.stop_on_start and self.started)

    def poll(self):
        if self.cancelled():
            raise Cancelled()

    def start(self, path):
        self.started = True
        self.bytes = 0

    def progress(self, total, received, speed):
        self.bytes = received

    def ensure_space(self, incoming, published, merge=0):
        pass

    def already_saved(self, key):
        return key in self.keys

    def success(self, path, key):
        self.files.append((path.name, path.read_bytes()))
        self.keys.add(key)
        self.saved += 1


class FixtureHandler(SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


@unittest.skipUnless(find_spec("streamlink") and shutil.which("ffmpeg") and shutil.which("ffprobe"),
                     "Streamlink and host FFmpeg tools are needed")
class StreamlinkBridgeTests(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        folder = self.root / "saved"
        folder.mkdir()
        self.listener = Listener(folder)
        self.ffmpeg = shutil.which("ffmpeg")
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), partial(FixtureHandler, directory=self.root))
        self.addCleanup(self.server.server_close)
        worker = Thread(target=self.server.serve_forever, daemon=True)
        worker.start()
        self.addCleanup(worker.join)
        self.addCleanup(self.server.shutdown)
        self.base = f"http://127.0.0.1:{self.server.server_port}/"

    def build(self, *arguments):
        subprocess.run([self.ffmpeg, "-v", "error", *arguments], cwd=self.root, check=True, timeout=30)

    def probe(self, data):
        result = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_type,width",
                                 "-of", "json", "pipe:0"], input=data, capture_output=True, check=True, timeout=10)
        return [{key: stream[key] for key in ("codec_type", "width") if key in stream}
                for stream in json.loads(result.stdout)["streams"]]

    def make_hls(self, name, width, height, color):
        clip = f"{name}.ts"
        self.build("-f", "lavfi", "-i", f"color={color}:s={width}x{height}:d=1:r=10", "-c:v", "mpeg2video",
                   "-f", "mpegts", clip)
        body = f"#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:1,\n{clip}\n"
        (self.root / f"{name}.m3u8").write_text(body + "#EXT-X-ENDLIST\n")
        return body

    def download(self, filename, **settings):
        self.listener.settings = settings
        return streamlink_bridge.download(self.base + filename, self.listener, self.ffmpeg)

    def test_hls_preview_quality_and_skip_existing(self):
        self.make_hls("low", 128, 96, "red")
        self.make_hls("high", 256, 192, "blue")
        (self.root / "master.m3u8").write_text(
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=90000,RESOLUTION=128x96\nlow.m3u8\n"
            "#EXT-X-STREAM-INF:BANDWIDTH=180000,RESOLUTION=256x192\nhigh.m3u8\n")
        result = streamlink_bridge.inspect(self.base + "master.m3u8", self.listener, self.ffmpeg)
        self.assertEqual(["192p", "96p"], [entry["id"] for entry in result["formats"]])
        self.assertFalse(result["live"])
        self.assertEqual(1, result["duration"])
        self.assertEqual("", self.download("master.m3u8", stream={"id": "96p", "kind": "MUXED"}))
        filename, data = self.listener.files[0]
        self.assertEqual("master.ts", filename)
        self.assertEqual([{"codec_type": "video", "width": 128}], self.probe(data))
        self.assertEqual("", self.download("master.m3u8", stream={"id": "96p", "kind": "MUXED"}))
        self.assertEqual(1, self.listener.saved)
        self.assertEqual([], list(self.listener.folder.iterdir()))

    def test_dash_muxes_video_and_audio_and_can_save_audio_only(self):
        self.build("-f", "lavfi", "-i", "color=s=128x96:d=1:r=12", "-f", "lavfi", "-i", "anullsrc",
                   "-t", "1", "-c:v", "mpeg4", "-c:a", "aac", "-f", "dash", "stream.mpd")
        self.assertEqual("", self.download("stream.mpd"))
        filename, data = self.listener.files[0]
        self.assertEqual("stream.mkv", filename)
        self.assertEqual({"audio", "video"}, {entry["codec_type"] for entry in self.probe(data)})
        self.assertEqual("", self.download("stream.mpd", quality="AUDIO"))
        filename, data = self.listener.files[1]
        self.assertEqual("stream.mka", filename)
        self.assertEqual([{"codec_type": "audio"}], self.probe(data))

    @unittest.skipUnless(os.name == "posix", "Cove uses POSIX named pipes")
    def test_immediate_dash_stop_and_cancel_closes_mux_fifos(self):
        self.build("-f", "lavfi", "-i", "color=s=128x96:d=1:r=12", "-f", "lavfi", "-i", "anullsrc",
                   "-t", "1", "-c:v", "mpeg4", "-c:a", "aac", "-f", "dash", "mux.mpd")
        pipes = self.root / "pipes"
        pipes.mkdir()
        with patch("tempfile.tempdir", str(pipes)):
            self.listener.stop_on_start = True
            self.assertEqual("Recording stopped before media arrived.", self.download("mux.mpd", recording=True))
            self.listener.started = self.listener.stop_on_start = False
            self.listener.cancel_on_start = True
            with self.assertRaises(Cancelled):
                self.download("mux.mpd", recording=True)
        self.assertEqual([], list(pipes.iterdir()))
        self.assertEqual([], self.listener.files)
        self.assertEqual([], list(self.listener.folder.iterdir()))
        self.assertFalse(any(thread.name == "Cove Streamlink mux writer" for thread in active_threads()))

    @unittest.skipUnless(os.name == "posix", "Cove uses POSIX named pipes")
    def test_mux_start_failure_removes_fifos(self):
        self.build("-f", "lavfi", "-i", "color=s=128x96:d=1:r=12", "-f", "lavfi", "-i", "anullsrc",
                   "-t", "1", "-c:v", "mpeg4", "-c:a", "aac", "-f", "dash", "mux.mpd")
        pipes = self.root / "pipes"
        pipes.mkdir()
        broken_ffmpeg = self.root / "failed-ffmpeg"
        broken_ffmpeg.write_text("#!/nonexistent-ffmpeg-interpreter\n")
        broken_ffmpeg.chmod(0o755)
        self.ffmpeg = str(broken_ffmpeg)
        with patch("tempfile.tempdir", str(pipes)):
            self.assertIn("couldn’t start FFmpeg", self.download("mux.mpd"))
        self.assertEqual([], list(pipes.iterdir()))
        self.assertEqual([], self.listener.files)

    def test_live_requires_record_mode_and_stop_saves_distinct_captures(self):
        live = self.make_hls("segment", 128, 96, "white")
        (self.root / "live.m3u8").write_text(live)
        result = streamlink_bridge.inspect(self.base + "live.m3u8", self.listener, self.ffmpeg)
        self.assertTrue(result["live"])
        self.assertIn("Record live stream", self.download("live.m3u8"))
        self.listener.stop_on_data = True
        for _ in range(2):
            self.listener.bytes = 0
            self.assertEqual("", self.download("live.m3u8", recording=True))
        self.assertEqual(2, len(self.listener.keys))
        for filename, data in self.listener.files:
            self.assertTrue(filename.startswith("live ["))
            self.assertEqual("video", self.probe(data)[0]["codec_type"])

    def test_live_recording_stops_at_duration(self):
        live = self.make_hls("segment", 128, 96, "white")
        (self.root / "live.m3u8").write_text(live)
        self.assertEqual("", self.download("live.m3u8", recording=True, recordSeconds=1))
        self.assertEqual("video", self.probe(self.listener.files[0][1])[0]["codec_type"])

    def test_cancellation_discards_staged_media(self):
        self.make_hls("clip", 128, 96, "black")
        self.listener.cancel_on_data = True
        with self.assertRaises(Cancelled):
            self.download("clip.m3u8")
        self.assertEqual([], self.listener.files)
        self.assertEqual([], list(self.listener.folder.iterdir()))


if __name__ == "__main__":
    unittest.main()
