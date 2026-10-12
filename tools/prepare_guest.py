#!/usr/bin/env python3
"""Build a deterministic ARM64 terminal rootfs from pinned Alpine APK payloads."""

from __future__ import annotations

import argparse
import base64
import gzip
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import posixpath
import re
import shutil
import sys
import tarfile
import tempfile
import time
import urllib.error
import urllib.request
import zlib

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
from tools import fetch_runtime

LOCK_PATH = ROOT / "third_party/terminal.lock.json"
MAX_COMPRESSED = 16 * 1024 * 1024
MAX_TAR = 128 * 1024 * 1024
APK_BASE = "https://dl-cdn.alpinelinux.org/alpine/v3.22/"
CONTROL_NAMES = {".PKGINFO", ".INSTALL", ".pre-install", ".post-install", ".pre-upgrade", ".post-upgrade", ".pre-deinstall", ".post-deinstall", ".trigger"}


class GuestError(ValueError):
    """A guest dependency, archive or integrity check failed."""


def parse_records(text: str) -> list[dict]:
    return [{line[0]: line[2:] for line in record.splitlines()
             if len(line) > 2 and line[1] == ":"}
            for record in text.split("\n\n") if "\nP:" in "\n" + record]


def dependency(value: str) -> tuple[str, str | None]:
    match = re.fullmatch(r"([^<>=~!]+)(?:=(.+))?", value)
    if not match:
        raise GuestError(f"Unsupported dependency constraint: {value}")
    return match[1], match[2]


def provides(record: dict) -> dict:
    result = {record["P"]: record["V"]}
    result.update(dependency(item) for item in record.get("p", "").split())
    return result


def resolve_dependencies(index: list[dict], installed: list[dict], requested: list[str]) -> list[dict]:
    known = {}
    for record in installed:
        known.update(provides(record))
    chosen = {}
    pending = list(requested)
    while pending:
        requirement = pending.pop(0)
        name, version = dependency(requirement)
        if name in known and (version is None or known[name] == version):
            continue
        candidates = [record for record in index if name in provides(record)
                      and (version is None or provides(record)[name] == version)]
        exact = [record for record in candidates if record["P"] == name]
        candidates = exact or candidates
        if len(candidates) != 1:
            raise GuestError(f"Missing or ambiguous dependency: {requirement}")
        selected = candidates[0]
        if selected["P"] in chosen:
            raise GuestError(f"Conflicting dependency: {requirement}")
        if selected["P"] in {record["P"] for record in installed}:
            raise GuestError(f"Dependency would replace a base package: {requirement}")
        chosen[selected["P"]] = selected
        known.update(provides(selected))
        pending.extend(selected.get("D", "").split())
    return [chosen[name] for name in sorted(chosen)]


def gzip_members(data: bytes, *, max_tar: int = MAX_TAR) -> list[tuple[bytes, bytes]]:
    members = []
    remaining = data
    while remaining:
        try:
            decoder = zlib.decompressobj(16 + zlib.MAX_WBITS)
            unpacked = decoder.decompress(remaining, max_tar + 1)
        except zlib.error as error:
            raise GuestError(f"Invalid gzip member: {error}") from error
        if len(unpacked) > max_tar or not decoder.eof:
            raise GuestError("Truncated or oversized gzip member")
        consumed = len(remaining) - len(decoder.unused_data)
        if consumed <= 0 or len(members) >= 4:
            raise GuestError("Unsupported concatenated gzip layout")
        members.append((remaining[:consumed], unpacked))
        remaining = decoder.unused_data
    return members


def verify_apk(data: bytes, package: dict, *, max_compressed: int = MAX_COMPRESSED,
               max_tar: int = MAX_TAR) -> bytes:
    if len(data) != package["size_bytes"] or len(data) > max_compressed:
        raise GuestError(f"APK size mismatch: {package['name']}")
    if hashlib.sha256(data).hexdigest() != package["sha256"]:
        raise GuestError(f"APK SHA-256 mismatch: {package['name']}")
    members = gzip_members(data, max_tar=max_tar)
    if len(members) != 3:
        raise GuestError("Expected signed APK v2 signature/control/data members")
    with tarfile.open(fileobj=io.BytesIO(members[0][1]), mode="r:") as archive:
        signatures = archive.getmembers()
        if not signatures or not all(item.isfile() and item.name.startswith(".SIGN.") for item in signatures):
            raise GuestError("Invalid APK signature member")
    checksum = "Q1" + base64.b64encode(hashlib.sha1(members[1][0]).digest()).decode()
    if checksum != package["apk_checksum"]:
        raise GuestError(f"APKINDEX control checksum mismatch: {package['name']}")
    with tarfile.open(fileobj=io.BytesIO(members[1][1]), mode="r:") as archive:
        entries = [item for item in archive if item.name == ".PKGINFO"]
        if len(entries) != 1 or not entries[0].isfile() or entries[0].size > 1024 * 1024:
            raise GuestError("APK control must contain one regular .PKGINFO")
        fields = {}
        with archive.extractfile(entries[0]) as source:
            for line in source.read().decode().splitlines():
                if " = " in line and not line.startswith("#"):
                    key, value = line.split(" = ", 1)
                    fields.setdefault(key, []).append(value)
    for field, expected in (("pkgname", package["name"]), ("pkgver", package["version"]), ("arch", package["architecture"])):
        if fields.get(field) != [expected]:
            raise GuestError(f"APK {field} mismatch: {package['name']}")
    if fields.get("datahash") != [hashlib.sha256(members[2][0]).hexdigest()]:
        raise GuestError(f"APK datahash mismatch: {package['name']}")
    return members[2][1]


def safe_name(name: str) -> str:
    path = PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts or "\\" in name or "\x00" in name:
        raise GuestError(f"Unsafe archive path: {name}")
    return path.as_posix().removeprefix("./")


def safe_extract(data: bytes, root: Path, *, max_tar: int = MAX_TAR) -> None:
    """Unpack data only; never follow a host-side symlink during a write."""
    root.mkdir(parents=True, exist_ok=True)
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
        for item in archive:
            name = safe_name(item.name)
            if name == "." or name in CONTROL_NAMES or name.startswith(".SIGN."):
                continue
            destination = root / name
            for parent in destination.relative_to(root).parents:
                if (root / parent).is_symlink():
                    raise GuestError(f"Archive path crosses a symlink: {name}")
            if destination.is_symlink() and not item.issym():
                destination.unlink()
            parent = root
            for component in destination.parent.relative_to(root).parts:
                parent /= component
                if not parent.exists():
                    parent.mkdir()
                    parent.chmod(0o755)
            if item.isdir():
                destination.mkdir(exist_ok=True)
                destination.chmod(item.mode & 0o777)
            elif item.isfile():
                if item.size > max_tar:
                    raise GuestError(f"Oversized archive file: {name}")
                with archive.extractfile(item) as source:
                    header = source.read(64)
                    if header.startswith(b"\x7fELF"):
                        try:
                            fetch_runtime.verify_elf(header, name)
                        except fetch_runtime.ArtifactError as error:
                            raise GuestError(str(error)) from error
                    with tempfile.NamedTemporaryFile(dir=destination.parent, delete=False) as target:
                        replacement = Path(target.name)
                        try:
                            target.write(header)
                            shutil.copyfileobj(source, target)
                            target.close()
                            replacement.chmod(item.mode & 0o777)
                            os.replace(replacement, destination)
                        finally:
                            replacement.unlink(missing_ok=True)
            elif item.issym():
                target = item.linkname
                logical = posixpath.normpath(target.lstrip("/") if target.startswith("/") else posixpath.join(posixpath.dirname(name), target))
                if logical == ".." or logical.startswith("../") or "\x00" in target or "\\" in target:
                    raise GuestError(f"Escaping symlink target: {name}")
                if destination.exists() or destination.is_symlink():
                    destination.unlink()
                destination.symlink_to(target)
                if os.chmod in os.supports_follow_symlinks:
                    os.chmod(destination, item.mode & 0o777, follow_symlinks=False)
            elif item.islnk():
                target = root / safe_name(item.linkname)
                if target.is_symlink() or not target.is_file() or not target.resolve().is_relative_to(root.resolve()):
                    raise GuestError(f"Unsafe hardlink target: {name}")
                if destination.exists():
                    destination.unlink()
                os.link(target, destination)
            else:
                raise GuestError(f"Unsupported special archive member: {name}")


def pack_rootfs(root: Path, destination: Path) -> None:
    with destination.open("wb") as raw:
        with gzip.GzipFile(fileobj=raw, filename="", mode="wb", mtime=0, compresslevel=9) as compressed:
            with tarfile.open(fileobj=compressed, mode="w", format=tarfile.USTAR_FORMAT) as archive:
                for path in sorted(root.rglob("*")):
                    info = archive.gettarinfo(str(path), arcname=path.relative_to(root).as_posix())
                    info.uid = info.gid = info.mtime = 0
                    info.uname = info.gname = ""
                    if info.isfile():
                        with path.open("rb") as source:
                            archive.addfile(info, source)
                    else:
                        archive.addfile(info)


def package_record(package: dict) -> dict:
    return {"P": package["name"], "V": package["version"],
            "p": " ".join(package["provides"]), "D": " ".join(package["dependencies"])}


def load_lock(path: Path | None = None, *, max_compressed: int = MAX_COMPRESSED,
              lock: dict | None = None) -> dict:
    if lock is None:
        lock = json.loads((path or LOCK_PATH).read_text(encoding="utf-8"))
    if lock.get("schema_version") != 1 or not isinstance(lock.get("packages"), list):
        raise GuestError("Invalid terminal lock schema")
    names = set()
    for package in lock["packages"]:
        name, version = package["name"], package["version"]
        if not re.fullmatch(r"[a-z0-9][a-z0-9+_.-]*", name) or not re.fullmatch(r"[A-Za-z0-9_.+-]+", version) or name in names:
            raise GuestError("Invalid or duplicate locked package")
        names.add(name)
        if package["repository"] not in ("main", "community") or package["architecture"] not in ("aarch64", "noarch"):
            raise GuestError(f"Invalid locked repository or architecture: {name}")
        expected = f"{APK_BASE}{package['repository']}/aarch64/{name}-{version}.apk"
        if package["url"] != expected or not re.fullmatch(r"[0-9a-f]{64}", package["sha256"]):
            raise GuestError(f"Invalid fixed HTTPS source or SHA-256: {name}")
        if type(package["size_bytes"]) is not int or not 0 < package["size_bytes"] <= max_compressed:
            raise GuestError(f"Invalid bounded package size: {name}")
    return lock


def fetch_package(package: dict, directory: Path, *, max_compressed: int = MAX_COMPRESSED,
                  max_tar: int = MAX_TAR) -> bytes:
    if directory.is_symlink():
        raise GuestError("Package cache directory must not be a symlink")
    destination = directory / f"{package['name']}-{package['version']}.apk"
    if destination.is_symlink():
        raise GuestError("Package cache must not be a symlink")
    if destination.is_file() and destination.stat().st_size == package["size_bytes"]:
        cached = destination.read_bytes()
        try:
            verify_apk(cached, package, max_compressed=max_compressed, max_tar=max_tar)
            return cached
        except GuestError:
            pass
    directory.mkdir(parents=True, exist_ok=True)
    request = urllib.request.Request(package["url"], headers={"User-Agent": "loopy-desktop-guest/1"})
    opener = urllib.request.build_opener(fetch_runtime.RejectRedirects())
    started = time.monotonic()
    chunks, total = [], 0
    try:
        with opener.open(request, timeout=30) as response:
            if response.geturl() != package["url"]:
                raise GuestError("Package download escaped its locked HTTPS URL")
            length = response.headers.get("Content-Length")
            if length is not None and int(length) != package["size_bytes"]:
                raise GuestError("Package download size mismatch")
            while True:
                chunk = response.read1(min(65536, package["size_bytes"] + 1 - total))
                if time.monotonic() - started > 180:
                    raise GuestError("Package download time limit exceeded")
                if not chunk:
                    break
                total += len(chunk)
                if total > package["size_bytes"]:
                    raise GuestError("Package download size limit exceeded")
                chunks.append(chunk)
    except (OSError, ValueError, urllib.error.URLError) as error:
        if isinstance(error, urllib.error.HTTPError):
            error.close()
        raise GuestError(f"Cannot fetch {package['name']}: {error}") from error
    data = b"".join(chunks)
    verify_apk(data, package, max_compressed=max_compressed, max_tar=max_tar)
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as target:
        temporary = Path(target.name)
        target.write(data)
        target.flush()
        os.fsync(target.fileno())
    try:
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)
    return data


def prepare_guest(output: Path | None = None) -> dict:
    lock = load_lock()
    output = (output or ROOT / "build/guest").expanduser().resolve()
    base = ROOT / "build/runtime/rootfs.tar.gz"
    if not base.is_file() or base.is_symlink() or base.stat().st_size != lock["base"]["size_bytes"] or hashlib.sha256(base.read_bytes()).hexdigest() != lock["base"]["sha256"]:
        raise GuestError("Base rootfs must match the pinned minirootfs; run tools/fetch_runtime.py")
    with gzip.open(base, "rb") as source:
        base_tar = source.read(MAX_TAR + 1)
    if len(base_tar) > MAX_TAR:
        raise GuestError("Base rootfs exceeds decompression limit")
    with tarfile.open(fileobj=io.BytesIO(base_tar), mode="r:") as archive:
        installed = parse_records(archive.extractfile("./lib/apk/db/installed").read().decode())
    packages = [package_record(item) for item in lock["packages"]]
    resolved = resolve_dependencies(packages, installed, lock["requested"])
    if {item["P"] for item in resolved} != {item["name"] for item in lock["packages"]}:
        raise GuestError("Terminal lock contains packages outside the dependency closure")
    output.mkdir(parents=True, exist_ok=True)
    payloads = [(item, verify_apk(fetch_package(item, output / "packages"), item)) for item in lock["packages"]]
    with tempfile.TemporaryDirectory(prefix=".prepare-", dir=output) as temporary:
        stage = Path(temporary)
        root = stage / "rootfs"
        safe_extract(base_tar, root)
        for package, data_tar in payloads:
            safe_extract(data_tar, root)
        notice = ["Pinned Alpine ARM64 terminal payloads; package scripts/triggers were not executed.",
                  "Base APK installed database is preserved; added payloads are recorded in terminal.lock.json.",
                  "Q1 verifies compressed control SHA1; datahash verifies compressed data SHA256.",
                  "Pinned HTTPS/SHA256 provenance is checked; RSA package signatures are not independently verified."]
        notice.extend(f"{item['name']} {item['version']} | {item['license']} | {item['source']}" for item in lock["packages"])
        metadata = io.BytesIO()
        with tarfile.open(fileobj=metadata, mode="w") as archive:
            directory = tarfile.TarInfo("usr/share/loopy")
            directory.type, directory.mode = tarfile.DIRTYPE, 0o755
            archive.addfile(directory)
            for name, content in (("terminal.lock.json", json.dumps(lock, sort_keys=True, indent=2) + "\n"),
                                  ("TERMINAL-NOTICE.txt", "\n".join(notice) + "\n")):
                data = content.encode("utf-8")
                entry = tarfile.TarInfo("usr/share/loopy/" + name)
                entry.mode, entry.size = 0o644, len(data)
                archive.addfile(entry, io.BytesIO(data))
        safe_extract(metadata.getvalue(), root)
        packed = stage / "rootfs.tar.gz"
        pack_rootfs(root, packed)
        receipt = {"schema_version": 1, "rootfs": str(output / "rootfs.tar.gz"),
                   "sha256": hashlib.sha256(packed.read_bytes()).hexdigest(), "size_bytes": packed.stat().st_size,
                   "base_sha256": lock["base"]["sha256"], "terminal": "foot", "added_packages": len(payloads),
                   "package_scripts_executed": False, "apk_database": "base preserved; added payloads tracked by terminal.lock.json",
                   "packages": [{key: item[key] for key in ("name", "version", "sha256", "license")} for item in lock["packages"]]}
        os.replace(packed, output / "rootfs.tar.gz")
        temporary_receipt = stage / "receipt.json"
        temporary_receipt.write_text(json.dumps(receipt, indent=2) + "\n")
        os.replace(temporary_receipt, output / "receipt.json")
    return receipt


def main() -> int:
    parser = argparse.ArgumentParser(description="Prepare pinned foot and fonts in a separate ARM64 guest rootfs")
    parser.add_argument("--output", type=Path, help="Output directory (default: build/guest)")
    args = parser.parse_args()
    try:
        receipt = prepare_guest(args.output)
    except (OSError, ValueError, tarfile.TarError) as error:
        print(f"Guest preparation failed: {error}", file=sys.stderr)
        return 1
    print(json.dumps(receipt, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
