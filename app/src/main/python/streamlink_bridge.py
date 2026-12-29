"""Resolve and save Streamlink media through Cove's transfer callbacks."""
from contextlib import contextmanager, suppress
from datetime import datetime, timezone
from errno import ENXIO
import hashlib
import json
import os
from pathlib import Path
from queue import Empty, Full, Queue
import re
import subprocess
from threading import Event, Thread
import time
from urllib.parse import unquote, urlsplit
from uuid import uuid4


CHUNK_SIZE = 128 * 1024
SPACE_INTERVAL = 4 * 1024 * 1024
STREAM_TIMEOUT = 20
PLAYLIST_LIMIT = 2 * 1024 * 1024
MAX_RECORD_SECONDS = 6 * 60 * 60
DIRECT_EXTENSIONS = frozenset("aac flac flv m4a m4v mkv mov mp3 mp4 ogg opus ts wav webm".split())
AUDIO_EXTENSIONS = frozenset("aac flac m4a mp3 ogg opus wav".split())
ALIASES = frozenset(("best", "worst", "best-unfiltered", "worst-unfiltered"))


class StreamlinkFailure(Exception):
    """An error that can be displayed without leaking source credentials."""


def _link(url):
    parts = urlsplit(url)
    if (parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None
            or len(url) > 8192 or any(character.isspace() for character in url)):
        raise StreamlinkFailure("Enter a valid HTTP or HTTPS link.")
    return parts


@contextmanager
def _session(ffmpeg, seconds=0):
    try:
        from streamlink import Streamlink
    except ImportError as exc:
        raise StreamlinkFailure("Streamlink is unavailable in this Cove build.") from exc

    session = Streamlink({
        "http-timeout": STREAM_TIMEOUT,
        "stream-timeout": STREAM_TIMEOUT,
        "stream-segment-timeout": STREAM_TIMEOUT,
        "stream-segment-attempts": 2,
        "stream-segmented-duration": seconds,
        "ringbuffer-size": 4 * 1024 * 1024,
        "webbrowser": False,
        "no-plugin-cache": True,
        "stream-passthrough-encrypted": False,
        "ffmpeg-ffmpeg": ffmpeg or "/cove-no-ffmpeg",
        "ffmpeg-no-validation": bool(ffmpeg),
        "ffmpeg-loglevel": "error",
    })
    # A remote manifest may reference other resources. Do not let it read local files.
    file_adapter = session.http.adapters.pop("file://", None)
    if file_adapter is not None:
        file_adapter.close()
    with session.http:
        yield session


def _resolve(session, url, parts):
    from streamlink.exceptions import NoPluginError
    from streamlink.stream.http import HTTPStream

    extension = Path(parts.path).suffix[1:].lower()
    title = unquote(Path(parts.path).stem) or parts.hostname
    try:
        name, plugin_type, resolved = session.resolve_url(url, follow_redirect=extension not in DIRECT_EXTENSIONS)
    except NoPluginError as exc:
        if extension not in DIRECT_EXTENSIONS:
            raise StreamlinkFailure("Streamlink has no plugin for this link.") from exc
        body = HTTPStream(session, url)
        return {"source": body, "best": body}, {"title": title}, "http"

    _link(resolved)
    plugin = plugin_type(session, resolved)
    streams = plugin.streams(stream_types=["hls", "hls-multi", "dash", "http", "muxed-stream"])
    streams = {label: stream for label, stream in streams.items()
               if re.fullmatch(r"[A-Za-z0-9_.+\-]{1,112}", label)}
    if not streams:
        raise StreamlinkFailure("Streamlink found no accessible streams for this link.")
    metadata = dict(plugin.get_metadata())
    metadata["title"] = metadata.get("title") or title
    return streams, metadata, name


def _kind(name, stream):
    from streamlink.stream.dash.dash import DASHStream
    from streamlink.stream.http import HTTPStream

    if isinstance(stream, DASHStream):
        if stream.video_representation is None:
            return "AUDIO"
        if stream.audio_representation is None:
            return "VIDEO"
    if name.startswith("audio") or re.fullmatch(r"a\d+k(_alt\d*)?", name):
        return "AUDIO"
    if type(stream) is HTTPStream and Path(urlsplit(stream.url).path).suffix[1:].lower() in AUDIO_EXTENSIONS:
        return "AUDIO"
    return "MUXED"


def _formats(streams):
    from streamlink.stream.dash.dash import DASHStream

    formats = []
    for name, stream in reversed(streams.items()):
        if name in ALIASES:
            continue
        kind = _kind(name, stream)
        info = {"id": name, "kind": kind, "label": name.replace("_", " "),
                "container": stream.shortname().split("-")[0].upper()}
        if isinstance(stream, DASHStream):
            video = stream.video_representation
            audio = stream.audio_representation
            info["codecs"] = " / ".join(rep.codecs for rep in (video, audio) if rep and rep.codecs)
            if audio and audio.lang:
                info["language"] = audio.lang
        formats.append(info)
        if len(formats) == 100:
            break
    return formats


def _select(streams, settings):
    if choice := (settings.get("stream") or {}).get("id"):
        if choice not in streams:
            raise StreamlinkFailure("That stream quality is unavailable. Choose another in Preview.")
        return choice, streams[choice]

    available = [(name, stream) for name, stream in streams.items() if name not in ALIASES]
    default = streams.get("best") or next(reversed(streams.values()))
    name = next((name for name, stream in reversed(available) if stream is default), "best")
    quality = settings.get("quality", "BEST")
    if quality == "AUDIO":
        for audio_name, stream in reversed(available):
            if _kind(audio_name, stream) == "AUDIO":
                return audio_name, stream
    elif cap := {"HD": 1080, "SD": 720}.get(quality):
        videos = [(int(match[1]), label, stream) for label, stream in available
                  if (match := re.match(r"^(\d{2,4})p", label))]
        if videos:
            for height, label, stream in reversed(videos):
                if height <= cap:
                    return label, stream
            raise StreamlinkFailure("No Streamlink quality matches that resolution limit.")
    return name, default


def _live(stream, cancelled):
    from streamlink.exceptions import PluginError
    from streamlink.stream.dash.dash import DASHStream
    from streamlink.stream.hls import HLSStream, MuxedHLSStream, parse_m3u8
    from streamlink.stream.http import HTTPStream

    if isinstance(stream, DASHStream):
        return stream.mpd.type == "dynamic", 0
    if isinstance(stream, MuxedHLSStream):
        stream = stream.substreams[0]
    if isinstance(stream, HLSStream):
        try:
            chunks = bytearray()
            request = {key: value for key, value in stream.args.items() if key not in ("url", "stream", "method")}
            with stream.session.http.get(stream.args["url"], stream=True, **request) as response:
                for chunk in response.iter_content(CHUNK_SIZE):
                    if cancelled() or len(chunks) + len(chunk) > PLAYLIST_LIMIT:
                        return None, 0
                    chunks.extend(chunk)
                playlist = parse_m3u8(chunks.decode("utf-8-sig"), base_uri=response.url)
            if playlist.is_master:
                return None, 0
            if not playlist.is_endlist:
                return True, 0
            return False, round(sum(segment.duration for segment in playlist.segments))
        except (OSError, ValueError, PluginError):
            return None, 0
    if type(stream) is HTTPStream:
        return False, 0
    return None, 0


def inspect(url, control, ffmpeg, settings=None):
    try:
        parts = _link(url)
        if control.cancelled():
            return {}
        with _session(ffmpeg) as session:
            streams, metadata, _ = _resolve(session, url, parts)
            if control.cancelled():
                return {}
            _, stream = _select(streams, {**(settings or {}), "stream": None, "quality": "BEST"})
            live, duration = _live(stream, control.cancelled)
            if control.cancelled():
                return {}
            return {"kind": "video", "title": str(metadata["title"])[:240],
                    "uploader": str(metadata.get("author") or "")[:240], "formats": _formats(streams),
                    "live": live is True, "duration": duration}
    except StreamlinkFailure as exc:
        return {} if control.cancelled() else {"error": str(exc)}
    except Exception:
        return {} if control.cancelled() else {"error": "Streamlink couldn’t preview this link."}


def _read_chunks(source, chunks, shutdown):
    while not shutdown.is_set():
        try:
            item = source.read(CHUNK_SIZE)
        except Exception as exc:
            item = exc
        while not shutdown.is_set():
            try:
                chunks.put(item, timeout=.25)
                break
            except Full:
                pass
        if not item or isinstance(item, Exception):
            return


def _copy_to_fifo(muxer, source, pipe):
    try:
        # A blocking FIFO open can wait forever if FFmpeg stops before opening this input.
        while not muxer.stopping.is_set() and muxer.process.poll() is None:
            try:
                descriptor = os.open(pipe.path, os.O_WRONLY | os.O_NONBLOCK)
                break
            except OSError as exc:
                if exc.errno != ENXIO:
                    muxer.process.terminate()
                    raise
                muxer.stopping.wait(.05)
        else:
            return
        with os.fdopen(descriptor, "wb") as output:
            os.set_blocking(output.fileno(), True)
            while not muxer.stopping.is_set():
                data = source.read(8192)
                if not data:
                    break
                output.write(data)
                output.flush()
    except (OSError, ValueError):
        pass
    finally:
        pipe.close()


def _open_mux(session, tracks, options):
    from streamlink.stream.ffmpegmux import FFMPEGMuxer

    class CoveMuxer(FFMPEGMuxer):
        copy_to_pipe = staticmethod(_copy_to_fifo)

        def open(self):
            self.stopping = Event()
            try:
                self.process = subprocess.Popen(self._cmd, stdout=subprocess.PIPE,
                                                stdin=subprocess.DEVNULL, stderr=self.errorlog)
                for worker in self.pipe_threads:
                    worker.name = "Cove Streamlink mux writer"
                    worker.daemon = True
                    worker.start()
            except OSError as exc:
                self.close()
                raise StreamlinkFailure("Cove couldn’t start FFmpeg to combine the stream tracks.") from exc
            except BaseException:
                self.close()
                raise
            return self

        def close(self):
            if self.closed:
                return
            self.stopping.set()
            if self.process is None:
                for track in self.streams:
                    with suppress(OSError, ValueError):
                        track.close()
            try:
                super().close()
            finally:
                for pipe in self.pipes:
                    pipe.close()
                if self.process is not None:
                    self.process.wait()

    try:
        muxer = CoveMuxer(session, *tracks, **options)
    except BaseException:
        for track in tracks:
            with suppress(OSError, ValueError):
                track.close()
        raise
    return muxer.open()


def _open_stream(stream):
    from streamlink.stream.dash.dash import DASHStream, now
    from streamlink.stream.ffmpegmux import MuxedStream

    if os.name == "posix" and isinstance(stream, DASHStream) and stream.video_representation and stream.audio_representation:
        tracks = []
        timestamp = now()
        try:
            for name, representation in (("video", stream.video_representation), ("audio", stream.audio_representation)):
                track = stream.__reader__(stream, representation, timestamp, name=name)
                tracks.append(track)
                track.open()
        except BaseException:
            for track in tracks:
                with suppress(OSError, ValueError):
                    track.close()
            raise
        return _open_mux(stream.session, tracks, {"copyts": True})
    if os.name == "posix" and isinstance(stream, MuxedStream):
        tracks = stream._open_streams()
        return _open_mux(stream.session, tracks, stream.options)
    return stream.open()


def _write(stream, path, out, seconds, stop):
    source = _open_stream(stream)
    chunks = Queue(maxsize=2)
    shutdown = Event()
    worker = Thread(target=_read_chunks, args=(source, chunks, shutdown), daemon=True)
    received = 0
    first = b""
    next_check = 0
    deadline = None
    try:
        out.start(path)
        worker.start()
        with path.open("xb") as file:
            while True:
                out.poll()
                if stop() or deadline is not None and time.monotonic() >= deadline:
                    break
                try:
                    chunk = chunks.get(timeout=.25)
                except Empty:
                    continue
                if isinstance(chunk, Exception):
                    raise chunk
                if not chunk:
                    break
                if not received:
                    first = chunk[:4096]
                    if re.match(rb"\s*<(?:!doctype|html|\?xml)", first, re.IGNORECASE):
                        raise StreamlinkFailure("The server returned a page in place of a media stream.")
                    if seconds:
                        deadline = time.monotonic() + seconds
                if received + len(chunk) >= next_check:
                    out.ensure_space(SPACE_INTERVAL, received + SPACE_INTERVAL)
                    next_check = received + SPACE_INTERVAL
                file.write(chunk)
                received += len(chunk)
                out.progress(0, received, None)
    finally:
        shutdown.set()
        with suppress(OSError):
            source.close()
        # Streamlink closes muxed readers and stdout, but leaves FFmpeg's stdin open.
        if process := getattr(source, "process", None):
            if process.stdin is not None:
                with suppress(OSError):
                    process.stdin.close()
            with suppress(subprocess.TimeoutExpired):
                process.wait(timeout=1)
        if worker.ident is not None:
            worker.join(timeout=1)
    return first, received


def _extension(stream, first, audio):
    hint = Path(urlsplit(getattr(stream, "url", "")).path).suffix[1:].lower()
    if first[:4] == b"\x1a\x45\xdf\xa3":
        return "webm" if hint == "webm" else "mka" if audio else "mkv"
    if first[4:8] in (b"ftyp", b"styp", b"moof", b"moov"):
        return "m4a" if audio else "mp4"
    if len(first) >= 189 and first[0] == first[188] == 0x47:
        return "ts"
    if first.startswith(b"FLV"):
        return "flv"
    if first.startswith(b"OggS"):
        return "opus" if hint == "opus" else "ogg"
    if first.startswith(b"fLaC"):
        return "flac"
    if hint in DIRECT_EXTENSIONS:
        return hint
    if stream.shortname() in ("hls", "hls-multi"):
        return "ts"
    if stream.shortname() == "dash":
        return "m4a" if audio else "mp4"
    return "mka" if audio else "mkv"


def _audio_file(ffmpeg, source, target, size, out):
    if not ffmpeg:
        raise StreamlinkFailure("Streamlink needs FFmpeg to extract audio from this stream.")
    out.ensure_space(0, size, size)
    try:
        with subprocess.Popen([ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-i", str(source),
                               "-map", "0:a:0", "-c:a", "copy", "-vn", str(target)],
                              stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as task:
            try:
                while task.poll() is None:
                    out.poll()
                    time.sleep(.1)
            finally:
                if task.poll() is None:
                    task.kill()
            if task.returncode:
                raise StreamlinkFailure("Streamlink couldn’t extract an audio track from this stream.")
    except OSError as exc:
        raise StreamlinkFailure("Cove couldn’t run FFmpeg to save the audio track.") from exc


def _safe_title(title):
    cleaned = re.sub(r"[^\w().-]+", " ", str(title)).strip(" .")
    return cleaned.encode("utf-8")[:142].decode("utf-8", "ignore").strip(" .") or "Stream"


def download(url, out, ffmpeg):
    try:
        return _download(url, out, ffmpeg)
    except StreamlinkFailure as exc:
        return str(exc)
    except Exception:
        return "Streamlink couldn’t download this stream. Check the link and network connection."


def _download(url, out, ffmpeg):
    if out.media == "IMAGES" or out.settings.get("cbz"):
        return "Use gallery-dl to download images."
    parts = _link(url)
    recording = out.settings.get("recording") is True
    seconds = out.settings.get("recordSeconds", 0)
    if type(seconds) is not int or not 0 <= seconds <= MAX_RECORD_SECONDS:
        return "Choose a recording duration between 0 and 6 hours."
    seconds = seconds if recording else 0
    stop = (getattr(out.target, "stopRequested", None) if recording else None) or (lambda: False)
    out.poll()
    with _session(ffmpeg, seconds) as session:
        from streamlink.stream.dash.dash import DASHStream

        streams, metadata, plugin = _resolve(session, url, parts)
        out.poll()
        name, stream = _select(streams, out.settings)
        if isinstance(stream, DASHStream) and stream.video_representation and stream.audio_representation and not ffmpeg:
            return "Streamlink needs FFmpeg to save this stream’s video and audio together."
        if not recording:
            def cancelled():
                out.poll()
                return False

            live, _ = _live(stream, cancelled)
            if live is not False:
                return "Choose Record live stream for a live or unclassified stream."

        kind = _kind(name, stream)
        audio_only = kind == "AUDIO" or (out.settings.get("quality") == "AUDIO" and not out.settings.get("stream"))
        capture = uuid4().hex[:8] if recording else ""
        identity = json.dumps([plugin, metadata.get("id") or url, name, audio_only, capture], ensure_ascii=False)
        key = "s" + hashlib.sha256(identity.encode("utf-8")).hexdigest()
        if not recording and out.already_saved(key):
            return ""

        title = _safe_title(metadata["title"])
        if recording:
            stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%SZ")
            title = f"{title} [{stamp}-{capture}]"
        out.ensure_space(SPACE_INTERVAL, SPACE_INTERVAL)
        pending = out.folder / ".streamlink.part"
        result = None
        try:
            if stop():
                return "Recording stopped before media arrived."
            first, size = _write(stream, pending, out, seconds, stop)
            if not size:
                return "Recording stopped before media arrived." if stop() else "Streamlink received no media."
            if audio_only and kind != "AUDIO":
                result = out.folder / f"{title}.mka"
                _audio_file(ffmpeg, pending, result, size, out)
            else:
                extension = _extension(stream, first, kind == "AUDIO")
                result = out.folder / f"{title}.{extension}"
                pending.rename(result)
            out.success(result, key)
            return "" if out.saved else "No matching media found with Streamlink."
        finally:
            pending.unlink(missing_ok=True)
            if result is not None:
                result.unlink(missing_ok=True)
