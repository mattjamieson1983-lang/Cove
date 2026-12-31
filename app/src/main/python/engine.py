"""Install verified upstream wheels while retaining Cove's bundled engines."""
from contextlib import contextmanager
from email.parser import BytesParser
from functools import lru_cache
import hashlib
import importlib
from importlib.metadata import PackageNotFoundError, version as installed_version
from importlib.resources import files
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
STREAMLINK = "streamlink"
MODULES = {GALLERY: "gallery_dl", VIDEO: "yt_dlp", STREAMLINK: STREAMLINK}
BUNDLED = gallery_dl.__version__
INDEX = "https://pypi.org/pypi"
LIMIT = 12 * 1024 * 1024
# Gallery jobs can also invoke yt-dlp. Streamlink uses separate modules, so
# a long recording shouldn't block gallery or video previews and updates.
session_lock = threading.RLock()
_streamlink_idle = threading.Condition()
_streamlink_users = 0
_updates = {project: threading.Lock() for project in MODULES}
_loaded = {}


@lru_cache(maxsize=len(MODULES))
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


def _check_streamlink_wheel(wheel, version):
    # Only the upstream engine and its Python CLI may accompany the update.
    # The XML parser and its native libraries always come from the signed APK.
    dist = f"streamlink-{version}.dist-info/"
    if not all(entry.startswith(("streamlink/", "streamlink_cli/", dist, f"streamlink-{version}.data/data/share/"))
               and not entry.lower().endswith((".so", ".pyd", ".dll", ".dylib", ".pyc"))
               and "\\" not in entry for entry in wheel.namelist()):
        raise ValueError("Unexpected contents in the Streamlink update.")
    try:
        metadata = BytesParser().parsebytes(wheel.read(dist + "METADATA"), headersonly=True)
        build = BytesParser().parsebytes(wheel.read(dist + "WHEEL"), headersonly=True)
        wheel.getinfo("streamlink/plugins/_plugins.json")
        wheel.getinfo(dist + "RECORD")
    except KeyError:
        raise ValueError("Incomplete Streamlink wheel.") from None
    if (canonicalize_name(metadata.get("Name", "")) != STREAMLINK
            or metadata.get("Version") != version
            or build.get("Root-Is-Purelib", "").lower() != "true"
            or build.get_all("Tag") != ["py3-none-any"]
            or ".".join(map(str, sys.version_info[:3])) not in SpecifierSet(metadata.get("Requires-Python", ""))):
        raise ValueError("Incompatible Streamlink wheel.")
    _check_dependencies(metadata.get_all("Requires-Dist"), STREAMLINK)


def _streamlink_compatible():
    import streamlink.session.plugins as plugins
    from streamlink.stream.dash.dash import DASHStream, now
    from streamlink.stream.ffmpegmux import FFMPEGMuxer, MuxedStream
    from streamlink.stream.hls import HLSStream, MuxedHLSStream, parse_m3u8
    from streamlink.stream.http import HTTPStream
    import streamlink_bridge

    # Streamlink 8 reads the lazy plugin index through a filesystem Path.
    # Supply its zip-backed equivalent, preserving upstream RECORD checks.
    if hasattr(plugins, "_PLUGINSDATA_PATH"):
        plugins._PLUGINSDATA_PATH = files("streamlink.plugins").joinpath("_plugins.json")

    # Exercise the actual Cove session options and both plugin lookups offline.
    with streamlink_bridge._session("", 0) as session:
        return (all(callable(api) for api in (DASHStream.__reader__, now, FFMPEGMuxer.copy_to_pipe,
                                              MuxedStream._open_streams, HLSStream, MuxedHLSStream,
                                              parse_m3u8, HTTPStream))
                and session.get_option("webbrowser") is False
                and session.get_option("stream-passthrough-encrypted") is False
                and "file://" not in session.http.adapters
                and all(session.resolve_url(f"https://example.org/test.{ext}", follow_redirect=False)[0] == plugin
                        for ext, plugin in (("m3u8", "hls"), ("mpd", "dash"))))


def _load(version, path, project=GALLERY):
    name = MODULES[project]
    prior_path = _loaded.get(project)
    if prior_path == path and name in sys.modules:
        return sys.modules[name]
    if path is not None and project == STREAMLINK:
        # Revalidate on cold start too, as a newer APK may change native dependencies.
        with ZipFile(path) as wheel:
            _check_streamlink_wheel(wheel, version)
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
    actual = importlib.import_module(name + ".version").__version__ if project == VIDEO else pkg.__version__
    if Version(actual) != Version(version) or (path and not pkg.__file__.startswith(str(path) + "/")):
        raise ValueError(f"Unexpected {project} package version or location.")
    if project == GALLERY:
        compatible = pkg.extractor.find("https://example.org/test.jpg") and callable(pkg.job.DownloadJob)
    elif project == STREAMLINK:
        try:
            compatible = path is None or _streamlink_compatible()
        except Exception as exc:
            raise ValueError("This Streamlink release is incompatible with Cove.") from exc
    else:
        compatible = callable(pkg.YoutubeDL) and callable(pkg.YoutubeDL.extract_info)
    if not compatible:
        raise ValueError(f"Incompatible {project} API.")
    return pkg


@contextmanager
def _activation(project):
    if project == STREAMLINK:
        with _streamlink_idle:
            _streamlink_idle.wait_for(lambda: not _streamlink_users)
            yield
    else:
        with session_lock:
            yield


def current(root, project=GALLERY):
    with _streamlink_idle if project == STREAMLINK else session_lock:
        if project == STREAMLINK and _streamlink_users:
            return importlib.import_module(STREAMLINK)
        try:
            return _load(*_select(root, project), project)
        except Exception:
            (root / "active.json").unlink(missing_ok=True)
            _load(_bundled(project), None, project)
            _cleanup(root)
            raise ValueError(f"Could not load the {project} update. Bundled engine restored. Retry the download.")


def has_update(root, project):
    return _loaded.get(project) is not None or (root / "active.json").exists()


@contextmanager
def streamlink_session(gallery_dir):
    """Allow previews during a recording, but don't replace modules used by either."""
    global _streamlink_users
    root = Path(gallery_dir).with_name(STREAMLINK)
    with _streamlink_idle:
        if not _streamlink_users and has_update(root, STREAMLINK):
            current(root, STREAMLINK)
        _streamlink_users += 1
    try:
        yield
    finally:
        with _streamlink_idle:
            _streamlink_users -= 1
            if not _streamlink_users:
                _streamlink_idle.notify_all()


def _valid_entries(wheel, project):
    name = MODULES[project]
    entries = wheel.infolist()
    allowed = re.compile(rf"^{name}(?:/|-[-\w.]+\.dist-info/|-[-\w.]+\.data/data/share/)")
    return (f"{name}/__init__.py" in wheel.namelist()
            and sum(e.file_size for e in entries) <= 64 * 1024 * 1024
            and len({e.filename for e in entries}) == len(entries)
            and all((allowed.match(e.filename) or (project == STREAMLINK and e.filename.startswith("streamlink_cli/")))
                    and ".." not in e.filename.split("/")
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
        with _activation(project):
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
    with _updates[project]:
        note = available = ""
        try:
            installed, _ = _select(root, project)
        except ValueError as error:
            with _activation(project):
                (root / "active.json").unlink(missing_ok=True)
                _load(bundled, None, project)
                _cleanup(root)
            installed, note = bundled, str(error)
        if action == "reset":
            with _activation(project):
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
