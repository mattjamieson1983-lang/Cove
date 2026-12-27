"""Bridge the download engines to Android."""
import logging
from pathlib import Path
import re
import time
from urllib.parse import urlsplit

import engine

IMAGES = set("jpg jpeg jpe png webp gif avif heic heif bmp svg tif tiff jxl".split())
VIDEOS = set("mp4 webm mov mkv avi m4v mpg mpeg ogv ts flv".split())


# gallery-dl catches Exception to handle site and network errors. Exit all nested
# jobs on cancellation or reaching the user limit, still running their finally blocks.
class _Finished(BaseException):
    pass


class _SaveError(BaseException):
    pass


class _Output(logging.Handler):
    def __init__(self, target, folder, limit, media):
        super().__init__(logging.ERROR)
        self.target = target
        self.folder = Path(folder).resolve()
        self.limit = limit
        self.media = media
        self.saved = 0
        self.error = ""
        self.last = 0

    def emit(self, record):
        self.report(record.getMessage())

    def report(self, message):
        message = re.sub(r"https?://\S+", "the link", message)
        self.error = message.split("Please run gallery-dl")[0].strip()[:250]

    def poll(self):
        if self.target.cancelled():
            raise _Finished()

    def start(self, path):
        self.poll()
        self.target.progress(0, 0)

    def progress(self, total, done, speed):
        now = time.monotonic()
        if now - self.last >= .25:
            self.poll()
            self.target.progress(int(done or 0), int(total or 0))
            self.last = now

    def skip(self, path):
        self.poll()

    def matches(self, ext):
        return (self.media == "ALL" or
                ext.lower() in (IMAGES if self.media == "IMAGES" else VIDEOS))

    def success(self, path):
        self.poll()
        source = Path(path).resolve()
        if source.parent != self.folder or not source.is_file():
            raise _SaveError("Unexpected download output path.")
        if not self.matches(source.suffix[1:]):
            source.unlink()
            return
        try:
            self.target.save(str(source))
        except Exception as exc:
            raise _SaveError("Could not save the file. Check available storage.") from exc
        source.unlink()
        self.saved += 1
        if self.limit and self.saved >= self.limit:
            raise _Finished()


def _yt_options(ffmpeg):
    options = {
        "quiet": True,
        "noprogress": True,
        "cachedir": False,
        "js_runtimes": {},
        "remote_components": [],
        "allow_unplayable_formats": False,
        "hls_prefer_native": True,
        "socket_timeout": 20,
        "retries": 2,
        "fragment_retries": 2,
        "format": "bestvideo+bestaudio/best" if ffmpeg else "best",
    }
    if ffmpeg:
        options["ffmpeg_location"] = ffmpeg
    return options


class _YtLog:
    def __init__(self, out):
        self.out = out

    def debug(self, message):
        self.out.poll()

    def warning(self, message):
        self.out.poll()

    def error(self, message):
        self.out.report(message)


def _video_download(url, out, ffmpeg):
    if out.media == "IMAGES":
        return "Use gallery-dl to download images."

    from yt_dlp import YoutubeDL
    from yt_dlp.utils import DownloadError

    def progress(event):
        if event["status"] == "downloading":
            out.progress(event.get("total_bytes") or event.get("total_bytes_estimate"),
                         event.get("downloaded_bytes"), None)
        out.poll()

    options = _yt_options(ffmpeg)
    options.update({
        "logger": _YtLog(out),
        "outtmpl": {"default": str(out.folder / "%(title).160B [%(id)s].%(ext)s")},
        "restrictfilenames": True,
        "windowsfilenames": True,
        "progress_hooks": [progress],
        "postprocessor_hooks": [progress],
        "post_hooks": [out.success],
        "match_filter": lambda info, *, incomplete: (
            "Live broadcasts are not supported." if info.get("is_live") else None),
    })
    with YoutubeDL(options) as ydl:
        try:
            ydl.extract_info(url, download=True)
        except DownloadError as exc:
            if not out.error:
                out.report(str(exc))
            return out.error
    return "" if out.saved else "No matching files found with yt-dlp."


def download(modules, folder, url, media, limit, target, backend="GALLERY", ffmpeg=""):
    parts = urlsplit(url)
    if parts.scheme not in ("https", "http") or not parts.hostname or parts.username is not None:
        return "Enter a valid HTTP or HTTPS gallery link."
    out = _Output(target, folder, limit, media)
    gallery_dir = Path(modules)
    video_dir = gallery_dir.with_name(engine.VIDEO)
    try:
        with engine.session_lock:
            out.poll()
            if backend == "VIDEO" or engine.has_update(video_dir, engine.VIDEO):
                engine.current(video_dir, engine.VIDEO)
            if backend == "VIDEO":
                return _video_download(url, out, ffmpeg)
            return _gallery_download(gallery_dir, url, out, backend == "AUTO", ffmpeg)
    except _Finished:
        return ""
    except _SaveError as exc:
        return str(exc)


def _gallery_download(modules, url, out, use_video_fallback, ffmpeg):
    with engine.session_lock:
        pkg = engine.current(modules)
        cfg = pkg.config
        cfg.clear()
        cfg.setg("extractor", {
            "base-directory": str(out.folder), "directory": [], "parent-directory": False,
            "async": False, "timeout": 20, "retries": 2, "sleep-429": 5,
            "path-restrict": "windows", "postprocess": False,
            "ytdl": {"raw-options": _yt_options(ffmpeg)},
        })
        cfg.setg("downloader", {
            "progress": 0.0, "sleep-429": 5,
            "ytdl": {"enabled": True, "progress": 0.0, "raw-options": _yt_options(ffmpeg)},
        })
        cfg.setg("output", {"mode": "null"})
        cfg.setg("cache", {"file": ":memory:"})

        class GalleryJob(pkg.job.DownloadJob):
            def __init__(self, *args, **kwargs):
                super().__init__(*args, **kwargs)
                self.out = out

            def handle_url(self, link, data):
                out.poll()
                ext = data.get("extension") or ""
                if link.startswith("ytdl:") and out.media == "IMAGES":
                    return
                if ext and not out.matches(ext):
                    return
                super().handle_url(link, data)

            def handle_queue(self, link, data):
                out.poll()
                super().handle_queue(link, data)

        log = logging.getLogger()
        log.addHandler(out)
        try:
            try:
                job = GalleryJob(url)
            except pkg.exception.NoExtractorError:
                if use_video_fallback and out.media != "IMAGES":
                    return _video_download(url, out, ffmpeg)
                return "Unsupported link. Check the supported sites or update gallery-dl."
            code = job.run()
            if code:
                return out.error or f"gallery-dl stopped with error {code}."
            if not out.saved:
                return "No matching files found. Check the link and your media filter."
        except Exception:
            return out.error or "Could not read this gallery. Check the link or update gallery-dl."
        finally:
            log.removeHandler(out)
            cfg.clear()
        return ""
