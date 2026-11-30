"""Bound raw pinned source downloads for core update and paired melonDS preflight."""
import http.client
from pathlib import PurePosixPath
import re
import time
import urllib.parse
import urllib.request

from core_update_preflight import MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES, MAX_SOURCE_ENTRIES

RAW_HOST = "raw.githubusercontent.com"
DOWNLOAD_TIMEOUT = 30
DOWNLOAD_DEADLINE = 90
CHUNK = 64 * 1024


class NoSourceRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # A pinned path must not silently become a different revision or host.
        fp.close()
        raise ValueError("Pinned core source redirect refused")


def fetch_core_source(url, *, opener=None):
    """Fetch one complete identity-encoded response, never an unbounded body."""
    parts = urllib.parse.urlsplit(url)
    if (parts.scheme != "https" or parts.netloc != RAW_HOST or parts.query or parts.fragment
            or not re.fullmatch(r"/[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*/[0-9a-f]{40}/.+", parts.path)):
        raise ValueError("Invalid pinned core source URL")
    request = urllib.request.Request(url, headers={
        "User-Agent": "ambient-tv-core-updater/1.0", "Accept-Encoding": "identity",
    })
    opener = opener or urllib.request.build_opener(NoSourceRedirect())
    started = time.monotonic()
    try:
        with opener.open(request, timeout=DOWNLOAD_TIMEOUT) as response:
            if response.status != 200 or response.geturl() != url:
                raise ValueError("Incomplete or redirected core source response")
            if response.headers.get_all("Content-Range"):
                raise ValueError("Partial core source response")
            encoding = response.headers.get_all("Content-Encoding") or []
            if encoding and [value.strip().lower() for value in encoding] != ["identity"]:
                raise ValueError("Encoded core source response")
            lengths = response.headers.get_all("Content-Length") or []
            transfers = response.headers.get_all("Transfer-Encoding") or []
            if transfers and (lengths or [value.strip().lower() for value in transfers] != ["chunked"]):
                raise ValueError("Ambiguous core source response framing")
            expected = None
            if lengths:
                if len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,10}", lengths[0]):
                    raise ValueError("Invalid core source Content-Length")
                expected = int(lengths[0])
                if expected > MAX_SOURCE_FILE_BYTES:
                    raise ValueError("Core source exceeds download byte limit")
            limit = MAX_SOURCE_FILE_BYTES if expected is None else expected
            data = bytearray()
            while True:
                if time.monotonic() - started > DOWNLOAD_DEADLINE:
                    raise ValueError("Core source download exceeded deadline")
                chunk = response.read(min(CHUNK, limit - len(data) + 1))
                if time.monotonic() - started > DOWNLOAD_DEADLINE:
                    raise ValueError("Core source download exceeded deadline")
                if not chunk:
                    break
                data.extend(chunk)
                if len(data) > limit:
                    raise ValueError("Core source exceeds declared or allowed byte length")
            if expected is not None and len(data) != expected:
                raise ValueError("Incomplete core source download")
            return bytes(data)
    except http.client.HTTPException as error:
        raise ValueError("Incomplete core source HTTP response") from error


class SourceDownloadBudget:
    """One budget per candidate, shared by both halves of a paired revision."""
    def __init__(self):
        self.entries = 0
        self.bytes = 0

    def stage(self, root, paths, upstream, revision, fetch=fetch_core_source):
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*", upstream):
            raise ValueError("Invalid core source repository")
        if not re.fullmatch(r"[0-9a-f]{40}", revision):
            raise ValueError("Invalid core source revision")
        seen = set()
        for relative in paths:
            if (not isinstance(relative, str) or "\\" in relative or
                    any(part in {"", ".", "..", ".git"} for part in relative.split("/"))):
                raise ValueError("Invalid core source path")
            if relative in seen:
                raise ValueError("Duplicate core source path")
            seen.add(relative)
            if self.entries >= MAX_SOURCE_ENTRIES:
                raise ValueError("Core source entry budget exceeded")
            if self.bytes >= MAX_SOURCE_TREE_BYTES:
                raise ValueError("Core source total byte budget exceeded")
            url = f"https://{RAW_HOST}/{upstream}/{revision}/{urllib.parse.quote(relative, safe='/')}"
            data = fetch(url)
            if not isinstance(data, bytes) or len(data) > min(MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES - self.bytes):
                raise ValueError("Core source byte budget exceeded")
            if not data.strip():
                raise ValueError(f"Empty required upstream file: {relative}")
            path = root.joinpath(*PurePosixPath(relative).parts)
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as stream:
                stream.write(data)
            self.entries += 1
            self.bytes += len(data)
