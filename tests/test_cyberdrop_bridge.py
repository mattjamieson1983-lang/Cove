import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import ssl
import subprocess
import sys
import tempfile
from threading import Thread
import unittest
from unittest import mock
from zipfile import ZipFile

import requests

import cyberdrop_bridge as bridge
import downloader
import preview


def _provider():
    script = Path(__file__).resolve().parents[1] / "tools" / "cyberdrop-library.py"
    spec = importlib.util.spec_from_file_location("cove_test_library", script)
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


class _Output:
    media = "ALL"
    comic = None

    def __init__(self, folder, selected=(), archive=()):
        self.folder = folder
        self.folder.mkdir(exist_ok=True)
        self.selected = set(selected)
        self.archive = set(archive)
        self.saved = 0
        self.skipped = 0
        self.files = []
        self.progress_updates = []

    def start(self, path):
        pass

    def poll(self):
        pass

    def ensure_space(self, incoming, published):
        pass

    def progress(self, total, received, _):
        self.progress_updates.append((total, received))

    def accepts(self, key):
        return not self.selected or key in self.selected

    def matches(self, suffix):
        return True

    def already_saved(self, key):
        if key in self.archive:
            self.skipped += 1
            return True
        return False

    def success(self, path, key):
        self.files.append((path.name, path.read_bytes(), key))
        path.unlink()
        self.saved += 1


@unittest.skipUnless(shutil.which("openssl"), "The HTTPS fixture needs openssl.")
class CyberdropLibraryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        workspace = tempfile.TemporaryDirectory()
        cls.addClassCleanup(workspace.cleanup)
        cls.root = Path(workspace.name)
        cls.cert = cls.root / "fixture-cert.pem"
        key = cls.root / "fixture-key.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1",
                        "-keyout", str(key), "-out", str(cls.cert)], check=True, capture_output=True)
        cls.library = cls.root / "library"
        cls.library.mkdir()
        cls.provider = _provider()
        descriptor = os.open(cls.library, cls.provider.DIRECTORY)
        cls.addClassCleanup(os.close, descriptor)
        cls.token = "authorized-fixture-library-0123456789"
        server = cls.provider.LibraryServer(("127.0.0.1", 0), cls.token, {
            "sample": cls.provider.Collection("Sample collection", descriptor),
        })
        cls.addClassCleanup(server.server_close)
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(cls.cert, key)
        server.tls = tls
        service = Thread(target=server.serve_forever, daemon=True)
        service.start()
        cls.addClassCleanup(service.join, 5)
        cls.addClassCleanup(server.shutdown)
        cls.endpoint = f"https://127.0.0.1:{server.server_port}"
        cls.collection = cls.endpoint + "/v1/collections/sample"

    def setUp(self):
        for item in self.library.iterdir():
            if item.is_dir() and not item.is_symlink():
                shutil.rmtree(item)
            else:
                item.unlink()
        session_factory = bridge._session

        def trusted_fixture(token):
            session = session_factory(token)
            session.verify = str(self.cert)
            return session

        self.session = trusted_fixture
        patch = mock.patch.object(bridge, "_session", trusted_fixture)
        patch.start()
        self.addCleanup(patch.stop)
        self.control = mock.Mock()
        self.control.cancelled.return_value = False

    def test_preview_selection_and_saved_bytes_via_https(self):
        (self.library / "one.jpg").write_bytes(b"synthetic-image")
        payload = b"synthetic-video" * 50_000
        (self.library / "two.mp4").write_bytes(payload)
        (self.library / "two.mp4.part").write_bytes(b"unfinished")
        entries = bridge.collections(self.endpoint, self.token)
        self.assertEqual(entries, [{"id": "sample", "title": "Sample collection", "url": self.collection}])
        preview = bridge.preview(self.collection, "VIDEOS", self.control, self.endpoint, self.token)
        self.assertEqual(preview["kind"], "gallery")
        self.assertEqual([item["title"] for item in preview["entries"]], ["two.mp4"])
        key = preview["entries"][0]["key"]
        output = _Output(self.root / "output", selected=[key])
        self.assertEqual(bridge.download(self.collection, output, self.endpoint, self.token), "")
        self.assertEqual([entry[0] for entry in output.files], ["two.mp4"])
        self.assertEqual(hashlib.sha256(output.files[0][1]).digest(), hashlib.sha256(payload).digest())
        self.assertEqual(output.progress_updates[-1], (len(payload), len(payload)))
        repeat = _Output(self.root / "output", selected=[key], archive=[key])
        self.assertEqual(bridge.download(self.collection, repeat, self.endpoint, self.token), "")
        self.assertEqual((repeat.saved, repeat.skipped), (0, 1))

    def test_preview_cap_and_download_past_first_page(self):
        for index in range(101):
            (self.library / f"fixture-{index}.jpg").write_bytes(b"image")
        preview = bridge.preview(self.collection, "ALL", self.control, self.endpoint, self.token)
        self.assertTrue(preview["limited"])
        self.assertEqual(len(preview["entries"]), 100)
        output = _Output(self.root / "output", archive=[item["key"] for item in preview["entries"]])
        self.assertEqual(bridge.download(self.collection, output, self.endpoint, self.token), "")
        self.assertEqual((output.saved, output.skipped), (1, 100))

    def test_cove_entry_points_create_a_selected_comic(self):
        (self.library / "one.jpg").write_bytes(b"first page")
        (self.library / "two.jpg").write_bytes(b"second page")
        options = {"cyberdrop_endpoint": self.endpoint, "cyberdrop_token": self.token}
        modules = str(self.root / "modules")
        result = json.loads(preview.inspect(modules, self.collection, "CYBERDROP", "IMAGES", self.control,
                                            "", **options))
        key = next(item["key"] for item in result["entries"] if item["title"] == "two.jpg")
        folder = self.root / "entry-point-output"
        folder.mkdir()
        target = mock.Mock()
        target.storageIssue.return_value = ""
        target.cancelled.return_value = target.shouldSkip.return_value = False

        def verify(paths, archive_key):
            self.assertTrue(archive_key.startswith("c"))
            saved, = json.loads(paths)
            with ZipFile(saved) as archive:
                self.assertEqual(archive.namelist(), ["000001.jpg"])
                self.assertEqual(archive.read("000001.jpg"), b"second page")

        target.save.side_effect = verify
        issue = downloader.download(modules, str(folder), self.collection, "IMAGES", 0, target, "CYBERDROP",
                                    settings=json.dumps({"cbz": True, "selected": [key]}), **options)
        self.assertEqual(issue, "")
        target.save.assert_called_once()
        self.assertEqual(list(folder.iterdir()), [])

    def test_cancellation_cleans_incomplete_output(self):
        (self.library / "video.mp4").write_bytes(bytes(512 * 1024))
        output = _Output(self.root / "output")

        class Cancelled(BaseException):
            pass

        output.progress = mock.Mock(side_effect=Cancelled())
        with self.assertRaises(Cancelled):
            bridge.download(self.collection, output, self.endpoint, self.token)
        self.assertEqual(output.saved, 0)
        self.assertEqual(list(output.folder.iterdir()), [])

    def test_authentication_and_same_origin(self):
        self.assertIn("rejected", json.loads(bridge.collections_json(self.endpoint, "x" * 32))["error"])
        called = mock.Mock()
        with mock.patch.object(bridge, "_session", called):
            result = bridge.preview("https://different.invalid/v1/collections/sample", "ALL", self.control,
                                    self.endpoint, self.token)
        self.assertIn("Settings", result["error"])
        called.assert_not_called()
        self.assertIn("HTTPS", json.loads(bridge.collections_json(self.endpoint.replace("https:", "http:"),
                                                                  self.token))["error"])
        fake = mock.Mock(spec=requests.Session)
        fake.get.return_value.status_code = 302
        library = bridge._Library(self.endpoint, self.token)
        with self.assertRaises(bridge.LibraryError):
            library.response(fake, self.collection)
        fake.get.assert_called_once_with(self.collection, timeout=(5, 10), stream=True, allow_redirects=False)

    def test_provider_excludes_symlinks_and_rejects_stale_file(self):
        outside = self.root / "outside.jpg"
        outside.write_bytes(b"private")
        (self.library / "symlink.jpg").symlink_to(outside)
        (self.library / "symlink-dir").symlink_to(outside.parent)
        fixture = self.library / "fixture.jpg"
        fixture.write_bytes(b"before")
        with self.session(self.token) as session:
            listing = session.get(self.collection, timeout=4).json()["files"]
            self.assertEqual([item["name"] for item in listing], ["fixture.jpg"])
            file = listing[0]
            tag = f'"{file["revision"]}"'
            fixture.write_bytes(b"after")
            status = session.get(self.collection + "/files/" + file["id"],
                                 headers={"If-Match": tag}, timeout=4).status_code
            self.assertEqual(status, 412)
            exposed_id = self.provider._encode("symlink-dir/outside.jpg")
            status = session.get(self.collection + "/files/" + exposed_id,
                                 headers={"If-Match": tag}, timeout=4).status_code
            self.assertEqual(status, 404)


if __name__ == "__main__":
    unittest.main()
