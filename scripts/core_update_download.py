"""Bound raw pinned source downloads for core update and paired melonDS preflight."""
import http.client
import os
import re
import stat
import time
import urllib.parse
import urllib.request

from core_update_preflight import (MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES,
                                   MAX_SOURCE_ENTRIES, MAX_SOURCE_DEPTH)

RAW_HOST = "raw.githubusercontent.com"
DOWNLOAD_TIMEOUT = 30
DOWNLOAD_DEADLINE = 90
CHUNK = 64 * 1024


def source_parts(relative):
    if (not isinstance(relative, str) or "\\" in relative
            or any(ord(char) < 32 or ord(char) == 127 for char in relative)):
        raise ValueError("Invalid core source path")
    parts = relative.split("/")
    try:
        if (len(parts) > MAX_SOURCE_DEPTH
                or len(relative.encode("utf-8")) > 4096
                or any(part in {"", ".", "..", ".git"}
                       or len(part.encode("utf-8")) > 255 for part in parts)):
            raise ValueError("Invalid core source path")
    except UnicodeError as error:
        raise ValueError("Invalid core source path encoding") from error
    return tuple(parts)


def source_url(upstream, revision, relative):
    source_parts(relative)
    return f"https://{RAW_HOST}/{upstream}/{revision}/{urllib.parse.quote(relative, safe='/')}"


def validate_source_url(url):
    if not isinstance(url, str):
        raise ValueError("Invalid pinned core source URL")
    parts = urllib.parse.urlsplit(url)
    match = re.fullmatch(r"/([A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*)/([0-9a-f]{40})/(.+)", parts.path)
    if (parts.scheme != "https" or parts.netloc != RAW_HOST or parts.query
            or parts.fragment or match is None):
        raise ValueError("Invalid pinned core source URL")
    try:
        relative = urllib.parse.unquote(match[3], errors="strict")
        if source_url(match[1], match[2], relative) != url:
            raise ValueError("Noncanonical pinned core source URL")
    except UnicodeError as error:
        raise ValueError("Invalid pinned core source URL encoding") from error


def directory_identity(fd):
    attrs = os.fstat(fd)
    return attrs.st_dev, attrs.st_ino


def staged_identity(attrs):
    return (attrs.st_dev, attrs.st_ino, attrs.st_mode, attrs.st_size,
            attrs.st_mtime_ns, attrs.st_ctime_ns)


def open_source_parent(root_fd, parts, *, create=False):
    """Traverse only actual directories relative to the owned staging root."""
    fd = os.dup(root_fd)
    try:
        for name in parts:
            if create:
                try:
                    os.mkdir(name, dir_fd=fd)
                except FileExistsError:
                    pass
            child = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = child
        return fd
    except BaseException:
        os.close(fd)
        raise


def require_root(root, root_fd):
    attrs = root.lstat()
    if not stat.S_ISDIR(attrs.st_mode) or (attrs.st_dev, attrs.st_ino) != directory_identity(root_fd):
        raise ValueError("Core source staging root changed")


def require_absent(parent, name):
    try:
        os.stat(name, dir_fd=parent, follow_symlinks=False)
    except FileNotFoundError:
        return
    raise FileExistsError("Core source staging destination already exists: " + name)


def write_source(parent, name, data):
    fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW,
                 0o666, dir_fd=parent)
    identity = directory_identity(fd)
    try:
        with os.fdopen(fd, "wb") as stream:
            if stream.write(data) != len(data):
                raise OSError("Short core source staging write")
            stream.flush()
            observed = staged_identity(os.fstat(stream.fileno()))
        if (observed[3] != len(data)
                or staged_identity(os.stat(name, dir_fd=parent, follow_symlinks=False)) != observed):
            raise ValueError("Core source staging file changed")
        return observed
    except BaseException:
        # Never unlink a path that has been replaced by another inode.
        try:
            attrs = os.stat(name, dir_fd=parent, follow_symlinks=False)
            if (attrs.st_dev, attrs.st_ino) == identity:
                os.unlink(name, dir_fd=parent)
        except FileNotFoundError:
            pass
        raise


class NoSourceRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # A pinned path must not silently become a different revision or host.
        fp.close()
        raise ValueError("Pinned core source redirect refused")


def fetch_core_source(url, *, opener=None, max_bytes=None):
    """Fetch one complete identity-encoded response, never an unbounded body."""
    validate_source_url(url)
    if max_bytes is None:
        max_bytes = MAX_SOURCE_FILE_BYTES
    if type(max_bytes) is not int or max_bytes < 0:
        raise ValueError("Invalid core source byte limit")
    max_bytes = min(max_bytes, MAX_SOURCE_FILE_BYTES)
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
                if expected > max_bytes:
                    raise ValueError("Core source exceeds download byte limit")
            limit = max_bytes if expected is None else expected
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
        self.directories = 0

    def stage(self, root, paths, upstream, revision, fetch=fetch_core_source):
        if not isinstance(upstream, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*", upstream):
            raise ValueError("Invalid core source repository")
        if not isinstance(revision, str) or not re.fullmatch(r"[0-9a-f]{40}", revision):
            raise ValueError("Invalid core source revision")
        # Validate the entire input graph before any network or filesystem
        # side effect. Bound iterables as they are consumed, including dirs.
        files, directories = {}, set()
        for relative in paths:
            parts = source_parts(relative)
            if parts in files or parts in directories:
                raise ValueError("Duplicate or conflicting core source path")
            for depth in range(1, len(parts)):
                directory = parts[:depth]
                if directory in files:
                    raise ValueError("Conflicting core source file and directory")
                directories.add(directory)
            files[parts] = source_url(upstream, revision, relative)
            if self.entries + self.directories + len(files) + len(directories) > MAX_SOURCE_ENTRIES:
                raise ValueError("Core source entry budget exceeded")
        if not files:
            return
        if self.bytes >= MAX_SOURCE_TREE_BYTES:
            raise ValueError("Core source total byte budget exceeded")

        root.mkdir(parents=True, exist_ok=True)
        root_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            require_root(root, root_fd)
            # Check all already-existing destinations before the first fetch.
            for parts in files:
                try:
                    parent = open_source_parent(root_fd, parts[:-1])
                except FileNotFoundError:
                    continue
                try:
                    require_absent(parent, parts[-1])
                finally:
                    os.close(parent)
            # Count planned directory entries conservatively across stages.
            self.directories += len(directories)
            observed_files = {}
            for parts, url in files.items():
                if self.bytes >= MAX_SOURCE_TREE_BYTES:
                    raise ValueError("Core source total byte budget exceeded")
                require_root(root, root_fd)
                parent = open_source_parent(root_fd, parts[:-1], create=True)
                try:
                    require_absent(parent, parts[-1])
                    remaining = min(MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES - self.bytes)
                    # The production transport stops at the remaining shared
                    # budget; injected fetch callbacks retain their one-arg API.
                    data = (fetch(url, max_bytes=remaining) if fetch is fetch_core_source
                            else fetch(url))
                    if (not isinstance(data, bytes)
                            or len(data) > min(MAX_SOURCE_FILE_BYTES, MAX_SOURCE_TREE_BYTES - self.bytes)):
                        raise ValueError("Core source byte budget exceeded")
                    if not data.strip():
                        raise ValueError(f"Empty required upstream file: {'/'.join(parts)}")
                    # Recheck the parent after the potentially slow fetch.
                    require_root(root, root_fd)
                    current = open_source_parent(root_fd, parts[:-1])
                    try:
                        if directory_identity(current) != directory_identity(parent):
                            raise ValueError("Core source staging directory changed")
                        observed_files[parts] = (directory_identity(current),
                                                 write_source(current, parts[-1], data))
                    finally:
                        os.close(current)
                    self.entries += 1
                    self.bytes += len(data)
                finally:
                    os.close(parent)
            # A later network operation must not invalidate an earlier
            # staged source unnoticed. Check the observed graph without a
            # second payload read.
            for parts, (directory, observed) in observed_files.items():
                parent = open_source_parent(root_fd, parts[:-1])
                try:
                    if (directory_identity(parent) != directory
                            or staged_identity(os.stat(parts[-1], dir_fd=parent,
                                                       follow_symlinks=False)) != observed):
                        raise ValueError("Core source staging file changed")
                finally:
                    os.close(parent)
            require_root(root, root_fd)
        finally:
            os.close(root_fd)
