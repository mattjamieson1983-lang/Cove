import socket
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

import downloader
from test_engine import Listener


class ResumeTests(unittest.TestCase):
    def check_resume(self, replace_remote_file):
        original = (b"first revision\n" * 80_000)
        replacement = b"N" * len(original)
        requests = []

        class Source(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                received = self.headers.get("Range")
                requests.append((received, self.headers.get("If-Range")))
                changed = replace_remote_file and len(requests) > 1
                current = replacement if changed else original
                etag = '"new-file"' if changed else '"first-file"'
                offset = int(received.split("=")[1].split("-")[0]) if received else 0
                # Return a 206 with the new validator even if the request has the old one.
                self.send_response(206 if received else 200)
                self.send_header("ETag", etag)
                self.send_header("Content-Type", "image/png")
                self.send_header("Content-Length", str(len(current) - offset))
                if received:
                    self.send_header("Content-Range", f"bytes {offset}-{len(current) - 1}/{len(current)}")
                self.end_headers()
                if len(requests) == 1:
                    self.wfile.write(current[: 2 * 256 * 1024])
                    self.connection.shutdown(socket.SHUT_WR)
                else:
                    try:
                        self.wfile.write(current[offset:])
                    except (BrokenPipeError, ConnectionResetError):
                        pass

        with tempfile.TemporaryDirectory() as directory, HTTPServer(("127.0.0.1", 0), Source) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                root = Path(directory)
                staging = root / "staging"
                staging.mkdir()
                checkpoint = root / "partial"
                url = f"http://127.0.0.1:{server.server_port}/test.png"
                listener = Listener()

                def run():
                    return downloader.download(str(root / "modules"), str(staging), url, "IMAGES", 0,
                                               listener, "AUTO", partials=str(checkpoint))

                self.assertIn("interrupted", run())
                self.assertEqual([], listener.saved)
                partial_size = (checkpoint / "file.part").stat().st_size
                self.assertTrue(0 < partial_size < len(original))
                self.assertNotIn(url, (checkpoint / "checkpoint.json").read_text())
                self.assertEqual("", run())
                self.assertEqual((f"bytes={partial_size}-", '"first-file"'), requests[1])
                if replace_remote_file:
                    self.assertEqual([(None, None), requests[1], (None, None)], requests)
                    self.assertEqual([replacement], listener.saved)
                else:
                    self.assertEqual(2, len(requests))
                    self.assertEqual([original], listener.saved)
            finally:
                server.shutdown()
                worker.join()

    def test_resumes_at_verified_offset(self):
        self.check_resume(replace_remote_file=False)

    def test_restarts_when_the_server_validator_changes(self):
        self.check_resume(replace_remote_file=True)
