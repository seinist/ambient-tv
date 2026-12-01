"""Verify a complete signed release snapshot before making it downloadable."""
import argparse
import hashlib
import json
import os
import stat
from contextlib import contextmanager
from pathlib import Path
import re
import sys
import struct
import zipfile
import zlib

from core_channel_index import (PROFILES, MAX_CORE_ZIP_BYTES, MAX_INDEX_BYTES, strict_json,
                                validate_publishable_manifest, validate_index_payload_size)

HEX = re.compile(r"[0-9a-f]{64}")
TAG = re.compile(r"[a-z0-9][a-z0-9-]{0,159}")
# Match GameCoreManager's compressed/expanded installation limits.
MAX_CORE_BINARY_BYTES = 128 * 1024 * 1024
MAX_RELEASE_EVIDENCE_BYTES = 128 * 1024 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def valid_digest(value):
    return isinstance(value, str) and HEX.fullmatch(value) is not None


def valid_size(value):
    return type(value) is int and value > 0


def identity(entry, profile):
    abis = {"arm64-v8a"} if profile == "optimized-a57" else {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
    require(isinstance(entry, dict) and isinstance(entry.get("core"), str)
            and re.fullmatch(r"[a-z0-9_]{1,128}", entry["core"])
            and isinstance(entry.get("abi"), str) and entry["abi"] in abis,
            "Invalid core/ABI identity")
    return entry["core"], entry["abi"]


def unique_entries(entries, profile):
    require(isinstance(entries, list), "Expected a list of core entries")
    result = {}
    for entry in entries:
        key = identity(entry, profile)
        require(key not in result, f"Duplicate core/ABI identity: {key}")
        result[key] = entry
    return result


def regular(path):
    require(not path.is_symlink() and path.is_file(), f"Missing or nonregular release asset: {path.name}")
    return path


def stat_identity(value):
    return (value.st_dev, value.st_ino, value.st_mode, value.st_size,
            value.st_mtime_ns, value.st_ctime_ns)


def directory_identity(value):
    return (value.st_dev, value.st_ino, value.st_mode)


def release_directory_identity(path, expected=None):
    try:
        value = Path(path).stat(follow_symlinks=False)
        require(stat.S_ISDIR(value.st_mode), "Invalid release asset directory")
        current = directory_identity(value)
        require(expected is None or current == expected, "Release asset directory changed")
        return current
    except OSError as error:
        raise ValueError("Missing or invalid release asset directory") from error


def check_release_file_identity(path, observed):
    try:
        require(stat_identity(path.stat(follow_symlinks=False)) == observed,
                f"Staged release asset hash/size or identity changed: {path.name}")
    except OSError as error:
        raise ValueError(f"Staged release asset changed: {path.name}") from error


def unlink_verified_release_file(path, observed, parent_identity):
    """Recheck the observed staged file before descriptor-relative cleanup."""
    release_directory_identity(path.parent, parent_identity)
    try:
        parent_fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            require(directory_identity(os.fstat(parent_fd)) == parent_identity,
                    f"Release asset directory changed: {path.name}")
            require(stat_identity(os.stat(path.name, dir_fd=parent_fd, follow_symlinks=False)) == observed,
                    f"Staged release asset changed: {path.name}")
            release_directory_identity(path.parent, parent_identity)
            os.unlink(path.name, dir_fd=parent_fd)
        finally:
            os.close(parent_fd)
    except OSError as error:
        raise ValueError(f"Cannot remove verified staged release asset: {path.name}") from error
    release_directory_identity(path.parent, parent_identity)


@contextmanager
def release_file(path, expected_size=None, observe=None):
    """Bind one regular file and its direct directory to all validation reads."""
    path = Path(path)
    try:
        parent = path.parent.stat(follow_symlinks=False)
        require(stat.S_ISDIR(parent.st_mode), f"Invalid release asset directory: {path.name}")
        parent_fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    except OSError as error:
        raise ValueError(f"Missing or nonregular release asset: {path.name}") from error
    try:
        require(directory_identity(os.fstat(parent_fd)) == directory_identity(parent),
                f"Release asset directory changed: {path.name}")
        try:
            before = os.stat(path.name, dir_fd=parent_fd, follow_symlinks=False)
            require(stat.S_ISREG(before.st_mode), f"Missing or nonregular release asset: {path.name}")
            fd = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent_fd)
        except OSError as error:
            raise ValueError(f"Missing or nonregular release asset: {path.name}") from error
        with os.fdopen(fd, "rb") as stream:
            observed = stat_identity(before)
            size = before.st_size
            require(stat_identity(os.fstat(stream.fileno())) == observed,
                    f"Release asset changed before read: {path.name}")
            require(valid_size(size) and (expected_size is None or size == expected_size),
                    f"Staged release asset hash/size mismatch: {path.name}")
            yield stream, size
            try:
                require(stat_identity(os.fstat(stream.fileno())) == observed
                        and stat_identity(os.stat(path.name, dir_fd=parent_fd, follow_symlinks=False)) == observed
                        and directory_identity(path.parent.stat(follow_symlinks=False)) == directory_identity(parent),
                        f"Release asset changed during validation: {path.name}")
            except OSError as error:
                raise ValueError(f"Release asset changed during validation: {path.name}") from error
            if observe is not None:
                observe(path, observed)
    finally:
        os.close(parent_fd)


def digest_release_stream(stream, size, name):
    """Read exactly the observed size and probe EOF; growth cannot extend the hash."""
    stream.seek(0)
    digest = hashlib.sha256()
    remaining = size
    while remaining:
        block = stream.read(min(64 * 1024, remaining))
        require(bool(block), f"Staged release asset hash/size mismatch: {name}")
        digest.update(block)
        remaining -= len(block)
    require(not stream.read(1), f"Staged release asset hash/size mismatch: {name}")
    return digest.hexdigest()


def read_release_file(path, max_bytes, observe=None):
    with release_file(path, observe=observe) as (stream, size):
        require(size <= max_bytes, f"Release metadata exceeds size limit: {path.name}")
        raw = stream.read(size + 1)
        require(len(raw) == size, f"Staged release asset hash/size mismatch: {path.name}")
        return raw


def file_record(path, expected_size=None, observe=None):
    with release_file(path, expected_size, observe) as (stream, size):
        return {"sha256": digest_release_stream(stream, size, path.name), "size": size}


def validate_single_zip_directory(stream, size, name):
    """Bound ZIP central-directory parsing before constructing ZipFile."""
    # The release format is a seekable single-member non-ZIP64 archive.
    # An EOCD comment is at most 65535 bytes; inspect only that bounded tail.
    tail_size = min(size, 22 + 65535)
    stream.seek(size - tail_size)
    tail = stream.read(tail_size)
    end = tail.rfind(b"PK\x05\x06")
    require(len(tail) == tail_size and end >= 0 and len(tail) - end >= 22,
            f"Invalid release ZIP contents: {name}")
    _, disk, directory_disk, disk_entries, entries, length, offset, comment = struct.unpack_from(
        "<4s4H2IH", tail, end)
    require(disk == directory_disk == 0 and disk_entries == entries == 1
            and len(tail) - end == 22 + comment
            and 46 <= length <= 46 + 3 * 65535
            and offset + length == size - tail_size + end,
            f"Invalid release ZIP contents: {name}")
    # ZipFile also probes for a ZIP64 locator immediately before the EOCD.
    # Reject it explicitly, even if embedded in a forged central-entry comment,
    # so it cannot override the bounded 32-bit directory size above.
    stream.seek(size - tail_size + end - 20)
    require(stream.read(4) != b"PK\x06\x07", f"Invalid release ZIP contents: {name}")
    stream.seek(offset)
    header = stream.read(46)
    require(len(header) == 46 and header[:4] == b"PK\x01\x02"
            and length == 46 + sum(struct.unpack_from("<3H", header, 28)),
            f"Invalid release ZIP contents: {name}")


def installable_binary_digest(path, core, signed_size, expected_sha256=None, observe=None):
    """Check the same single local ZIP entry that Android's ZipInputStream will read."""
    require(valid_size(signed_size) and signed_size <= MAX_CORE_ZIP_BYTES,
            f"Core ZIP exceeds Android installation limit: {path.name}")
    member = f"{core}_libretro_android.so"
    try:
        with release_file(path, signed_size, observe) as (stream, size):
            if expected_sha256 is not None:
                require(digest_release_stream(stream, size, path.name) == expected_sha256,
                        f"Staged core ZIP hash/size mismatch: {path.name}")
            validate_single_zip_directory(stream, size, path.name)
            with zipfile.ZipFile(stream) as archive:
                require(archive.namelist() == [member], f"Invalid release ZIP contents: {path.name}")
                info = archive.getinfo(member)
                require(0 < info.file_size <= MAX_CORE_BINARY_BYTES,
                        f"Core binary exceeds Android installation limit or is empty: {path.name}")
                # Published ZIPs are seekable, single-member zip -X archives. Do not
                # trust the central directory alone: Android reads local headers.
                require(info.header_offset == 0 and info.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                        and info.flag_bits & ~0x806 == 0,
                        f"Unsupported release ZIP layout: {path.name}")
                stream.seek(0)
                header = stream.read(30)
                require(len(header) == 30, f"Incomplete release ZIP header: {path.name}")
                magic, _, flags, method, _, _, crc, compressed, expanded, name_len, extra_len = struct.unpack(
                    "<4s5H3I2H", header)
                require(magic == b"PK\x03\x04" and flags == info.flag_bits and method == info.compress_type
                        and crc == info.CRC and compressed == info.compress_size and expanded == info.file_size
                        and stream.read(name_len) == member.encode("ascii"),
                        f"Local and central ZIP headers differ: {path.name}")
                stream.seek(extra_len, 1)
                require(stream.tell() + compressed == archive.start_dir,
                        f"Invalid release ZIP local entry extent: {path.name}")
                digest = hashlib.sha256()
                total = 0
                actual_crc = 0

                def consume(block):
                    nonlocal total, actual_crc
                    total += len(block)
                    require(total <= MAX_CORE_BINARY_BYTES and total <= expanded,
                            f"Core binary exceeds Android installation limit: {path.name}")
                    digest.update(block)
                    actual_crc = zlib.crc32(block, actual_crc)

                decoder = zlib.decompressobj(-15) if method == zipfile.ZIP_DEFLATED else None
                remaining = compressed
                while remaining:
                    raw = stream.read(min(64 * 1024, remaining))
                    require(bool(raw), f"Incomplete release ZIP data: {path.name}")
                    remaining -= len(raw)
                    if decoder is None:
                        consume(raw)
                        continue
                    while raw:
                        # Bound actual output, not merely the declared central-directory size.
                        consume(decoder.decompress(raw, min(64 * 1024, MAX_CORE_BINARY_BYTES - total + 1)))
                        require(not decoder.unused_data, f"Trailing compressed core data: {path.name}")
                        raw = decoder.unconsumed_tail
                if decoder is not None:
                    # A max_length-limited call may have pending output even after
                    # consuming its last input byte. Drain without an unbounded flush.
                    while not decoder.eof:
                        block = decoder.decompress(b"", min(64 * 1024, MAX_CORE_BINARY_BYTES - total + 1))
                        require(bool(block) or decoder.eof, f"Incomplete deflate stream: {path.name}")
                        consume(block)
                    require(not decoder.unused_data, f"Trailing compressed core data: {path.name}")
                require(total == expanded and actual_crc == crc, f"Core binary size or CRC mismatch: {path.name}")
                return digest.hexdigest()
    except (zipfile.BadZipFile, zlib.error, struct.error) as error:
        raise ValueError(f"Invalid release ZIP contents: {path.name}") from error


def validate_snapshot(directory, matrix, reuse, desired, profile, tag):
    """Reconcile the full catalog, immutable plan, evidence, and exact staged files.

    Source archives from historical releases are not uploaded again; stage_reuse
    has already verified their signed references. This gate verifies every file
    that will actually be uploaded, including deduplicated new source packages.
    """
    require(profile in PROFILES and isinstance(tag, str) and TAG.fullmatch(tag), "Invalid public release identity")
    prefix = "cores-" if profile == "baseline" else f"core-experiments-{profile}--"
    require(tag.startswith(prefix), "Release tag/profile mismatch")
    wanted = unique_entries(desired["include"], profile)
    built = unique_entries(matrix["include"], profile)
    require(wanted and all(job.get("profile") == profile for job in wanted.values()), "Invalid full catalog plan")
    require(isinstance(reuse, list), "Expected a list of reused core entries")
    reused = unique_entries([record["entry"] for record in reuse], profile)
    require(not built.keys() & reused.keys() and built.keys() | reused.keys() == wanted.keys(),
            "Build/reuse plan does not exactly cover the full catalog")
    for key, job in built.items():
        require({k: v for k, v in job.items() if k != "fingerprint"} == wanted[key]
                and valid_digest(job.get("fingerprint")), f"Build recipe differs from full catalog: {key}")
    require(not directory.is_symlink() and directory.is_dir(), "Invalid release staging directory")
    root_identity = stat_identity(directory.stat(follow_symlinks=False))
    observations = {}

    def observe(path, identity):
        require(path.parent == directory and path.name not in observations,
                f"Unexpected release snapshot observation: {path.name}")
        observations[path.name] = identity

    manifest_path = regular(directory / "manifest.json")
    manifest_raw = read_release_file(manifest_path, MAX_INDEX_BYTES, observe)
    manifest = strict_json(manifest_raw)
    signature_raw = read_release_file(directory / "manifest.json.sig", MAX_INDEX_BYTES, observe)
    validate_index_payload_size(manifest_raw, signature_raw)
    validate_publishable_manifest(manifest, profile)
    require(type(manifest.get("version")) is int and manifest["version"] == 1
            and manifest.get("tag") == tag and manifest.get("profile") == profile,
            "Manifest release identity mismatch")
    entries = unique_entries(manifest.get("cores"), profile)
    require(entries.keys() == wanted.keys(), "Manifest does not exactly cover the full catalog")
    evidence_path = regular(directory / "build-evidence.json")
    evidence_raw = read_release_file(evidence_path, MAX_RELEASE_EVIDENCE_BYTES, observe)
    evidence = strict_json(evidence_raw)
    require(type(evidence.get("version")) is int and evidence["version"] == 1
            and evidence.get("device_validation") is None
            and hashlib.sha256(evidence_raw).hexdigest() == manifest.get("build_evidence_sha256"),
            "Build evidence identity or hash mismatch")
    require(evidence.get("reused") == [{"tag": record["tag"], "entry": record["entry"]} for record in reuse],
            "Reuse evidence differs from planned records")
    builds = evidence.get("builds")
    require(isinstance(builds, dict) and builds.keys() == {job["artifact"] for job in built.values()},
            "Build evidence does not exactly cover the build matrix")
    expected = {}

    def expect(name, sha, size):
        require(isinstance(name, str) and valid_digest(sha) and valid_size(size), "Invalid release asset metadata")
        record = {"sha256": sha, "size": size}
        require(name not in expected or expected[name] == record, f"Conflicting asset identity: {name}")
        expected[name] = record

    for key, entry in entries.items():
        core, abi = key
        name = f"{abi}--{core}_libretro_android.so.zip"
        require(entry.get("asset") == name and valid_digest(entry.get("fingerprint")), f"Invalid binary entry: {key}")
        expect(name, entry.get("sha256"), entry.get("size"))
        binary_digest = installable_binary_digest(directory / name, core, entry["size"], entry["sha256"], observe)
        source_sha = entry.get("source_sha256")
        source_name = entry.get("source_asset")
        source_tag = entry.get("source_tag")
        require(valid_digest(source_sha) and valid_size(entry.get("source_size"))
                and isinstance(source_name, str) and source_name in {
                    f"{abi}--{core}-source.tar.gz", f"source-{source_sha}.tar.gz"}
                and isinstance(source_tag, str) and TAG.fullmatch(source_tag), f"Invalid source entry: {key}")
        if key in reused:
            require(entry == reused[key] and source_tag != tag, f"Reused manifest entry differs from signed plan: {key}")
            if entry.get("binary_sha256") is not None:
                require(binary_digest == entry["binary_sha256"], f"Reused ZIP does not contain the verified binary: {name}")
            continue
        job = built[key]
        report = builds[job["artifact"]]
        require(isinstance(report, dict) and all(entry.get(k) == job.get(k) for k in ("commit", "repo", "fingerprint"))
                and all(entry.get(k) == report.get(k) for k in ("binary_sha256", "build_report_sha256", "source_sha256", "source_size", "device_proof_sha256"))
                and entry.get("device_proof_sha256") is None
                and valid_digest(report.get("binary_sha256")) and valid_digest(report.get("build_report_sha256"))
                and isinstance(report.get("report_json"), str)
                and hashlib.sha256(report["report_json"].encode()).hexdigest() == report["build_report_sha256"],
                f"Manifest is not bound to verified build evidence: {key}")
        require(source_tag == tag and source_name == f"source-{source_sha}.tar.gz", f"New source archive identity mismatch: {key}")
        expect(source_name, source_sha, entry["source_size"])
        require(binary_digest == report["binary_sha256"],
                f"Release ZIP does not contain the verified binary: {name}")
    expected["build-evidence.json"] = {"sha256": hashlib.sha256(evidence_raw).hexdigest(), "size": len(evidence_raw)}
    expected["manifest.json"] = {"sha256": hashlib.sha256(manifest_raw).hexdigest(), "size": len(manifest_raw)}
    expected["manifest.json.sig"] = {"sha256": hashlib.sha256(signature_raw).hexdigest(), "size": len(signature_raw)}
    require({path.name for path in directory.iterdir()} == expected.keys(), "Unexpected or missing staged release assets")
    for name, record in expected.items():
        # ZIPs and metadata were already hashed through their admitted
        # descriptors. Only source packages still require a full hash pass.
        if name not in observations:
            require(file_record(directory / name, record["size"], observe) == record,
                    f"Staged release asset hash/size mismatch: {name}")
    require(observations.keys() == expected.keys(), "Incomplete release file observations")
    for name, observed in observations.items():
        check_release_file_identity(directory / name, observed)
    require(stat_identity(directory.stat(follow_symlinks=False)) == root_identity,
            "Release staging directory changed during validation")
    return expected


def verify_upload(inventory, metadata, pages, tag, draft, prerelease, release_id):
    """Check every uploaded byte identity, using the paginated REST asset list."""
    require(isinstance(metadata, dict) and type(metadata.get("id")) is int and metadata["id"] == release_id
            and metadata.get("tag_name") == tag and metadata.get("draft") is draft
            and metadata.get("prerelease") is prerelease, "Uploaded release identity or visibility mismatch")
    require(isinstance(pages, list) and all(isinstance(page, list) for page in pages), "Invalid release asset pages")
    assets = {}
    for page in pages:
        for asset in page:
            require(isinstance(asset, dict) and isinstance(asset.get("name"), str), "Invalid uploaded asset")
            name = asset["name"]
            require(name not in assets, f"Duplicate uploaded asset: {name}")
            assets[name] = asset
    require(isinstance(inventory, dict) and inventory and assets.keys() == inventory.keys(), "Uploaded asset inventory mismatch")
    for name, record in inventory.items():
        asset = assets[name]
        require(isinstance(record, dict) and valid_digest(record.get("sha256")) and valid_size(record.get("size"))
                and asset.get("state") == "uploaded" and type(asset.get("size")) is int
                and asset["size"] == record["size"] and asset.get("digest") == "sha256:" + record["sha256"],
                f"Uploaded asset hash/size/state mismatch: {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    validate = sub.add_parser("validate")
    for flag in ("directory", "matrix", "reuse", "catalog"):
        validate.add_argument("--" + flag, type=Path, required=True)
    validate.add_argument("--profile", choices=sorted(PROFILES), required=True)
    validate.add_argument("--tag", required=True)
    remote = sub.add_parser("verify-upload")
    for flag in ("inventory", "metadata", "assets"):
        remote.add_argument("--" + flag, type=Path, required=True)
    remote.add_argument("--tag", required=True)
    remote.add_argument("--release-id", type=int, required=True)
    for flag in ("draft", "prerelease"):
        remote.add_argument("--" + flag, choices=("true", "false"), required=True)
    args = parser.parse_args()
    if args.action == "validate":
        from core_build_policy import plan
        catalog = strict_json(args.catalog.read_bytes())
        desired = plan(catalog, "push", "refs/heads/main", args.profile == "baseline", profile=args.profile)
        result = validate_snapshot(args.directory, strict_json(args.matrix.read_bytes()),
                                   json.loads(args.reuse.read_text()), desired, args.profile, args.tag)
        print(json.dumps(result, sort_keys=True, separators=(",", ":")))
    else:
        verify_upload(strict_json(args.inventory.read_bytes()), strict_json(args.metadata.read_bytes()),
                      json.loads(args.assets.read_text()), args.tag, args.draft == "true",
                      args.prerelease == "true", args.release_id)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile) as error:
        sys.exit(f"Core release snapshot: {error}")
