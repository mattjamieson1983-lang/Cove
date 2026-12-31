"""Crash-safe recording staging and keyframe-aligned live stream rotation."""
from contextlib import suppress
import hashlib
import json
import os
from pathlib import Path
import re
from select import select
import subprocess
import time
from uuid import uuid4


class RecordingError(Exception):
    """User-facing recording error."""


class Interrupted(Exception):
    """The upstream reader ended unexpectedly. Already delivered data may be usable."""


BLOCK = 128 * 1024
RESERVE = 4 * 1024 * 1024
PACKET = 188
CLOCK = 90_000
WRAP = 1 << 33
SPLIT_ERROR = "Cove couldn’t split this stream. Try recording without segments."


def _access_time(packet, audio):
    """Decode the MPEG PTS at a random-access PES boundary emitted by FFmpeg."""
    if packet[0] != 0x47 or not packet[1] & 0x40 or not packet[3] & 0x10:
        return None
    adaptation = bool(packet[3] & 0x20)
    if not audio and not (adaptation and packet[4] and packet[5] & 0x40):
        return None
    start = 5 + packet[4] if adaptation else 4
    pes = packet[start:]
    if len(pes) < 14 or pes[:3] != b"\0\0\1" or not pes[7] & 0x80:
        return None
    if not (0xBD <= pes[3] <= 0xDF if audio else 0xE0 <= pes[3] <= 0xEF):
        return None
    a, b, c, d, e = pes[9:14]
    return ((a & 14) << 29) | (b << 22) | ((c & 254) << 14) | (d << 7) | (e >> 1)


class _TransportSplitter:
    """Split FFmpeg's single-program TS on PAT, PMT, then keyframe, never at an arbitrary byte."""

    def __init__(self, seconds, audio):
        self.interval = seconds * CLOCK
        self.audio = audio
        self.origin = None
        self.pending = b""
        self.prefix = bytearray()

    def _remember_prefix(self, data):
        # The first mapped stream in our FFmpeg TS has PID 256. Keep leading
        # tables and audio, even across reads. Discard a partial video GOP
        # when capture started between random-access points.
        if self.prefix is None:
            return
        if len(self.prefix) + len(data) > 1024 * 1024 or (not self.audio and any(
                (data[i + 1] & 0x1f) == 1 and data[i + 2] == 0 for i in range(0, len(data), PACKET))):
            self.prefix = None
        else:
            self.prefix.extend(data)


    def feed(self, chunk, final=False):
        data = self.pending + chunk
        # Keep enough trailing packets to handle a PAT and PMT split across pipe reads.
        usable = (len(data) // PACKET) * PACKET
        end = usable if final else max(0, usable - 2 * PACKET)
        self.pending = data[end:]
        if final and self.pending:
            raise RecordingError(SPLIT_ERROR)
        cursor = start = 0
        while cursor < end:
            pat = data.find(b"\x47\x40\x00", cursor, end)
            if pat < 0:
                break
            cursor = pat + 1
            if pat % PACKET or pat + PACKET * 3 > usable:
                continue
            stamp = _access_time(data[pat + PACKET * 2:pat + PACKET * 3], self.audio)
            if stamp is None:
                continue
            if self.origin is None:
                self._remember_prefix(data[:pat])
                if self.prefix:
                    yield bytes(self.prefix)
                self.prefix = None
                start = pat
                self.origin = stamp
            elapsed = (stamp - self.origin) % WRAP
            if self.interval <= elapsed < WRAP // 2:
                if pat > start:
                    yield data[start:pat]
                yield None  # finish the preceding part before writing this keyframe
                start = pat
                self.origin = stamp
        if self.origin is None:
            self._remember_prefix(data[:end])
        elif end > start:
            yield data[start:end]


def _end(task):
    if task.poll() is None:
        with suppress(OSError):
            task.terminate()
        try:
            task.wait(timeout=2)
        except subprocess.TimeoutExpired:
            task.kill()
            task.wait()


def split(chunks, ffmpeg, seconds, audio, poll):
    """Make a bounded TS stream without transcoding or sending network URLs to FFmpeg.

    The Android FFmpeg build has the MPEG-TS muxer but omits the segment muxer.
    Drain stdout concurrently with stdin to avoid deadlock. A None input is an
    idle tick from the reader, allowing output to drain while the source waits.
    """
    if not ffmpeg:
        raise RecordingError("Cove needs FFmpeg to split recordings.")
    mapping = ["-map", "0:a:0"] if audio else ["-map", "0:v:0", "-map", "0:a:0?"]
    command = [ffmpeg, "-nostdin", "-v", "error", "-analyzeduration", "2000000",
               "-probesize", "2097152", "-i", "pipe:0", *mapping,
               "-c", "copy", "-muxdelay", "0", "-mpegts_flags", "+resend_headers", "-mpegts_start_pid", "256",
               "-f", "mpegts", "pipe:1"]
    splitter = _TransportSplitter(seconds, audio)
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, bufsize=0) as task:
        try:
            os.set_blocking(task.stdin.fileno(), False)
            pending = None
            started = False
            interrupted = None
            while True:
                poll()
                if not task.stdin.closed and not pending:
                    try:
                        pending = next(chunks)
                        if pending:
                            started = True
                    except (StopIteration, Interrupted) as exc:
                        if not started:
                            if isinstance(exc, Interrupted):
                                raise
                            return
                        if isinstance(exc, Interrupted):
                            interrupted = exc
                        task.stdin.close()
                read, write, _ = select([task.stdout], [task.stdin] if pending else [], [],
                                        0 if not pending and not task.stdin.closed else .1)
                if read:
                    data = os.read(task.stdout.fileno(), BLOCK)
                    if not data:
                        break
                    yield from splitter.feed(data)
                if write:
                    with suppress(BlockingIOError):
                        sent = os.write(task.stdin.fileno(), pending)
                        pending = pending[sent:]
            if task.wait(timeout=5) or splitter.origin is None:
                if interrupted is not None:
                    raise interrupted
                raise RecordingError(SPLIT_ERROR)
            yield from splitter.feed(b"", final=True)
            if interrupted is not None:
                raise interrupted
        except (BrokenPipeError, subprocess.TimeoutExpired) as exc:
            raise RecordingError(SPLIT_ERROR) from exc
        finally:
            _end(task)


def _repair(ffmpeg, source, result, audio, out):
    """Copy only complete media packets into a seekable container after a crash."""
    if not ffmpeg:
        raise RecordingError("Cove needs FFmpeg to recover this recording.")
    size = source.stat().st_size
    out.ensure_space(size, size)
    tracks = ["-map", "0:a:0"] if audio else ["-map", "0:v:0?", "-map", "0:a:0?"]
    command = [ffmpeg, "-nostdin", "-v", "error", "-abort_on", "empty_output",
               "-fflags", "+discardcorrupt", "-i", str(source), *tracks,
               "-c", "copy", "-f", "matroska", str(result)]
    with subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                          stderr=subprocess.DEVNULL) as task:
        try:
            while task.poll() is None:
                out.poll()
                time.sleep(.1)
            if task.returncode or not result.is_file() or not result.stat().st_size:
                raise RecordingError("No playable recording could be recovered. Start a new recording.")
        finally:
            _end(task)


def _stage(source, result, out):
    # Keep the journal's link until Android confirms publication. Filesystems
    # which disallow hard links fall back to a checked, cancellable local copy.
    try:
        os.link(source, result)
    except OSError:
        size = source.stat().st_size
        out.ensure_space(size, size)
        with source.open("rb") as src, result.open("xb") as dest:
            while chunk := src.read(BLOCK):
                out.poll()
                dest.write(chunk)


class Journal:
    """One pending part per transfer. No media URL or credentials stored in the journal."""

    def __init__(self, out, ffmpeg, url):
        self.out = out
        self.ffmpeg = ffmpeg
        self.persistent = getattr(out, "partials", None) is not None
        root = Path(out.partials) if self.persistent else out.folder
        self.directory = root / "recording"
        self.source = self.directory / "active.part"
        self.ready = self.directory / "complete.part"
        self.info = self.directory / "part.json"
        self.url_key = hashlib.sha256(url.encode()).hexdigest()
        self.index = 0
        self.received = 0

    def clean(self):
        for path in (self.source, self.ready, self.info, self.info.with_suffix(".tmp")):
            path.unlink(missing_ok=True)
        with suppress(OSError):
            self.directory.rmdir()

    def close(self):
        discard = getattr(self.out.target, "discardRequested", None)
        if not self.persistent or (discard and discard()):
            self.clean()

    def _begin(self, title, extension, audio, numbered):
        self.index += 1
        if numbered:
            title += f" - {self.index:04d}"
        self.directory.mkdir(parents=True, exist_ok=True)
        manifest = {"key": "r" + uuid4().hex, "urlKey": self.url_key, "title": title,
                    "extension": extension, "audio": audio}
        temp = self.info.with_suffix(".tmp")
        with temp.open("w") as output:
            json.dump(manifest, output)
            output.flush()
            os.fsync(output.fileno())
        temp.replace(self.info)
        return self.source.open("xb", buffering=0)

    def recover(self):
        if not self.source.exists() and not self.ready.exists():
            self.clean()
            return False
        if not self.ready.exists() and not self.source.stat().st_size:
            self.clean()
            return False
        self._publish(recovering=True)
        return True

    def _publish(self, recovering=False):
        try:
            item = json.loads(self.info.read_text())
            title, ext, audio, key = (item[name] for name in ("title", "extension", "audio", "key"))
            if (item["urlKey"] != self.url_key or not re.fullmatch(r"[\w ().\[\]-]{1,220}", title)
                    or not re.fullmatch(r"[a-z0-9]{1,6}", ext) or type(audio) is not bool
                    or not re.fullmatch(r"r[a-f0-9]{32}", key)):
                raise ValueError
        except (KeyError, ValueError, TypeError, OSError) as exc:
            raise RecordingError("Cove couldn’t read the recording checkpoint.") from exc
        if recovering:
            if self.out.already_saved(key):
                self.clean()
                return
            getattr(self.out, "metadata", lambda *_: None)({"title": title}, "Streamlink")
        repair = not self.ready.exists()
        if repair:
            title += " (recovered)"
        if audio:
            ext = "mka"
        elif repair:
            ext = "mkv"
        result = self.out.folder / f"{title}.{ext}"
        before = self.out.saved
        try:
            if repair or audio:
                _repair(self.ffmpeg, self.source if repair else self.ready, result, audio, self.out)
            else:
                _stage(self.ready, result, self.out)
            self.out.success(result, key)
            if self.out.saved == before:
                raise RecordingError("No recording matched this media filter.")
        finally:
            result.unlink(missing_ok=True)
            if self.out.saved > before:
                self.clean()

    def write(self, chunks, title, extension, audio, segment):
        """Publish complete parts as they close. Keep interrupted bytes until a successful retry."""
        file = None
        transport = False
        size = 0
        next_check = 0
        try:
            try:
                for chunk in chunks:
                    if chunk is None:
                        if not segment or file is None:
                            continue
                        file.close()
                        file = None
                        self.source.replace(self.ready)
                        self._publish()
                        next_check = size = 0
                        continue
                    if not chunk:
                        continue
                    if file is None:
                        transport = len(chunk) >= 189 and chunk[0] == chunk[188] == 0x47
                        file = self._begin(title, extension(chunk), audio, bool(segment))
                    if size + len(chunk) >= next_check:
                        self.out.ensure_space(RESERVE, size + RESERVE)
                        next_check = size + RESERVE
                    if file.write(chunk) != len(chunk):
                        raise RecordingError("Temporary storage is full. Free space and retry.")
                    size += len(chunk)
                    self.received += len(chunk)
                    self.out.progress(0, self.received, None)
            finally:
                if file is not None:
                    file.close()
        except Interrupted:
            if size:
                self._publish()
            raise
        if size:
            # A manual stop can land in the middle of a TS packet. Keep every
            # complete packet without adding a malformed final packet.
            if transport and size % PACKET:
                os.truncate(self.source, size - size % PACKET)
            self.source.replace(self.ready)
            self._publish()
