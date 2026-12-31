"""Read completed files from an independently managed Cyberdrop-DL library."""

import hashlib
import json
from pathlib import PurePath
import re
import tempfile
from urllib.parse import urlsplit

import requests

COLLECTION_ROUTE = re.compile(r"/v1/collections/([A-Za-z0-9_-]{1,64})/?")
COLLECTION_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
FILE_ID = re.compile(r"[A-Za-z0-9_-]{1,1024}")
REVISION = re.compile(r"[0-9a-f]{64}")
TOKEN = re.compile(r"[A-Za-z0-9._~-]{32,256}")
INVALID_NAME = re.compile(r"[\x00-\x1f\x7f<>:\"/\\|?*]")
CHUNK = 256 * 1024
PAGE_SIZE = 100
MAX_ITEMS = 10_000
MAX_METADATA = 512 * 1024
MAX_FILE_SIZE = 2**40


class LibraryError(ValueError):
    pass


def _parse_url(value):
    if (not isinstance(value, str) or not value or len(value) > 2048
            or any(character.isspace() or ord(character) < 32 for character in value)
            or any(character in value for character in "\\?#")):
        raise LibraryError("Enter an HTTPS Cyberdrop-DL library address.")
    try:
        url = urlsplit(value)
        host = url.hostname
        if (url.scheme != "https" or not host or url.username is not None
                or any(character in host for character in "%/\\")):
            raise ValueError
        port = url.port
        if port == 0:
            raise ValueError
        host = f"[{host}]" if ":" in host else host.encode("idna").decode("ascii")
    except (UnicodeError, ValueError):
        raise LibraryError("Enter an HTTPS Cyberdrop-DL library address.") from None
    return f"https://{host}" + (f":{port}" if port not in (443, None) else ""), url.path


def validate(endpoint_url, token):
    if not endpoint_url or not token:
        raise LibraryError("Set the Cyberdrop-DL library address and access token in Settings.")
    origin, path = _parse_url(endpoint_url)
    if path not in ("", "/"):
        raise LibraryError("Enter the library address without a collection path.")
    if not isinstance(token, str) or not TOKEN.fullmatch(token):
        raise LibraryError("Enter a valid Cyberdrop-DL library access token.")
    return origin


def _session(token):
    session = requests.Session()
    session.trust_env = False
    session.headers.update({"Authorization": f"Bearer {token}", "Accept-Encoding": "identity"})
    return session


class _Library:
    def __init__(self, endpoint_url, token):
        self.origin = validate(endpoint_url, token)
        self.token = token

    def collection(self, url):
        origin, path = _parse_url(url)
        match = COLLECTION_ROUTE.fullmatch(path)
        if origin != self.origin or not match:
            raise LibraryError("Use a collection link from the Cyberdrop-DL library in Settings.")
        return match[1]

    def collection_url(self, identifier):
        return f"{self.origin}/v1/collections/{identifier}"

    def response(self, session, url, **kwargs):
        if _parse_url(url)[0] != self.origin:
            raise LibraryError("Use a collection link from the Cyberdrop-DL library in Settings.")
        try:
            response = session.get(url, timeout=(5, 10), stream=True, allow_redirects=False, **kwargs)
        except requests.RequestException:
            raise LibraryError("Couldn’t connect to the Cyberdrop-DL library over HTTPS.") from None
        if response.status_code != 200:
            status = response.status_code
            response.close()
            if status in (401, 403):
                raise LibraryError("The Cyberdrop-DL library rejected the access token.")
            if status in (404, 412):
                raise LibraryError("This library item is no longer available. Refresh the preview.")
            if status == 413:
                raise LibraryError("This library collection is too large or unavailable.")
            raise LibraryError("The Cyberdrop-DL library returned an unexpected response.")
        return response

    def metadata(self, session, url, **kwargs):
        try:
            with self.response(session, url, **kwargs) as response:
                if response.headers.get("Content-Type", "").split(";", 1)[0] != "application/json":
                    raise LibraryError("The Cyberdrop-DL library returned invalid metadata.")
                data = bytearray()
                for chunk in response.iter_content(32 * 1024):
                    data.extend(chunk)
                    if len(data) > MAX_METADATA:
                        raise LibraryError("The Cyberdrop-DL library response is too large.")
            result = json.loads(data)
        except (UnicodeError, ValueError, requests.RequestException) as exc:
            if isinstance(exc, LibraryError):
                raise
            raise LibraryError("The Cyberdrop-DL library returned invalid metadata.") from None
        if not isinstance(result, dict):
            raise LibraryError("The Cyberdrop-DL library returned invalid metadata.")
        return result

    def records(self, session, identifier, media, check):
        cursor = ""
        count = 0
        while True:
            check()
            page = self.metadata(session, self.collection_url(identifier), params={
                "cursor": cursor, "limit": PAGE_SIZE, "media": media,
            })
            title = _label(page.get("title"), identifier)
            items = page.get("files")
            after = page.get("next")
            if not isinstance(items, list) or len(items) > PAGE_SIZE:
                raise LibraryError("The Cyberdrop-DL library returned an invalid file list.")
            rows = [_read_file(item) for item in items]
            count += len(rows)
            for item in rows:
                if item["id"] <= cursor:
                    raise LibraryError("The Cyberdrop-DL library returned invalid page ordering.")
                cursor = item["id"]
                item["key"] = "d" + hashlib.sha256(
                    f"{self.origin}/{identifier}/{item['id']}/{item['revision']}".encode()).hexdigest()
            yield title, rows
            if after is None:
                return
            if not rows or after != cursor or count >= MAX_ITEMS:
                raise LibraryError("The Cyberdrop-DL library returned invalid or excessive pagination.")


def _label(value, default):
    return INVALID_NAME.sub("_", value).strip()[:240] if isinstance(value, str) and value.strip() else default


def _read_file(item):
    if isinstance(item, dict):
        file_id, revision, name, size = (item.get(key) for key in ("id", "revision", "name", "size"))
        if (isinstance(file_id, str) and FILE_ID.fullmatch(file_id)
                and isinstance(revision, str) and REVISION.fullmatch(revision)
                and isinstance(name, str) and 0 < len(name) <= 255 and PurePath(name).suffix
                and type(size) is int and 0 < size <= MAX_FILE_SIZE):
            return {"id": file_id, "revision": revision, "name": name, "size": size}
    raise LibraryError("The Cyberdrop-DL library returned invalid file information.")


def collections(endpoint_url, token):
    library = _Library(endpoint_url, token)
    with _session(token) as session:
        data = library.metadata(session, library.origin + "/v1/collections")
    entries = data.get("collections")
    if not isinstance(entries, list) or len(entries) > PAGE_SIZE:
        raise LibraryError("The Cyberdrop-DL library returned an invalid collection list.")
    result = []
    seen = set()
    for entry in entries:
        identifier = entry.get("id") if isinstance(entry, dict) else None
        if not isinstance(identifier, str) or not COLLECTION_ID.fullmatch(identifier) or identifier in seen:
            raise LibraryError("The Cyberdrop-DL library returned an invalid collection.")
        seen.add(identifier)
        result.append({"id": identifier, "title": _label(entry.get("title"), identifier),
                       "url": library.collection_url(identifier)})
    return result


def collections_json(endpoint_url, token):
    try:
        return json.dumps({"collections": collections(endpoint_url, token)})
    except LibraryError as exc:
        return json.dumps({"error": str(exc)})


def preview(url, media, control, endpoint_url, token):
    try:
        library = _Library(endpoint_url, token)
        identifier = library.collection(url)
        entries = []

        def check():
            if control.cancelled():
                raise LibraryError("Preview cancelled.")

        with _session(token) as session:
            for title, page in library.records(session, identifier, media, check):
                check()
                for item in page:
                    if len(entries) == PAGE_SIZE:
                        return {"kind": "gallery", "title": title, "entries": entries, "limited": True}
                    entries.append({"key": item["key"], "title": _label(item["name"], "File"),
                                    "detail": PurePath(item["name"]).suffix[1:32].upper()})
        if entries:
            return {"kind": "gallery", "title": title, "entries": entries}
        return {"error": "No matching files in this Cyberdrop-DL collection."}
    except LibraryError as exc:
        return {} if control.cancelled() else {"error": str(exc)}


def _destination(name):
    suffix = PurePath(name).suffix.lower()
    if not re.fullmatch(r"\.[a-z0-9]{1,12}", suffix):
        raise LibraryError("The Cyberdrop-DL library returned an unsupported filename.")
    stem = INVALID_NAME.sub("_", name[:-len(suffix)]).strip(" .") or "File"
    stem = stem.encode(errors="replace")[:170].decode(errors="ignore")
    return f"{stem}{suffix}"


def _save(library, session, identifier, item, out):
    source = f"{library.collection_url(identifier)}/files/{item['id']}"
    length = item["size"]
    tag = f'"{item["revision"]}"'
    path = out.folder / _destination(item["name"])
    out.start(path)
    out.ensure_space(length, length)
    received = 0
    part = None
    try:
        with library.response(session, source, headers={"If-Match": tag}) as response:
            if (response.headers.get("Content-Length") != str(length)
                    or response.headers.get("ETag") != tag
                    or response.headers.get("Content-Encoding", "identity").lower() != "identity"):
                raise LibraryError("This library item changed. Refresh the preview and try again.")
            with tempfile.NamedTemporaryFile(dir=out.folder, prefix="library-", suffix=".part", delete=False) as stream:
                part = out.folder / PurePath(stream.name).name
                for chunk in response.iter_content(CHUNK):
                    out.poll()
                    received += len(chunk)
                    if received > length:
                        raise LibraryError("The Cyberdrop-DL library sent an unexpected file size.")
                    stream.write(chunk)
                    out.progress(length, received, None)
        if received != length:
            raise LibraryError("The library transfer ended early. Retry this download.")
        out.poll()
        part.replace(path)
        if hasattr(out, "metadata"):
            out.metadata({"title": item["name"], "album": identifier}, "Cyberdrop-DL")
        out.success(path, item["key"])
    except requests.RequestException:
        raise LibraryError("The library transfer was interrupted. Retry this download.") from None
    finally:
        if part is not None:
            part.unlink(missing_ok=True)


def download(url, out, endpoint_url, token):
    try:
        library = _Library(endpoint_url, token)
        identifier = library.collection(url)
        with _session(token) as session:
            for _, page in library.records(session, identifier, out.media, out.poll):
                for item in page:
                    out.poll()
                    key = item["key"]
                    if not out.matches(PurePath(item["name"]).suffix[1:]) or not out.accepts(key):
                        continue
                    if out.comic is None and out.already_saved(key):
                        continue
                    _save(library, session, identifier, item, out)
        return "" if out.saved or out.skipped else "No matching files in this Cyberdrop-DL collection."
    except LibraryError as exc:
        return str(exc)
    except OSError:
        return "Couldn’t save the library file. Check available storage and try again."
