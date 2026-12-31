"""Read a bounded preview without downloading the selected media."""
import json
import logging
from itertools import islice
from pathlib import Path
from urllib.parse import urlsplit

import engine
from downloader import (
    IMAGES, VIDEOS, _Finished, _format_id, _gallery_config, _gallery_key, _http_url, _size,
    _video_selection, _yt_options, _stable_key,
)

PAGE_SIZE = 100


def _thumbnail(value):
    if _http_url(value) and len(value) <= 8192:
        return value
    return ""


def _label(value, fallback=""):
    return str(value or fallback)[:240]


def _revision(info):
    """Compare stable metadata without persisting raw descriptions or signed links."""
    keys = ("width", "height", "filesize", "duration", "timestamp", "modified_timestamp",
            "upload_date", "date", "uploader", "creator", "extension", "description")
    fields = {key: str(info[key])[:4096] for key in keys
              if info.get(key) is not None and isinstance(info[key], (str, int, float))}
    return _stable_key("r", fields) if fields else ""


def _formats(info):
    formats = {}
    for item in reversed(info.get("formats") or [info]):
        identifier = item.get("format_id")
        if not _format_id(identifier) or item.get("has_drm") or item.get("ext") == "mhtml":
            continue
        video, audio = item.get("vcodec"), item.get("acodec")
        if video == "none" and audio == "none":
            continue
        kind = "AUDIO" if video == "none" else "VIDEO" if audio == "none" else "MUXED"
        quality = (item.get("resolution") or item.get("format_note")
                   or (f"{item['height']}p" if item.get("height") else "Video"))
        if kind == "AUDIO":
            bitrate = _size(item.get("abr") or item.get("tbr"))
            quality = f"Audio · {bitrate} kbps" if bitrate else "Audio"
        formats.setdefault(identifier, {
            "id": identifier, "kind": kind, "label": _label(quality),
            "container": _label(item.get("ext")).upper(),
            "codecs": " / ".join(_label(codec) for codec in (video, audio) if codec and codec != "none"),
            "language": _label(item.get("language")),
            "size": _size(item.get("filesize") or item.get("filesize_approx")),
            "estimate": not bool(item.get("filesize")), "fps": _size(item.get("fps")),
        })
        if len(formats) == PAGE_SIZE:
            break
    return list(formats.values())


def _gallery(pkg, url, media, control, ffmpeg):
    state = {"kind": "gallery", "title": "", "entries": []}
    seen = set()

    class ListGallery(pkg.job.DownloadJob):
        def handle_directory(self, data):
            if not state["title"]:
                state["title"] = _label(data.get("title") or data.get("gallery_title"))

        def handle_url(self, link, data):
            if control.cancelled():
                raise _Finished()
            ext = str(data.get("extension") or "").lower()
            if (media == "IMAGES" and (link.startswith("ytdl:") or ext and ext not in IMAGES)
                    or media == "VIDEOS" and ext and ext not in VIDEOS):
                return
            if self.extractor.category == "directlink" and ext in VIDEOS:
                state["direct_video"] = True
            key = _gallery_key(pkg, self.extractor, link, data)
            if key in seen:
                return
            if len(state["entries"]) == PAGE_SIZE:
                state["limited"] = True
                raise _Finished()
            seen.add(key)
            name = data.get("filename") or data.get("title") or Path(urlsplit(link).path).stem
            thumbnail = data.get("thumbnail") or data.get("thumbnail_url")
            if not thumbnail and ext in IMAGES:
                thumbnail = link
            state["entries"].append({
                "key": key, "title": _label(name, f"Item {len(seen)}"),
                "detail": ext.upper(), "thumbnail": _thumbnail(thumbnail), "revision": _revision(data),
            })

        def handle_queue(self, link, data):
            if control.cancelled():
                raise _Finished()
            super().handle_queue(link, data)

    with _gallery_config(pkg, ffmpeg):
        try:
            job = ListGallery(url)
        except pkg.exception.NoExtractorError:
            return None
        try:
            status = job.run()
        except _Finished:
            status = 0
        if not state["entries"]:
            return {"error": "Couldn’t list this gallery." if status else "No matching files found."}
    state["title"] = state["title"] or urlsplit(url).hostname
    return state


class _PreviewLogger:
    def __init__(self, control):
        self.control = control

    def debug(self, _):
        if self.control.cancelled():
            raise _Finished()

    warning = error = debug


def _video(url, control, ffmpeg, settings):
    from yt_dlp import YoutubeDL
    from yt_dlp.utils import DownloadError

    options = _yt_options(ffmpeg, {**settings, "stream": None})
    options.update({
        "logger": _PreviewLogger(control),
        "extract_flat": "in_playlist", "lazy_playlist": True, "playlistend": PAGE_SIZE + 1,
        "ignore_no_formats_error": True,
    })
    with YoutubeDL(options) as ydl:
        try:
            info = ydl.extract_info(url, download=False)
            if not info:
                return {"error": "Couldn’t load information for this link."}
            state = {
                "kind": "video", "title": _label(info.get("title"), urlsplit(url).hostname),
                "revision": _revision(info),
                "thumbnail": _thumbnail(info.get("thumbnail")),
                "uploader": _label(info.get("uploader") or info.get("channel")),
                "duration": int(info.get("duration") or 0),
                "languages": sorted((info.get("subtitles") or {}).keys()),
            }
            if "entries" in info:
                available = list(islice(info.get("entries") or (), PAGE_SIZE + 1))
                items = {}
                for entry in available[:PAGE_SIZE]:
                    if not isinstance(entry, dict) or not entry.get("id") or "entries" in entry:
                        continue
                    key = _video_selection(entry)
                    items[key] = {
                        "key": key, "title": _label(entry.get("title"), f"Video {len(items) + 1}"),
                        "thumbnail": _thumbnail(entry.get("thumbnail")),
                        "revision": _revision(entry),
                    }
                state["kind"] = "playlist"
                state["entries"] = list(items.values())
                state["limited"] = len(available) > PAGE_SIZE
            else:
                state["formats"] = _formats(info)
                streams = info.get("requested_formats") or [info]
                sizes = [stream.get("filesize") or stream.get("filesize_approx") for stream in streams]
                if all(sizes):
                    state["size"] = sum(sizes)
            return state
        except DownloadError:
            return {"error": "Couldn’t load a video preview. Check the link or update yt-dlp."}


def inspect(modules, url, backend, media, control, ffmpeg, settings="{}",
            cyberdrop_endpoint="", cyberdrop_token=""):
    if not _http_url(url):
        return json.dumps({"error": "Enter a valid HTTP or HTTPS link."})
    try:
        if control.cancelled():
            return "{}"
        if backend == "STREAMLINK":
            with engine.streamlink_session(Path(modules)):
                import streamlink_bridge

                return json.dumps(streamlink_bridge.inspect(url, control, ffmpeg, json.loads(settings)))
        if backend == "CYBERDROP":
            import cyberdrop_bridge

            return json.dumps(cyberdrop_bridge.preview(url, media, control, cyberdrop_endpoint, cyberdrop_token))
        with engine.session_lock:
            if control.cancelled():
                return "{}"
            gallery = None
            if backend != "VIDEO":
                gallery = _gallery(engine.current(Path(modules)), url, media, control, ffmpeg)
                inspect_direct_video = backend == "AUTO" and gallery and gallery.get("direct_video")
                if gallery is not None and not inspect_direct_video:
                    return json.dumps(gallery)
                if backend == "GALLERY" or media == "IMAGES":
                    return json.dumps({"error": "No gallery-dl extractor matched this link."})
            engine.current(Path(modules).with_name(engine.VIDEO), engine.VIDEO)
            video = _video(url, control, ffmpeg, json.loads(settings))
            return json.dumps(gallery if backend == "AUTO" and gallery and video.get("error") else video)
    except _Finished:
        return "{}"
    except Exception:
        if backend != "CYBERDROP":
            logging.getLogger(__name__).debug("Could not preview the media", exc_info=True)
        return json.dumps({"error": "Couldn’t preview this link. Check your connection and engine version."})
