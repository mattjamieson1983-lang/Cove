"""Bridge the download engines to Android."""
from contextlib import contextmanager
import hashlib
import json
import logging
from pathlib import Path
import re
import time
from urllib.parse import urlsplit
from zipfile import ZIP_STORED, ZipFile

import engine
import resume
import aria2_bridge

IMAGES = set("jpg jpeg jpe png webp gif avif heic heif bmp svg tif tiff jxl".split())
VIDEOS = set("mp4 webm mov mkv avi m4v mpg mpeg ogv ts flv".split())


# gallery-dl catches Exception to handle site and network errors. Exit all nested
# jobs on cancellation or reaching the user limit, still running their finally blocks.
class _Finished(BaseException):
    pass


class _SaveError(BaseException):
    pass


class _Output(logging.Handler):
    def __init__(self, target, folder, limit, media, settings, partials, aria2, aria2_cache):
        super().__init__(logging.ERROR)
        self.target = target
        self.folder = Path(folder).resolve()
        self.limit = limit
        self.media = media
        self.settings = settings
        self.partials = Path(partials) if partials else None
        self.aria2 = aria2
        self.aria2_cache = aria2_cache
        self.selected = set(settings.get("selected", []))
        self.saved = 0
        self.skipped = 0
        self.checked = {}
        self.key = ""
        self.comic = None
        self.error = ""
        self.last = 0
        self.storage_total = None
        self.storage_at = 0

    def metadata(self, data, engine_name):
        callback = getattr(self.target, "metadata", None)
        if callback is None:
            return
        def value(*keys, limit=500):
            for key in keys:
                item = data.get(key)
                if isinstance(item, dict):
                    item = item.get("name") or item.get("username")
                if isinstance(item, (tuple, list)):
                    item = ", ".join(str(k) for k in item[:50] if isinstance(k, str))
                if isinstance(item, (str, int, float)) and item:
                    return str(item)[:limit]
            return ""
        callback(json.dumps({
            "engine": engine_name, "title": value("title", "filename"),
            "creator": value("uploader", "author", "artist", "user", "username", "channel"),
            "description": value("description", "caption", "content", "text", limit=12000),
            "tags": value("tags"), "published": value("upload_date", "release_date", "timestamp"),
            "codec": value("vcodec", "acodec"), "collection": value("playlist_title", "album"),
        }))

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
        self.storage_total = None
        self.storage_at = 0
        self.target.progress(0, 0)

    def progress(self, total, done, speed):
        now = time.monotonic()
        if now - self.last >= .25:
            self.poll()
            total, done = _size(total), _size(done)
            if total != self.storage_total or done >= self.storage_at + 32 * 1024 * 1024:
                self.ensure_space(max(0, total - done), total)
                self.storage_total, self.storage_at = total, done
            self.target.progress(int(done or 0), int(total or 0))
            self.last = now

    def skip(self, path):
        self.poll()

    def matches(self, ext):
        return (self.media == "ALL" or
                ext.lower() in (IMAGES if self.media == "IMAGES" else VIDEOS))

    def accepts(self, key):
        return not self.selected or key in self.selected

    def already_saved(self, key):
        self.poll()
        if key not in self.checked:
            self.checked[key] = self.target.shouldSkip(key)
            if self.checked[key]:
                self.skipped += 1
        return self.checked[key]

    def publish(self, paths, key):
        self.ensure_space(0, sum(path.stat().st_size for path in paths))
        try:
            self.target.save(json.dumps([str(path) for path in paths]), key)
        except Exception as exc:
            raise _SaveError("Could not save the file. Check available storage and folder access.") from exc
        for path in paths:
            path.unlink()

    def success(self, path, key=None, subtitles=()):
        self.poll()
        source = Path(path).resolve()
        if source.parent != self.folder or not source.is_file():
            raise _SaveError("Unexpected download output path.")
        if not self.matches(source.suffix[1:]) and not _audio_only(self.settings):
            source.unlink()
            return
        if self.comic is not None:
            self.comic.write(source, f"{self.saved + 1:06d}{source.suffix.lower()}")
            source.unlink()
        else:
            files = [source]
            for subtitle in subtitles:
                sidecar = Path(subtitle).resolve()
                if sidecar.parent != self.folder or not sidecar.is_file():
                    raise _SaveError("Could not find a downloaded subtitle.")
                if sidecar not in files:
                    files.append(sidecar)
            self.publish(files, key or self.key)
        self.saved += 1
        if self.limit and self.saved >= self.limit:
            raise _Finished()

    def ensure_space(self, incoming, published, merge_extra=0):
        self.poll()
        issue = self.target.storageIssue(_size(incoming), _size(published), _size(merge_extra))
        if issue:
            raise _SaveError(str(issue))

def _size(value):
    return int(value) if isinstance(value, (int, float)) and 0 < value <= resume.MAX_SIZE else 0


def _audio_only(settings):
    stream = settings.get("stream")
    return stream.get("kind") == "AUDIO" if stream else settings.get("quality") == "AUDIO"


def _format_id(value):
    return isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,112}", value)


def _stable_key(prefix, *parts):
    encoded = json.dumps(parts, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    return prefix + hashlib.sha256(encoded).hexdigest()


def _gallery_key(pkg, extractor, link, data):
    template = extractor.archive_fmt
    if template and extractor.category != "directlink":
        try:
            missing = "__cove_missing_identity__"
            identity = pkg.job.formatter.parse(template, missing).format_map(data)
            if missing not in identity and identity.strip(" _-./"):
                return _stable_key("g", extractor.category, identity)
        except (KeyError, TypeError, ValueError, AttributeError):
            pass
    return _stable_key("g", extractor.category, link)


def _video_selection(info):
    return _stable_key("v", str(info.get("id") or ""))


def _video_key(info, settings):
    fields = [info.get("extractor_key") or info.get("extractor"),
              str(info.get("id") or info.get("webpage_url") or ""),
              settings.get("quality", "BEST"), settings.get("subtitles", "")]
    if stream := settings.get("stream"):
        fields.extend((stream.get("id"), stream.get("kind")))
    return _stable_key("y", *fields)


def _yt_options(ffmpeg, settings=None):
    settings = settings or {}
    quality = settings.get("quality", "BEST")
    height = {"HD": 1080, "SD": 720}.get(quality)
    selector = "bestvideo+bestaudio/best" if ffmpeg else "best"
    if quality == "AUDIO":
        selector = "bestaudio/best" if ffmpeg else "bestaudio"
    elif height:
        cap = f"[height<=?{height}]"
        selector = f"bestvideo{cap}+bestaudio/best{cap}" if ffmpeg else f"best{cap}"
    stream = settings.get("stream")
    if stream:
        identifier = stream.get("id")
        if not _format_id(identifier):
            raise _SaveError("Choose a format again in Preview.")
        selector = f'best*[format_id="{identifier}"]'
        if stream.get("kind") == "VIDEO" and ffmpeg:
            selector = f"{selector}+bestaudio/{selector}"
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
        "format": selector,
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
    if out.media == "IMAGES" or out.settings.get("cbz"):
        return "Use gallery-dl to download images."

    from yt_dlp import YoutubeDL
    from yt_dlp.postprocessor.common import PostProcessor
    from yt_dlp.postprocessor.ffmpeg import FFmpegPostProcessor
    from yt_dlp.utils import DownloadError, PostProcessingError

    def progress(event):
        if event["status"] == "downloading":
            out.progress(event.get("total_bytes") or event.get("total_bytes_estimate"),
                         event.get("downloaded_bytes"), None)
        out.poll()

    def match(info, *, incomplete):
        out.poll()
        if info.get("is_live"):
            return "Live broadcasts are not supported."
        if incomplete:
            return None
        if not out.accepts(_video_selection(info)):
            return "Not selected."
        if out.already_saved(_video_key(info, out.settings)):
            return "Already saved."
        return None

    class Publish(PostProcessor):
        def run(self, info):
            path = Path(info["filepath"])
            if _audio_only(out.settings) and info.get("vcodec") != "none":
                out.poll()
                # Use a container the bundled FFmpeg can mux without an encoder.
                audio = path.with_name(f"{path.stem}.audio.mka")
                try:
                    FFmpegPostProcessor(self._downloader).run_ffmpeg(
                        str(path), str(audio), ["-map", "0:a:0", "-c:a", "copy", "-vn"])
                except PostProcessingError as exc:
                    raise _SaveError("Could not extract the original audio track.") from exc
                path.unlink()
                path = audio
            subtitles = [sub["filepath"] for sub in (info.get("requested_subtitles") or {}).values()
                         if sub.get("filepath")]
            out.metadata(info, "yt-dlp")
            if out.settings.get("archiveMode"):
                for thumb in reversed(info.get("thumbnails") or ()):
                    if thumb.get("filepath") and Path(thumb["filepath"]).is_file():
                        subtitles.append(thumb["filepath"])
                        break
            out.success(path, _video_key(info, out.settings), subtitles)
            return [], info

    class Preflight(PostProcessor):
        def run(self, info):
            streams = info.get("requested_formats") or [info]
            size = sum(_size(item.get("filesize") or item.get("filesize_approx")) for item in streams)
            extra = size if len(streams) > 1 or (_audio_only(out.settings) and info.get("vcodec") != "none") else 0
            out.ensure_space(size, size, extra)
            return [], info

    languages = out.settings.get("subtitles", "").split(",")
    languages = [re.escape(lang.strip()) for lang in languages if re.fullmatch(r"[\w-]{1,24}", lang.strip())]
    options = _yt_options(ffmpeg, out.settings)
    options.update({
        "logger": _YtLog(out),
        "outtmpl": {"default": str(out.folder / "%(title).160B [%(id)s].%(ext)s")},
        "restrictfilenames": True,
        "windowsfilenames": True,
        "progress_hooks": [progress],
        "postprocessor_hooks": [progress],
        "match_filter": match,
        "writethumbnail": bool(out.settings.get("archiveMode")),
        "writesubtitles": bool(languages) or bool(out.settings.get("archiveMode")),
        "subtitleslangs": languages or (["all", "-live_chat"] if out.settings.get("archiveMode") else []),
        "subtitlesformat": "vtt/srt/best",
    })
    with YoutubeDL(options) as ydl:
        if out.settings.get("aria2") and (libraries := aria2_bridge.prepare(out.aria2, out.aria2_cache)):
            aria2_bridge.attach(ydl, out, out.aria2, libraries)
        ydl.add_post_processor(Preflight(ydl), "before_dl")
        ydl.add_post_processor(Publish(ydl), "after_move")
        try:
            ydl.extract_info(url, download=True)
        except DownloadError as exc:
            if out.settings.get("stream") and "format is not available" in str(exc).lower():
                return "This format is no longer available. Open Preview to choose another."
            if not out.error:
                out.report(str(exc))
            return out.error
    return "" if out.saved or out.skipped else "No matching files found with yt-dlp."


def _http_url(url):
    if not isinstance(url, str):
        return False
    try:
        parts = urlsplit(url)
        return parts.scheme in ("https", "http") and bool(parts.hostname) and parts.username is None
    except ValueError:
        return False


def download(modules, folder, url, media, limit, target, backend="GALLERY", ffmpeg="",
             settings="{}", partials="", aria2="", aria2_cache="",
             cyberdrop_endpoint="", cyberdrop_token=""):
    if not _http_url(url):
        return "Enter a valid HTTP or HTTPS gallery link."
    settings = json.loads(settings)
    comic = bool(settings.get("cbz"))
    out = _Output(target, folder, limit, "IMAGES" if comic else media, settings, partials, aria2, aria2_cache)
    gallery_dir = Path(modules)
    video_dir = gallery_dir.with_name(engine.VIDEO)
    try:
        if backend == "STREAMLINK":
            with engine.streamlink_session(Path(modules)):
                import streamlink_bridge

                return streamlink_bridge.download(url, out, ffmpeg)
        if backend == "CYBERDROP":
            import cyberdrop_bridge

            if comic:
                return _comic_download(url, out, lambda: cyberdrop_bridge.download(
                    url, out, cyberdrop_endpoint, cyberdrop_token))
            return cyberdrop_bridge.download(url, out, cyberdrop_endpoint, cyberdrop_token)
        with engine.session_lock:
            out.poll()
            if backend == "VIDEO" or engine.has_update(video_dir, engine.VIDEO):
                engine.current(video_dir, engine.VIDEO)
            if backend == "VIDEO":
                return _video_download(url, out, ffmpeg)
            if comic:
                return _comic_download(url, out, lambda: _gallery_download(gallery_dir, url, out, False, ffmpeg))
            return _gallery_download(gallery_dir, url, out, backend == "AUTO", ffmpeg)
    except _Finished:
        return ""
    except _SaveError as exc:
        return str(exc)


@contextmanager
def _gallery_config(pkg, ffmpeg, folder=None):
    cfg = pkg.config
    cfg.clear()
    options = _yt_options(ffmpeg)
    configuration = {
        "directory": [], "parent-directory": False, "async": False, "timeout": 20,
        "retries": 2, "sleep-429": 5, "path-restrict": "windows", "postprocess": False,
        "ytdl": {"raw-options": options},
    }
    if folder is not None:
        configuration["base-directory"] = str(folder)
    cfg.setg("extractor", configuration)
    cfg.setg("downloader", {
        "progress": 0.0, "sleep-429": 5,
        "ytdl": {"enabled": True, "progress": 0.0, "raw-options": options},
    })
    cfg.setg("output", {"mode": "null"})
    cfg.setg("cache", {"file": ":memory:"})
    try:
        yield
    finally:
        cfg.clear()


def _comic_download(url, out, collect):
    key = _stable_key("c", url, sorted(out.selected), out.limit)
    if out.already_saved(key):
        return ""
    host = re.sub(r"[^a-zA-Z0-9._-]", "_", urlsplit(url).hostname)[:72]
    path = out.folder / f"{host}-{key[1:9]}.cbz"
    with ZipFile(path, "w", ZIP_STORED) as comic:
        out.comic = comic
        try:
            error = collect()
        except _Finished:
            out.poll()
            error = ""
    if not error and out.saved:
        out.poll()
        out.publish([path], key)
    return error


def _gallery_download(modules, url, out, use_video_fallback, ffmpeg):
    pkg = engine.current(modules)
    with _gallery_config(pkg, ffmpeg, out.folder):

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
                if self.pathfmt is None:
                    self.initialize(data)
                key = _gallery_key(pkg, self.extractor, link, data)
                if not out.accepts(key):
                    return
                if out.comic is None and out.already_saved(key):
                    return
                if size := _size(data.get("filesize")):
                    out.ensure_space(size, size)
                out.key = key
                out.metadata(data, "gallery-dl")
                super().handle_url(link, data)

            def handle_queue(self, link, data):
                out.poll()
                super().handle_queue(link, data)

            def download(self, link):
                if (out.partials is None or out.comic is not None or
                        self.extractor.category != "directlink" or not _http_url(link)):
                    return super().download(link)
                self.pathfmt.fix_extension()
                path = Path(self.pathfmt.realpath).resolve()
                if path.parent != out.folder:
                    return super().download(link)
                from requests.exceptions import RequestException
                try:
                    out.start(path)
                    if resume.download(self.extractor.session, link,
                            self.pathfmt.kwdict.get("_http_headers") or {}, out.partials, path, out):
                        return True
                except (OSError, RequestException) as exc:
                    if isinstance(exc, OSError) and exc.errno == 28:
                        raise _SaveError("Temporary storage is full. Free up space and retry.") from exc
                    raise _SaveError("Direct download interrupted. Retry to continue.") from exc
                return super().download(link)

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
            if not out.saved and not out.skipped:
                return "No matching files found. Check the link and your media filter."
        except Exception:
            return out.error or "Could not read this gallery. Check the link or update gallery-dl."
        finally:
            log.removeHandler(out)
        return ""
