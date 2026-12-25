"""Install only official, pure Python gallery-dl wheels. Keep the APK copy intact."""
import hashlib
import importlib
import json
import os
from pathlib import Path
import re
import sys
import threading
from urllib.parse import urlsplit
from zipfile import ZipFile

import requests
from packaging.requirements import Requirement
from packaging.specifiers import SpecifierSet
from packaging.version import Version
import gallery_dl

BUNDLED = gallery_dl.__version__
INDEX = "https://pypi.org/pypi/gallery-dl/json"
LIMIT = 12 * 1024 * 1024
# gallery-dl owns global configuration, lazy extractor imports and an SQLite cache.
# Hold this through each job. Checking or fetching a wheel needs no lock.
session_lock = threading.RLock()
_update_lock = threading.Lock()
_loaded = None


def _fetch(url, limit):
    with requests.get(url, stream=True, timeout=(10, 30), allow_redirects=False) as r:
        if r.status_code != 200:
            raise ValueError(f"PyPI returned HTTP {r.status_code}. Try again later.")
        data = bytearray()
        for part in r.iter_content(65536):
            if len(data) + len(part) > limit:
                raise ValueError("The update exceeds the size limit.")
            data.extend(part)
        return data


def _release():
    result = json.loads(_fetch(INDEX, 4 * 1024 * 1024))
    info = result["info"]
    v = Version(info["version"])
    if v.is_prerelease or v.is_devrelease or v.local or info.get("yanked"):
        raise ValueError("No stable release is available.")
    for dep in info.get("requires_dist") or ():
        req = Requirement(dep)
        if req.marker and not req.marker.evaluate({"extra": ""}):
            continue
        if req.name.lower() != "requests" or requests.__version__ not in req.specifier:
            raise ValueError("This release requires new dependencies. Update Cove first.")
    for item in result["urls"]:
        url = urlsplit(item["url"])
        digest = item["digests"]["sha256"]
        filename = f"gallery_dl-{v}-py3-none-any.whl"
        if (item["packagetype"] == "bdist_wheel" and not item.get("yanked")
                and item["filename"] == filename and url.scheme == "https"
                and url.netloc == "files.pythonhosted.org"
                and url.path.endswith("/" + filename)
                and re.fullmatch("[0-9a-f]{64}", digest)
                and ".".join(map(str, sys.version_info[:3])) in SpecifierSet(
                    item.get("requires_python") or info.get("requires_python") or "")):
            return str(v), item["url"], digest
    raise ValueError("The latest release is incompatible with this Python runtime.")


def _select(root):
    manifest = root / "active.json"
    if manifest.exists():
        try:
            item = json.loads(manifest.read_text())
            digest, version = item["sha256"], item["version"]
            if Version(version) <= Version(BUNDLED):
                return BUNDLED, None
            if re.fullmatch("[0-9a-f]{64}", digest):
                path = root / (digest + ".whl")
                if hashlib.sha256(path.read_bytes()).hexdigest() == digest:
                    return version, path
        except (ValueError, KeyError, OSError, TypeError):
            pass
        raise ValueError("Module verification failed. Restored the bundled version.")
    return BUNDLED, None


def _load(version, path):
    """Switch the whole package, including any cached site extractors."""
    global _loaded
    if _loaded == path and "gallery_dl" in sys.modules:
        return sys.modules["gallery_dl"]
    if _loaded is not None:
        sys.path.remove(str(_loaded))
    for key in tuple(sys.modules):
        if key == "gallery_dl" or key.startswith("gallery_dl."):
            del sys.modules[key]
    if path:
        # zipimport reads the wheel in place. Never unpack into app directories.
        sys.path.insert(0, str(path))
    _loaded = path
    pkg = importlib.import_module("gallery_dl")
    if pkg.__version__ != version or (path and not pkg.__file__.startswith(str(path) + "/")):
        raise ValueError("Unexpected gallery-dl package version or location.")
    if not pkg.extractor.find("https://example.org/test.jpg") or not pkg.job.DownloadJob:
        raise ValueError("Incompatible gallery-dl API.")
    return pkg


def current(root):
    with session_lock:
        try:
            return _load(*_select(root))
        except Exception:
            (root / "active.json").unlink(missing_ok=True)
            _load(BUNDLED, None)
            raise ValueError("Could not load the update. Bundled engine restored. Retry the download.")


def _commit(root, version, data, digest):
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("SHA-256 verification failed. No changes were made.")
    root.mkdir(parents=True, exist_ok=True)
    stage = root / "new.tmp"
    stage.write_bytes(data)
    try:
        with ZipFile(stage) as wheel:
            if ("gallery_dl/__init__.py" not in wheel.namelist()
                    or sum(e.file_size for e in wheel.infolist()) > 64 * 1024 * 1024
                    or any(not (n.startswith("gallery_dl/") or
                                n.startswith(f"gallery_dl-{version}.data/data/share/") or
                                n.startswith(f"gallery_dl-{version}.dist-info/"))
                           for n in wheel.namelist())
                    or wheel.testzip()):
                raise ValueError("Invalid gallery-dl wheel.")
        with session_lock:
            previous = _select(root)
            candidate = root / (digest + ".whl")
            os.replace(stage, candidate)
            try:
                _load(version, candidate)
                stage.write_text(json.dumps({"sha256": digest, "version": version}))
                os.replace(stage, root / "active.json")
            except Exception:
                _load(*previous)
                candidate.unlink(missing_ok=True)
                raise
            _cleanup(root, candidate)
    finally:
        stage.unlink(missing_ok=True)


def _cleanup(root, keep=None):
    for path in root.glob("*.whl"):
        if path != keep:
            try:
                path.unlink()
            except OSError:
                pass


def manage(directory, action, wanted=""):
    root = Path(directory)
    with _update_lock:
        note = available = ""
        try:
            installed, _ = _select(root)
        except ValueError as error:
            (root / "active.json").unlink(missing_ok=True)
            installed, note = BUNDLED, str(error)
        if action == "reset":
            with session_lock:
                _load(BUNDLED, None)
                (root / "active.json").unlink(missing_ok=True)
                _cleanup(root)
                installed, note = BUNDLED, "Bundled version restored."
        elif action in ("check", "install"):
            latest, url, digest = _release()
            if Version(latest) <= Version(installed):
                note = "You have the latest version."
            elif action == "check":
                available = latest
            elif latest != wanted:
                raise ValueError("The available release changed. Check for updates again.")
            else:
                _commit(root, latest, _fetch(url, LIMIT), digest)
                installed, note = latest, "Update installed."
        return json.dumps(dict(version=installed, bundled=BUNDLED,
                               available=available, note=note))
