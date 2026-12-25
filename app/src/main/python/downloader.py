"""Bridge gallery-dl's native job API to Android without running shell commands."""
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
        message = re.sub(r"https?://\S+", "the link", record.getMessage())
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
            self.target.progress(int(done), int(total or 0))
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
            raise _SaveError("Unexpected gallery-dl output path.")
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


def download(modules, folder, url, media, limit, target):
    parts = urlsplit(url)
    if parts.scheme not in ("https", "http") or not parts.hostname or parts.username is not None:
        return "Enter a valid HTTP or HTTPS gallery link."
    with engine.session_lock:
        pkg = engine.current(Path(modules))
        out = _Output(target, folder, limit, media)
        cfg = pkg.config
        cfg.clear()
        cfg.setg("extractor", {
            "base-directory": str(out.folder), "directory": [], "parent-directory": False,
            "async": False, "timeout": 20, "retries": 2, "sleep-429": 5,
            "path-restrict": "windows", "postprocess": False,
        })
        cfg.setg("downloader", {"progress": 0.0, "sleep-429": 5, "ytdl": {"enabled": False}})
        cfg.setg("output", {"mode": "null"})
        cfg.setg("cache", {"file": ":memory:"})

        class GalleryJob(pkg.job.DownloadJob):
            def __init__(self, *args, **kwargs):
                super().__init__(*args, **kwargs)
                self.out = out

            def handle_url(self, link, data):
                out.poll()
                ext = data.get("extension") or ""
                if ext and not out.matches(ext):
                    return
                super().handle_url(link, data)

            def handle_queue(self, link, data):
                out.poll()
                super().handle_queue(link, data)

        log = logging.getLogger()
        log.addHandler(out)
        try:
            out.poll()
            code = GalleryJob(url).run()
            if code:
                return out.error or f"gallery-dl stopped with error {code}."
            if not out.saved:
                return "No matching files found. Check the link and your media filter."
        except pkg.exception.NoExtractorError:
            return "Unsupported link. Check the list of supported sites or update gallery-dl."
        except _Finished:
            pass
        except _SaveError as exc:
            return str(exc)
        except Exception:
            return out.error or "Could not read this gallery. Check the link or update gallery-dl."
        finally:
            log.removeHandler(out)
            cfg.clear()
        return ""
