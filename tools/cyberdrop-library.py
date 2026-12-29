#!/usr/bin/env python3
"""Read-only HTTPS export of files already saved by Cyberdrop-DL on a POSIX host."""

import argparse
import base64
import binascii
from contextlib import ExitStack
from dataclasses import dataclass
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import os
from pathlib import Path, PurePosixPath
import re
import ssl
import stat
from urllib.parse import parse_qs, urlsplit

SLUG = r"[A-Za-z0-9_-]{1,64}"
TOKEN = re.compile(r"[A-Za-z0-9._~-]{32,256}")
FILE_ID = r"[A-Za-z0-9_-]{1,1024}"
COLLECTION = re.compile(rf"/v1/collections/({SLUG})(?:/files/({FILE_ID}))?")
REVISION = re.compile(r'"[0-9a-f]{64}"')
IMAGES = set("jpg jpeg jpe png webp gif avif heic heif bmp svg tif tiff jxl".split())
VIDEOS = set("mp4 webm mov mkv avi m4v mpg mpeg ogv ts flv".split())
AUDIO = set("aac ac3 eac3 flac m4a mp3 mka ogg opus wav".split())
MEDIA = {"IMAGES": IMAGES, "VIDEOS": VIDEOS, "ALL": IMAGES | VIDEOS | AUDIO | {"cbz"}}
PAGE_SIZE = 100
MAX_ITEMS = 10_000
MAX_ENTRIES = 50_000
MAX_FILE_SIZE = 2**40
DIRECTORY = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
CHUNK = 256 * 1024


class InvalidCollection(ValueError):
    pass


@dataclass(frozen=True)
class Collection:
    title: str
    directory: int


def _relative_path(path):
    if (not path or "\\" in path or any(ord(character) < 32 or ord(character) == 127 for character in path)
            or any(component in ("", ".", "..") for component in path.split("/"))):
        raise ValueError("Invalid library path.")
    return path.split("/")


def _encode(path):
    _relative_path(path)
    data = path.encode("utf-8")
    if len(data) > 768:
        raise ValueError("Library path is too long.")
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


def _decode(identifier):
    try:
        value = base64.b64decode(identifier + "=" * (-len(identifier) % 4), altchars=b"-_", validate=True)
        path = value.decode("utf-8")
        if _encode(path) != identifier:
            raise ValueError
        return _relative_path(path)
    except (ValueError, UnicodeError, binascii.Error):
        raise FileNotFoundError("Invalid library item.") from None


def _revision(info):
    return hashlib.sha256(
        f"{info.st_dev}:{info.st_ino}:{info.st_size}:{info.st_mtime_ns}:{info.st_ctime_ns}".encode()).hexdigest()


def _media_file(info, suffix, allowed=MEDIA["ALL"]):
    return stat.S_ISREG(info.st_mode) and 0 < info.st_size <= MAX_FILE_SIZE and suffix in allowed


def _snapshot(collection, allowed):
    files = []
    inspected = 0

    def scan(directory, prefix, depth):
        nonlocal inspected
        with os.scandir(directory) as entries:
            for entry in entries:
                inspected += 1
                if inspected > MAX_ENTRIES or len(files) >= MAX_ITEMS + 1:
                    raise InvalidCollection("Collection too large.")
                name = entry.name
                path = prefix + name
                if name.startswith("."):
                    continue
                try:
                    identifier = _encode(path)
                    info = entry.stat(follow_symlinks=False)
                    if stat.S_ISDIR(info.st_mode) and depth < 20:
                        child = os.open(name, DIRECTORY, dir_fd=directory)
                        try:
                            scan(child, path + "/", depth + 1)
                        finally:
                            os.close(child)
                    elif _media_file(info, PurePosixPath(name).suffix[1:].lower(), allowed):
                        files.append({"id": identifier, "name": name, "size": info.st_size,
                                      "revision": _revision(info)})
                except InvalidCollection:
                    raise
                except (OSError, UnicodeError, ValueError):
                    continue

    root = os.open(".", DIRECTORY, dir_fd=collection.directory)
    try:
        scan(root, "", 0)
    finally:
        os.close(root)
    if len(files) > MAX_ITEMS:
        raise InvalidCollection("Collection too large.")
    return sorted(files, key=lambda item: item["id"])


def _open_file(collection, identifier):
    components = _decode(identifier)
    if len(components) > 21 or any(component.startswith(".") for component in components):
        raise FileNotFoundError("Invalid library item.")
    name = components[-1]
    suffix = PurePosixPath(name).suffix[1:].lower()
    if suffix not in MEDIA["ALL"]:
        raise FileNotFoundError("Invalid library item.")
    with ExitStack() as descriptors:
        directory = collection.directory
        for component in components[:-1]:
            directory = os.open(component, DIRECTORY, dir_fd=directory)
            descriptors.callback(os.close, directory)
        descriptor = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
    return os.fdopen(descriptor, "rb")


class LibraryServer(ThreadingHTTPServer):
    def __init__(self, address, token, collections):
        self.token = b"Bearer " + token.encode("ascii")
        self.collections = collections
        self.tls = None
        super().__init__(address, Handler)

    def get_request(self):
        connection, address = super().get_request()
        if self.tls is not None:
            try:
                connection = self.tls.wrap_socket(connection, server_side=True, do_handshake_on_connect=False)
            except OSError:
                connection.close()
                raise
        return connection, address


class Handler(BaseHTTPRequestHandler):
    server_version = "CoveLibrary/1"
    sys_version = ""

    def setup(self):
        self.request.settimeout(20)
        super().setup()

    def log_message(self, *_):
        pass

    def _headers(self, status, content_type, size):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(size))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Cache-Control", "no-store")

    def _json(self, status, value):
        encoded = json.dumps(value, ensure_ascii=False).encode("utf-8")
        self._headers(status, "application/json", len(encoded))
        if status == 401:
            self.send_header("WWW-Authenticate", 'Bearer realm="Cove Library"')
        self.end_headers()
        self.wfile.write(encoded)

    def _list(self, collection, query):
        try:
            values = parse_qs(query, keep_blank_values=True, strict_parsing=True, max_num_fields=3)
            if values.keys() - {"cursor", "limit", "media"} or any(len(values[key]) != 1 for key in values):
                raise ValueError
            cursor = values.get("cursor", [""])[0]
            limit = int(values.get("limit", [str(PAGE_SIZE)])[0])
            allowed = MEDIA[values.get("media", ["ALL"])[0]]
            if (cursor and not re.fullmatch(FILE_ID, cursor)) or not 1 <= limit <= PAGE_SIZE:
                raise ValueError
        except (KeyError, ValueError):
            self._json(400, {"error": "Invalid list request."})
            return
        try:
            all_files = _snapshot(collection, allowed)
        except (InvalidCollection, OSError):
            self._json(413, {"error": "The collection is too large or unavailable."})
            return
        page = [item for item in all_files if item["id"] > cursor][:limit + 1]
        self._json(200, {"title": collection.title, "files": page[:limit],
                         "next": page[limit - 1]["id"] if len(page) > limit else None})

    def _file(self, collection, identifier):
        expected = self.headers.get("If-Match", "")
        if not REVISION.fullmatch(expected):
            self._json(412, {"error": "A current file revision is required."})
            return
        try:
            stream = _open_file(collection, identifier)
        except OSError:
            self._json(404, {"error": "No such library item."})
            return
        with stream:
            info = os.fstat(stream.fileno())
            suffix = PurePosixPath(_decode(identifier)[-1]).suffix[1:].lower()
            fingerprint = _revision(info)
            revision = f'"{fingerprint}"'
            if not _media_file(info, suffix) or revision != expected:
                self._json(412, {"error": "This file changed after the collection was listed."})
                return
            self._headers(200, "application/octet-stream", info.st_size)
            self.send_header("Content-Disposition", "attachment")
            self.send_header("ETag", revision)
            self.end_headers()
            remaining = info.st_size
            while remaining and (chunk := stream.read(min(remaining, CHUNK))):
                remaining -= len(chunk)
                if not remaining and _revision(os.fstat(stream.fileno())) != fingerprint:
                    return
                self.wfile.write(chunk)

    def do_GET(self):
        authorization = self.headers.get_all("Authorization", [])
        if (len(authorization) != 1
                or not hmac.compare_digest(authorization[0].encode("latin-1"), self.server.token)):
            self._json(401, {"error": "Authentication required."})
            return
        try:
            if not self.path.startswith("/") or self.path.startswith("//") or len(self.path) > 2500:
                self._json(404, {"error": "No such library route."})
                return
            url = urlsplit(self.path)
            if url.path == "/v1/collections" and not url.query:
                self._json(200, {"collections": [{"id": key, "title": entry.title}
                                                 for key, entry in sorted(self.server.collections.items())]})
            elif (match := COLLECTION.fullmatch(url.path)) and (entry := self.server.collections.get(match[1])):
                if match[2]:
                    self._file(entry, match[2])
                else:
                    self._list(entry, url.query)
            else:
                self._json(404, {"error": "No such library route."})
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            # Cove can cancel a transfer by closing the response.
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--collection", action="append", required=True, metavar="ID=PATH",
                        help="Export this completed download folder under the specified collection ID.")
    parser.add_argument("--bind", default="127.0.0.1", help="IPv4 listen address (defaults to localhost).")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--certfile", type=Path, help="PEM certificate for standalone HTTPS.")
    parser.add_argument("--keyfile", type=Path, help="PEM key for standalone HTTPS.")
    args = parser.parse_args()
    token = os.environ.get("COVE_MEDIA_TOKEN", "")
    if not TOKEN.fullmatch(token):
        parser.error("Set COVE_MEDIA_TOKEN to a random token of 32–256 URL-safe characters.")
    try:
        address = ipaddress.IPv4Address(args.bind)
    except ipaddress.AddressValueError:
        parser.error("--bind must be an IPv4 address.")
    if bool(args.certfile) != bool(args.keyfile) or (not address.is_loopback and not args.certfile):
        parser.error("Supply both TLS certificate and key for non-loopback hosting.")
    if len(args.collection) > PAGE_SIZE:
        parser.error(f"Configure at most {PAGE_SIZE} collections.")
    with ExitStack() as descriptors:
        library = {}
        for spec in args.collection:
            identifier, _, value = spec.partition("=")
            if not re.fullmatch(SLUG, identifier) or not value or identifier in library:
                parser.error("Use a unique alphanumeric collection ID and an existing folder, as ID=PATH.")
            directory = Path(value).expanduser().absolute()
            try:
                descriptor = os.open(directory, DIRECTORY)
            except OSError:
                parser.error(f"Collection folder must exist, be readable, and be a directory: {directory}")
            descriptors.callback(os.close, descriptor)
            library[identifier] = Collection(identifier.replace("-", " ").replace("_", " "), descriptor)
        with LibraryServer((str(address), args.port), token, library) as server:
            scheme = "http"
            if args.certfile:
                tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                tls.minimum_version = ssl.TLSVersion.TLSv1_2
                tls.load_cert_chain(args.certfile, args.keyfile)
                server.tls = tls
                scheme = "https"
            print(f"Cove Cyberdrop-DL library listening on {scheme}://{address}:{server.server_port}", flush=True)
            try:
                server.serve_forever()
            except KeyboardInterrupt:
                pass


if __name__ == "__main__":
    main()
