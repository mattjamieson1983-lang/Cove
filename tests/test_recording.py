"""Use real media, local files and controlled readers for recording failure tests."""
from importlib.util import find_spec
from io import BytesIO
import json
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import downloader
import recording
import streamlink_bridge


class Target:
    def __init__(self):
        self.keys = set()
        self.files = []
        self.details = []
        self.cancel = False
        self.discard = False
        self.stop = False
        self.fail_publish = False

    def cancelled(self):
        return self.cancel or self.discard

    def stopRequested(self):
        return self.stop

    def discardRequested(self):
        return self.discard

    def metadata(self, body):
        self.details.append(json.loads(body))

    def progress(self, done, total):
        pass

    def shouldSkip(self, key):
        return key in self.keys

    def storageIssue(self, *args):
        return ""

    def save(self, paths, key):
        if self.fail_publish:
            raise OSError("No space")
        self.keys.add(key)
        for path in map(Path, json.loads(paths)):
            self.files.append((path.name, path.read_bytes()))


class FakeStream:
    url = "https://example.org/clip.ts"
    shortname = staticmethod(lambda: "hls")


class Dropped(BytesIO):
    def read(self, length):
        data = super().read(length)
        if not data:
            raise OSError("connection dropped")
        return data


@unittest.skipUnless(find_spec("streamlink") and shutil.which("ffmpeg") and shutil.which("ffprobe"),
                     "Streamlink and host FFmpeg tools are needed")
class RecordingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        ffmpeg = shutil.which("ffmpeg")
        cls.sample = subprocess.run(
            [ffmpeg, "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=160x96:rate=10", "-f", "lavfi",
             "-i", "anullsrc", "-t", "6", "-c:v", "libx264", "-preset", "ultrafast", "-g", "10",
             "-sc_threshold", "0", "-threads", "1", "-c:a", "aac", "-f", "mpegts", "pipe:1"],
            stdout=subprocess.PIPE, check=True, timeout=20).stdout

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.staged = self.root / "transfer"
        self.staged.mkdir()
        self.partials = self.root / "persist"
        self.pending = self.partials / "recording"
        self.target = Target()
        self.ffmpeg = shutil.which("ffmpeg")
        self.url = "https://example.org/clip.m3u8?secret=private"
        self.stream = FakeStream()
        self.resolve = ({"best": self.stream, "source": self.stream}, {"title": "Recording"}, "hls")

    def capture(self, *readers, limit=0, **settings):
        with patch.object(streamlink_bridge, "_resolve", return_value=self.resolve), \
                patch.object(streamlink_bridge, "_open_stream", side_effect=readers) as opened, \
                patch.object(streamlink_bridge, "RECONNECT_DELAYS", (0, 0, 0)):
            result = downloader.download(self.root / "gallery-dl", self.staged, self.url, "ALL", limit,
                                         self.target, "STREAMLINK", self.ffmpeg,
                                         json.dumps(dict(recording=True, **settings)), str(self.partials))
        self.assertEqual([], list(self.staged.iterdir()))
        self.assertEqual(len(readers), opened.call_count)
        return result

    def probe(self, data):
        result = subprocess.run(["ffprobe", "-v", "error", "-count_packets", "-show_entries",
                                 "stream=codec_name,nb_read_packets", "-of", "json", "pipe:0"], input=data,
                                capture_output=True, check=True, timeout=10)
        return {item["codec_name"]: int(item["nb_read_packets"])
                for item in json.loads(result.stdout)["streams"]}

    def test_preserves_leading_audio_when_tables_straddle_reads(self):
        def packet(pid, payload=b""):
            return (bytes([0x47, 0x40 | (pid >> 8), pid & 255, 0x10]) + payload).ljust(188, b"\0")
        pat = packet(0)
        tables = pat + packet(0x1000)
        prefix = tables + packet(257)
        keyframe = bytes([0x47, 0x41, 0, 0x30, 1, 0x40]) + bytes.fromhex(
            "000001e000008080052100010001")
        keyframe = keyframe.ljust(188, b"\0")
        data = prefix + tables + keyframe + packet(256)
        for width in (101, 188, 8192):
            split = recording._TransportSplitter(2, False)
            result = []
            for i in range(0, len(data), width):
                result.extend(split.feed(data[i:i+width]))
            result.extend(split.feed(b"", final=True))
            self.assertEqual(data, b"".join(result))

    def test_keyframe_parts_are_playable_and_keep_all_packets(self):
        self.assertEqual("", self.capture(BytesIO(self.sample), segmentSeconds=2))
        self.assertEqual(3, len(self.target.files))
        self.assertEqual(3, len(self.target.keys))
        self.assertEqual("Streamlink", self.target.details[0]["engine"])
        totals = {"aac": 0, "h264": 0}
        for index, (name, data) in enumerate(self.target.files, 1):
            self.assertTrue(name.endswith(f" - {index:04d}.ts"))
            self.assertEqual(0, len(data) % 188)
            counts = self.probe(data)
            self.assertEqual(20, counts["h264"])
            for codec, count in counts.items():
                totals[codec] += count
            subprocess.run([self.ffmpeg, "-v", "error", "-xerror", "-i", "pipe:0", "-f", "null", "-"],
                           input=data, check=True, timeout=10)
        self.assertEqual(self.probe(self.sample), totals)
        self.assertFalse(self.pending.exists())

    def test_audio_only_and_maximum_part_count(self):
        self.assertEqual("", self.capture(BytesIO(self.sample), segmentSeconds=2, quality="AUDIO", limit=2))
        self.assertEqual(2, len(self.target.files))
        for name, data in self.target.files:
            self.assertTrue(name.endswith(".mka"))
            self.assertEqual({"aac"}, set(self.probe(data)))
        self.assertFalse(self.pending.exists())

    def test_crash_retry_recovers_local_media_without_network(self):
        def interrupt(done, total):
            if done:
                self.target.cancel = True  # Android stopped the worker, user did not discard.
        self.target.progress = interrupt
        self.assertEqual("", self.capture(BytesIO(self.sample)))
        self.assertFalse(self.target.files)
        self.assertTrue((self.pending / "active.part").is_file())
        self.assertNotIn("private", (self.pending / "part.json").read_text())
        self.target.cancel = False
        with patch.object(streamlink_bridge, "_resolve", side_effect=AssertionError("Unexpected network")):
            out = downloader._Output(self.target, self.staged, 0, "ALL", {"recording": True}, self.partials, "", "")
            self.assertEqual("", streamlink_bridge.download(self.url, out, self.ffmpeg))
        self.assertFalse(self.pending.exists())
        self.assertEqual(1, len(self.target.files))
        name, data = self.target.files[0]
        self.assertTrue(name.endswith("(recovered).mkv"))
        self.assertIn("h264", self.probe(data))

    def test_explicit_discard_removes_pending_part(self):
        def discard(done, total):
            self.target.discard = done > 0
        self.target.progress = discard
        self.assertEqual("", self.capture(BytesIO(self.sample)))
        self.assertFalse(self.pending.exists())
        self.assertFalse(self.target.files)

    def test_failed_publication_is_retried_without_recording_again(self):
        self.target.fail_publish = True
        self.assertIn("Could not save", self.capture(BytesIO(self.sample)))
        self.assertEqual(self.sample, (self.pending / "complete.part").read_bytes())
        self.target.fail_publish = False
        self.assertEqual("", self.capture())
        self.assertEqual(self.sample, self.target.files[0][1])
        self.assertFalse(self.pending.exists())

    def test_crash_after_publication_does_not_duplicate_saved_file(self):
        self.target.fail_publish = True
        self.assertIn("Could not save", self.capture(BytesIO(self.sample)))
        self.target.keys.add(json.loads((self.pending / "part.json").read_text())["key"])
        self.target.fail_publish = False
        self.assertEqual("", self.capture())
        self.assertFalse(self.target.files)
        self.assertFalse(self.pending.exists())

    def test_dropped_connection_preserves_first_part_and_reconnects(self):
        self.assertEqual("", self.capture(Dropped(self.sample), BytesIO(self.sample)))
        self.assertEqual(2, len(self.target.files))
        self.assertIn("(recovered)", self.target.files[0][0])
        self.assertIn("h264", self.probe(self.target.files[0][1]))
        self.assertIn("reconnect 1", self.target.files[1][0])
        self.assertEqual(self.sample, self.target.files[1][1])

    def test_reconnect_limit_and_interruption_before_first_bytes(self):
        self.assertIn("reconnect", self.capture(*(Dropped() for _ in range(4))))
        self.assertFalse(self.target.files)
        self.assertFalse(self.pending.exists())
        self.assertIn("part duration", self.capture(segmentSeconds=-1))
        self.assertIn("part duration", self.capture(segmentSeconds=22000))

    def test_split_before_first_bytes_and_invalid_pipes_fail_cleanly(self):
        self.target.stop = True
        self.assertIn("stopped before", self.capture(segmentSeconds=2))
        self.target.stop = False
        self.assertIn("split", self.capture(BytesIO(b"not a media stream"), segmentSeconds=2))
        self.assertFalse(self.pending.exists())
        self.assertFalse(self.target.files)


if __name__ == "__main__":
    unittest.main()
