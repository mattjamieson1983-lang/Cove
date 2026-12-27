"""Install verified upstream wheels while retaining Cove's bundled engines."""
from functools import lru_cache
import hashlib
import importlib
from importlib.metadata import PackageNotFoundError, version as installed_version
import json
import os
from pathlib import Path
import re
import sys
import threading
from urllib.parse import urlsplit
from zipfile import ZipFile

from packaging.requirements import Requirement
from packaging.specifiers import SpecifierSet
from packaging.utils import canonicalize_name, parse_wheel_filename
from packaging.version import Version

import gallery_dl

GALLERY = "gallery-dl"
VIDEO = "yt-dlp"
MODULES = {GALLERY: "gallery_dl", VIDEO: "yt_dlp"}
BUNDLED = gallery_dl.__version__
INDEX = "https://pypi.org/pypi"
LIMIT = 12 * 1024 * 1024
# Both engines cache imported extractors and state for their active downloads.
# Keep a single lock around jobs and engine activation.
session_lock = threading.RLock()
_update_lock = threading.Lock()
_loaded = {}


@lru_cache(maxsize=2)
def _bundled(project):
    if project == GALLERY:
        return BUNDLED
    return installed_version(project)


def _fetch(url, limit):
    import requests

    with requests.get(url, stream=True, timeout=(10, 30), allow_redirects=False) as r:
        if r.status_code != 200:
            raise ValueError(f"PyPI returned HTTP {r.status_code}. Try again later.")
        data = bytearray()
        for part in r.iter_content(65536):
            if len(data) + len(part) > limit:
                raise ValueError("The update exceeds the size limit.")
            data.extend(part)
        return data


def _check_dependencies(requirements, project):
    extras = ("", "default") if project == VIDEO else ("",)
    for spec in requirements or ():
        req = Requirement(spec)
        if req.marker and not any(req.marker.evaluate({"extra": extra}) for extra in extras):
            continue
        name = canonicalize_name(req.name)
        if project == VIDEO and name == "yt-dlp-ejs":
            # Cove disables JavaScript runtimes and remote components.
            continue
        try:
            if req.url or installed_version(name) not in req.specifier:
                raise ValueError()
        except (PackageNotFoundError, ValueError):
            raise ValueError(f"This release requires a different version of {name}. Update Cove first.") from None


def _release(project=GALLERY):
    result = json.loads(_fetch(f"{INDEX}/{project}/json", 12 * 1024 * 1024))
    info = result["info"]
    v = Version(info["version"])
    if v.is_prerelease or v.is_devrelease or v.local or info.get("yanked"):
        raise ValueError("No stable release is available.")
    for item in result["urls"]:
        if item["packagetype"] != "bdist_wheel" or item.get("yanked"):
            continue
        filename = item["filename"]
        name, wheel_version, _build, tags = parse_wheel_filename(filename)
        url = urlsplit(item["url"])
        digest = item["digests"]["sha256"]
        if (name == project and v == wheel_version and {str(tag) for tag in tags} == {"py3-none-any"}
                and url.scheme == "https" and url.netloc == "files.pythonhosted.org"
                and url.path.endswith("/" + filename) and re.fullmatch("[0-9a-f]{64}", digest)
                and ".".join(map(str, sys.version_info[:3])) in SpecifierSet(
                    item.get("requires_python") or info.get("requires_python") or "")):
            _check_dependencies(info.get("requires_dist"), project)
            return str(v), item["url"], digest
    raise ValueError("The latest release is incompatible with this Python runtime.")


def _select(root, project=GALLERY):
    bundled = _bundled(project)
    manifest = root / "active.json"
    if not manifest.exists():
        return bundled, None
    try:
        item = json.loads(manifest.read_text())
        digest, version = item["sha256"], item["version"]
        if Version(version) <= Version(bundled):
            return bundled, None
        if re.fullmatch("[0-9a-f]{64}", digest):
            path = root / (digest + ".whl")
            if path.stat().st_size <= LIMIT and hashlib.sha256(path.read_bytes()).hexdigest() == digest:
                return version, path
    except (KeyError, OSError, TypeError, ValueError):
        pass
    raise ValueError("Module verification failed. Restored the bundled version.")


def _load(version, path, project=GALLERY):
    name = MODULES[project]
    prior_path = _loaded.get(project)
    if prior_path == path and name in sys.modules:
        return sys.modules[name]
    if prior_path is not None:
        sys.path.remove(str(prior_path))
    if project == VIDEO:
        # yt-dlp registers plugin finders during import. Retire the previous instances.
        sys.meta_path[:] = [finder for finder in sys.meta_path
                            if type(finder).__module__ != "yt_dlp.plugins"]
    for key in tuple(sys.modules):
        if key == name or key.startswith(name + "."):
            del sys.modules[key]
    if path is not None:
        # zipimport reads the verified wheel in place.
        sys.path.insert(0, str(path))

    _loaded[project] = path
    pkg = importlib.import_module(name)
    actual = pkg.__version__ if project == GALLERY else importlib.import_module(name + ".version").__version__
    if Version(actual) != Version(version) or (path and not pkg.__file__.startswith(str(path) + "/")):
        raise ValueError(f"Unexpected {project} package version or location.")
    if project == GALLERY:
        compatible = pkg.extractor.find("https://example.org/test.jpg") and callable(pkg.job.DownloadJob)
    else:
        compatible = callable(pkg.YoutubeDL) and callable(pkg.YoutubeDL.extract_info)
    if not compatible:
        raise ValueError(f"Incompatible {project} API.")
    return pkg


def current(root, project=GALLERY):
    with session_lock:
        try:
            return _load(*_select(root, project), project)
        except Exception:
            (root / "active.json").unlink(missing_ok=True)
            _load(_bundled(project), None, project)
            raise ValueError(f"Could not load the {project} update. Bundled engine restored. Retry the download.")


def has_update(root, project):
    return _loaded.get(project) is not None or (root / "active.json").exists()


def _valid_entries(wheel, project):
    name = MODULES[project]
    entries = wheel.infolist()
    allowed = re.compile(rf"^{name}(?:/|-[-\w.]+\.dist-info/|-[-\w.]+\.data/data/share/)")
    return (f"{name}/__init__.py" in wheel.namelist()
            and sum(e.file_size for e in entries) <= 64 * 1024 * 1024
            and len({e.filename for e in entries}) == len(entries)
            and all(allowed.match(e.filename) and ".." not in e.filename.split("/")
                    for e in entries)
            and not wheel.testzip())


def _commit(root, version, data, digest, project=GALLERY):
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("SHA-256 verification failed. No changes were made.")
    root.mkdir(parents=True, exist_ok=True)
    stage = root / "new.tmp"
    stage.write_bytes(data)
    try:
        with ZipFile(stage) as wheel:
            if not _valid_entries(wheel, project):
                raise ValueError(f"Invalid {project} wheel.")
        with session_lock:
            previous = _select(root, project)
            candidate = root / (digest + ".whl")
            os.replace(stage, candidate)
            try:
                _load(version, candidate, project)
                stage.write_text(json.dumps({"sha256": digest, "version": version}))
                os.replace(stage, root / "active.json")
            except Exception:
                _load(*previous, project)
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


def manage(directory, action, wanted="", project=GALLERY):
    root = Path(directory)
    bundled = _bundled(project)
    with _update_lock:
        note = available = ""
        try:
            installed, _ = _select(root, project)
        except ValueError as error:
            (root / "active.json").unlink(missing_ok=True)
            installed, note = bundled, str(error)
        if action == "reset":
            with session_lock:
                _load(bundled, None, project)
                (root / "active.json").unlink(missing_ok=True)
                _cleanup(root)
                installed, note = bundled, "Bundled version restored."
        elif action in ("check", "install"):
            latest, url, digest = _release(project)
            if Version(latest) <= Version(installed):
                note = "You have the latest version."
            elif action == "check":
                available = latest
            elif latest != wanted:
                raise ValueError("The available release changed. Check for updates again.")
            else:
                _commit(root, latest, _fetch(url, LIMIT), digest, project)
                installed, note = latest, "Update installed."
        return json.dumps(dict(version=installed, bundled=bundled, available=available, note=note))
