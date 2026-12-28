import json
import os
from functools import partial
from http.server import HTTPServer
from pathlib import Path
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import downloader
from test_engine import Listener, LocalVideo


COMMAND_FIXTURE = """
from pathlib import Path
import json
import os
import sys
import time
from urllib.request import urlopen

args = sys.argv[1:]
if args == ["--version"]:
    print("aria2 version 1.37.0 (test fixture)")
    sys.exit(0)
trace = Path(os.environ["COVE_ARIA2_TRACE"])
trace.write_text(json.dumps({"args": args, "pid": os.getpid()}))
if os.getenv("COVE_ARIA2_SLOW"):
    time.sleep(20)
target = Path(args[args.index("--dir") + 1]) / args[args.index("--out") + 1]
with urlopen(args[-1]) as source:
    target.write_bytes(source.read())
"""


class RangeProbeVideo(LocalVideo):
    def copyfile(self, source, outputfile):
        try:
            super().copyfile(source, outputfile)
        except (BrokenPipeError, ConnectionResetError):
            # The generic extractor can close its metadata probe early.
            pass


class Aria2Test(unittest.TestCase):
    def run_download(self, cancel):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            fixture = root / "web"
            fixture.mkdir()
            staging = root / "staging"
            staging.mkdir()
            content = b"sample video" * 80_000
            (fixture / "sample.mp4").write_bytes(content)
            trace = root / "trace.json"
            binary = root / "libaria2c.so"
            binary.write_text("#!" + sys.executable + "\n" + COMMAND_FIXTURE)
            binary.chmod(0o755)
            with ZipFile(root / "libcove_aria2_deps.so", "w") as libraries:
                libraries.writestr("libtesting.so", b"test library")
            listener = Listener()
            if cancel:
                listener.cancelled = trace.exists
            with HTTPServer(("127.0.0.1", 0), partial(RangeProbeVideo, directory=fixture)) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    url = f"http://127.0.0.1:{server.server_port}/sample.mp4"
                    env = {"COVE_ARIA2_TRACE": str(trace), "COVE_ARIA2_SLOW": "1" if cancel else ""}
                    started = time.monotonic()
                    with patch.dict(os.environ, env):
                        result = downloader.download(
                            str(root / "modules"), str(staging), url, "VIDEOS", 0, listener, "VIDEO",
                            settings='{"aria2": true}', aria2=str(binary), aria2_cache=str(root / "cache"))
                    self.assertEqual("", result)
                    run = json.loads(trace.read_text())
                    self.assertIn("-x4", run["args"])
                    self.assertIn("--follow-torrent=false", run["args"])
                    self.assertEqual([content] if not cancel else [], listener.saved)
                    if cancel:
                        self.assertLess(time.monotonic() - started, 10)
                        with self.assertRaises(ProcessLookupError):
                            os.kill(run["pid"], 0)
                finally:
                    server.shutdown()
                    worker.join()

    def test_aria2_is_used_for_direct_video(self):
        self.run_download(cancel=False)

    def test_cancellation_stops_the_external_process(self):
        self.run_download(cancel=True)
