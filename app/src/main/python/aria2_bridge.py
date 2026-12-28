"""Run the bundled aria2 executable for regular yt-dlp HTTP downloads."""
from functools import lru_cache
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import BadZipFile, ZipFile

LIBRARY_NAME = re.compile(r"lib[A-Za-z0-9+_-]+\.so(?:\.[0-9]+)*")
LIBRARY_SIZE_LIMIT = 16 * 1024 * 1024


def _libraries(archive, cache):
    with archive.open("rb") as stream:
        version = hashlib.file_digest(stream, "sha256").hexdigest()
    cache.mkdir(parents=True, exist_ok=True)
    library_dir = cache / version
    with ZipFile(archive) as bundle:
        entries = bundle.infolist()
        if (not entries or len(entries) > 32
                or len({entry.filename for entry in entries}) != len(entries)
                or sum(entry.file_size for entry in entries) > LIBRARY_SIZE_LIMIT
                or any(not LIBRARY_NAME.fullmatch(entry.filename) for entry in entries)):
            raise ValueError("Invalid aria2 library archive.")
        if not all((library_dir / entry.filename).is_file() and
                   (library_dir / entry.filename).stat().st_size == entry.file_size for entry in entries):
            with tempfile.TemporaryDirectory(prefix="aria2-", dir=cache) as staging:
                unpacked = Path(staging) / "lib"
                unpacked.mkdir()
                for entry in entries:
                    with bundle.open(entry) as source, (unpacked / entry.filename).open("wb") as output:
                        shutil.copyfileobj(source, output)
                if library_dir.is_dir():
                    shutil.rmtree(library_dir)
                unpacked.rename(library_dir)
    for directory in cache.iterdir():
        if directory != library_dir and directory.is_dir() and re.fullmatch(r"[0-9a-f]{64}", directory.name):
            shutil.rmtree(directory, ignore_errors=True)
    return library_dir


@lru_cache(maxsize=2)
def prepare(executable, cache):
    """Return the library directory once the installed executable is runnable."""
    if not executable or not cache:
        return None
    binary = Path(executable)
    archive = binary.with_name("libcove_aria2_deps.so")
    try:
        libraries = _libraries(archive, Path(cache))
        process = subprocess.run([executable, "--version"],
                                 env={**os.environ, "LD_LIBRARY_PATH": str(libraries)},
                                 stdin=subprocess.DEVNULL, capture_output=True, timeout=15, check=True)
        if process.stdout.startswith(b"aria2 version "):
            return str(libraries)
    except (OSError, BadZipFile, ValueError, subprocess.SubprocessError):
        pass
    return None


def attach(ydl, output, executable, libraries):
    from certifi import where
    from yt_dlp.downloader.external import Aria2cFD
    from yt_dlp.utils import determine_protocol

    native_download = ydl.dl
    environment = {**os.environ, "LD_LIBRARY_PATH": libraries}
    options = {
        **ydl.params,
        "continuedl": False,
        "external_downloader_args": {
            "aria2c": [
                "-x4", "-s4", "-j1", "--min-split-size=4M",
                "--connect-timeout=20", "--timeout=20", "--max-tries=2", "--retry-wait=2",
                "--enable-rpc=false", "--follow-torrent=false", "--follow-metalink=false",
                "--ca-certificate=" + where(),
            ],
        },
    }

    class ManagedAria2FD(Aria2cFD):
        @classmethod
        def get_basename(cls):
            return "aria2c"

        def _call_downloader(self, temp_name, info):
            command = self._make_cmd(temp_name, info)
            path = Path(temp_name)
            total = info.get("filesize") or info.get("filesize_approx") or 0
            output.poll()
            with subprocess.Popen(command, env=environment, stdin=subprocess.DEVNULL,
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as process:
                try:
                    while process.poll() is None:
                        output.poll()
                        try:
                            # Segment writes create holes. Allocated blocks are
                            # a better estimate than the apparent file length.
                            allocated = path.stat().st_blocks * 512
                            output.progress(total, min(total, allocated) if total else allocated, None)
                        except FileNotFoundError:
                            pass
                        try:
                            return process.wait(timeout=0.25)
                        except subprocess.TimeoutExpired:
                            pass
                    return process.returncode
                finally:
                    if process.poll() is None:
                        process.terminate()
                        try:
                            process.wait(timeout=2)
                        except subprocess.TimeoutExpired:
                            process.kill()
                            process.wait()

    def download(name, info, subtitle=False, test=False):
        if (subtitle or test or name == "-" or info.get("fragments") or info.get("is_live")
                or info.get("section_start") is not None or info.get("section_end") is not None
                or determine_protocol(info) not in ("http", "https")):
            return native_download(name, info, subtitle, test)
        downloader = ManagedAria2FD(ydl, options)
        downloader.exe = executable
        media = dict(info)
        if media.get("http_headers") is None:
            media["http_headers"] = ydl._calc_headers(media)
        return downloader.download(name, media, subtitle)

    ydl.dl = download
