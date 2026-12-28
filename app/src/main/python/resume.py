"""Checkpoint ordinary HTTP files when a strong validator makes reuse safe."""
import hashlib
import json
import os
import re
import shutil


CHUNK = 256 * 1024
MAX_SIZE = (2**63 - 1) // 4
ETAG = re.compile(r'"[^"\x00-\x20\x7f]*"')


def _hash(url):
    return hashlib.sha256(url.encode()).hexdigest()


def _length(response):
    length = response.headers.get("Content-Length", "")
    if (length.isascii() and length.isdigit() and len(length) < 20
            and response.headers.get("Content-Encoding", "identity").lower() == "identity"):
        size = int(length)
        if 0 < size <= MAX_SIZE:
            return size
    return 0


def _etag(response):
    etag = response.headers.get("ETag", "")
    return etag if ETAG.fullmatch(etag) and len(etag) <= 1024 else ""


def _read(checkpoint, part, url):
    try:
        metadata = json.loads(checkpoint.read_text())
        size = part.stat().st_size
        if (metadata["url"] == _hash(url) and ETAG.fullmatch(metadata["etag"])
                and 0 < size <= metadata["size"] <= MAX_SIZE):
            return metadata, min(size, metadata["size"] - 1)
    except (OSError, ValueError, TypeError, KeyError):
        pass
    return None, 0


def _write_checkpoint(checkpoint, metadata):
    pending = checkpoint.with_suffix(".tmp")
    pending.write_text(json.dumps(metadata))
    os.replace(pending, checkpoint)


def _receive(response, part, offset, size, output):
    output.ensure_space(size - offset, size)
    mode = "r+b" if offset else "wb"
    with part.open(mode) as stream:
        stream.seek(offset)
        stream.truncate()
        received = offset
        for chunk in response.iter_content(CHUNK):
            output.poll()
            received += len(chunk)
            if received > size:
                stream.truncate(0)
                raise OSError("Response exceeded its declared length.")
            stream.write(chunk)
            output.progress(size, received, None)
        if received != size:
            raise OSError("Response ended before its declared length.")
        stream.flush()
        os.fsync(stream.fileno())


def _matches(response, info, offset):
    return (
        response.status_code == 206
        and _hash(response.url) == info["resource"]
        and _etag(response) == info["etag"]
        and _length(response) == info["size"] - offset
        and response.headers.get("Content-Range") == f'bytes {offset}-{info["size"] - 1}/{info["size"]}'
    )


def _materialize(part, destination, output):
    try:
        os.link(part, destination)
    except OSError:
        size = part.stat().st_size
        output.ensure_space(size, size)
        shutil.copyfile(part, destination)


def download(session, url, headers, folder, destination, output):
    """Return False for ordinary downloads the engine should handle itself."""
    part = folder / "file.part"
    checkpoint = folder / "checkpoint.json"
    info, offset = _read(checkpoint, part, url)
    headers = {**headers, "Accept-Encoding": "identity"}
    if info is not None:
        ranged = {**headers, "Range": f"bytes={offset}-", "If-Range": info["etag"]}
        with session.get(url, headers=ranged, stream=True, timeout=20) as response:
            if _matches(response, info, offset):
                _receive(response, part, offset, info["size"], output)
                _materialize(part, destination, output)
                return True
            if response.status_code not in (200, 206, 412, 416):
                response.raise_for_status()

    with session.get(url, headers=headers, stream=True, timeout=20) as response:
        if response.status_code != 200:
            if info is not None:
                response.raise_for_status()
            return False
        part.unlink(missing_ok=True)
        checkpoint.unlink(missing_ok=True)
        size, etag = _length(response), _etag(response)
        if response.headers.get("Content-Type", "").lower().startswith("text/html"):
            return False
        if size:
            output.ensure_space(size, size)
        if not etag or not size:
            return False
        folder.mkdir(parents=True, exist_ok=True)
        _write_checkpoint(checkpoint, {"url": _hash(url), "resource": _hash(response.url), "etag": etag, "size": size})
        _receive(response, part, 0, size, output)
        _materialize(part, destination, output)
        return True
