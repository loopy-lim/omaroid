#!/usr/bin/env python3
"""Prepare a separate pinned Sway desktop image without executing guest code."""

from __future__ import annotations

import argparse
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import sys
import tarfile
import tempfile

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
from tools import prepare_guest as guest

LOCK_PATH = ROOT / "third_party/desktop.lock.json"
MAX_COMPRESSED = 128 * 1024 * 1024
MAX_ARCHIVE = 512 * 1024 * 1024
MAX_ROOTFS = 1024 * 1024 * 1024
MAX_ENTRIES = 30000
MAX_CONFIG = 16 * 1024 * 1024
PROGRAMS = ("sway", "swaymsg", "swaybar", "swaybg", "wmenu", "wmenu-run",
            "foot", "nvim", "btop", "yazi", "wl-copy", "wl-paste", "git", "python3", "wtype",
            "mousepad", "thunar", "dbus-run-session", "geany", "ssh", "scp", "sftp", "ssh-keygen", "remmina")
BROWSER = "usr/libexec/webkit2gtk-4.1/MiniBrowser"


def resolve_desktop(index: list[dict], installed: list[dict], requested: list[str]) -> list[dict]:
    """Resolve locked APK dependencies, including the numeric minimums used by Python."""
    known, chosen, pending, conflicts = {}, {}, list(requested), []
    for record in installed:
        known.update(guest.provides(record))

    def satisfies(actual, required, operator):
        if required is None:
            return True
        if operator is None:
            return actual == required
        match = re.fullmatch(r"(\d+(?:\.\d+)*)(?:-r\d+)?", actual or "")
        if not match:
            return False
        actual_parts = tuple(map(int, match[1].split(".")))
        required_parts = tuple(map(int, required.split(".")))
        if operator == "~":
            return actual_parts[:len(required_parts)] == required_parts
        return actual_parts >= required_parts

    while pending:
        requirement = pending.pop(0)
        negative = requirement.startswith("!")
        constraint = requirement[1:] if negative else requirement
        match = re.fullmatch(r"([a-z0-9+_.-]+)(>=|~)(\d+(?:\.\d+)*)", constraint)
        if match:
            name, operator, version = match.groups()
        else:
            name, version = guest.dependency(constraint)
            operator = None
        if negative:
            conflicts.append((name, version, operator, requirement))
            if name in known and satisfies(known[name], version, operator):
                raise guest.GuestError(f"Conflicting negative dependency: {requirement}")
            continue
        if name in known:
            if satisfies(known[name], version, operator):
                continue
            raise guest.GuestError(f"Conflicting or unsatisfied minimum dependency: {requirement}")
        candidates = [p for p in index if name in guest.provides(p)
                      and satisfies(guest.provides(p)[name], version, operator)]
        exact = [p for p in candidates if p["P"] == name]
        candidates = exact or candidates
        if len(candidates) != 1:
            raise guest.GuestError(f"Missing or ambiguous desktop dependency: {requirement}")
        selected = candidates[0]
        if selected["P"] in chosen or selected["P"] in {p["P"] for p in installed}:
            raise guest.GuestError(f"Desktop dependency would replace a pinned package: {requirement}")
        chosen[selected["P"]] = selected
        known.update(guest.provides(selected))
        for forbidden, required, comparison, raw in conflicts:
            if forbidden in known and satisfies(known[forbidden], required, comparison):
                raise guest.GuestError(f"Conflicting negative dependency: {raw}")
        pending.extend(selected.get("D", "").split())
    return [chosen[name] for name in sorted(chosen)]


def load_desktop_lock(path: Path | None = None, *, content: bytes | None = None) -> dict:
    lock = json.loads(content if content is not None else (path or LOCK_PATH).read_bytes())
    if lock.get("schema_version") != 1 or not isinstance(lock.get("packages"), list):
        raise guest.GuestError("Invalid desktop lock schema")
    names = set()
    for package in lock["packages"]:
        name, version = package["name"], package["version"]
        # Alpine legitimately ships mixed-case names such as libSvtAv1Enc.
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9+_.-]*", name) or not re.fullmatch(r"[A-Za-z0-9_.+-]+", version) or name in names:
            raise guest.GuestError("Invalid or duplicate locked package")
        names.add(name)
        if package["repository"] not in ("main", "community") or package["architecture"] not in ("aarch64", "noarch"):
            raise guest.GuestError(f"Invalid locked repository or architecture: {name}")
        url = f"{guest.APK_BASE}{package['repository']}/aarch64/{name}-{version}.apk"
        if package["url"] != url or not re.fullmatch(r"[0-9a-f]{64}", package["sha256"]):
            raise guest.GuestError(f"Invalid fixed HTTPS source or SHA-256: {name}")
        if type(package["size_bytes"]) is not int or not 0 < package["size_bytes"] <= MAX_COMPRESSED:
            raise guest.GuestError(f"Invalid bounded package size: {name}")
    return lock


def config_archive(directory: Path) -> tuple[bytes, dict]:
    if directory.is_symlink() or not directory.is_dir():
        raise guest.GuestError(f"Desktop config directory is missing or a symlink: {directory}")
    output, files, total = io.BytesIO(), [], 0
    with tarfile.open(fileobj=output, mode="w", format=tarfile.USTAR_FORMAT) as archive:
        for path in sorted(directory.rglob("*")):
            relative = path.relative_to(directory).as_posix()
            if "__pycache__" in path.relative_to(directory).parts or path.suffix == ".pyc" or path.name == ".DS_Store":
                continue
            info = path.lstat()
            if not stat.S_ISDIR(info.st_mode) and not stat.S_ISREG(info.st_mode):
                raise guest.GuestError(f"Desktop config contains a symlink or special file: {relative}")
            if stat.S_ISDIR(info.st_mode):
                continue
            total += info.st_size
            if total > MAX_CONFIG or len(files) >= 1024:
                raise guest.GuestError("Desktop config exceeds its size or entry limit")
            data = path.read_bytes()
            mode = stat.S_IMODE(info.st_mode) & 0o777
            files.append({"path": relative, "mode": mode, "size_bytes": len(data),
                          "sha256": hashlib.sha256(data).hexdigest()})
            entry = tarfile.TarInfo(relative)
            entry.mode, entry.size = mode, len(data)
            archive.addfile(entry, io.BytesIO(data))
    if not files:
        raise guest.GuestError("Desktop config directory contains no files")
    canonical = json.dumps(files, sort_keys=True, separators=(",", ":")).encode()
    return output.getvalue(), {"sha256": hashlib.sha256(canonical).hexdigest(), "files": files}


def check_budget(root: Path, max_bytes: int, max_entries: int) -> dict:
    total, count, inodes = 0, 0, set()
    for path in root.rglob("*"):
        count += 1
        info = path.lstat()
        inode = (info.st_dev, info.st_ino)
        if stat.S_ISREG(info.st_mode) and inode not in inodes:
            total += info.st_size
            inodes.add(inode)
        if total > max_bytes:
            raise guest.GuestError(f"Desktop rootfs size limit exceeded: {total} > {max_bytes}")
        if count > max_entries:
            raise guest.GuestError(f"Desktop rootfs entry limit exceeded: {count} > {max_entries}")
    return {"file_bytes": total, "entries": count}


def metadata_archive(lock: dict, config: dict) -> bytes:
    notice = ["Pinned official Alpine ARM64 desktop payloads; package scripts/triggers were not executed.",
              "Base APK database is preserved; added payloads are tracked by desktop.lock.json.",
              "SHA256, APKINDEX Q1 and APK datahash are verified; RSA signatures are not independently verified."]
    notice.extend(f"{p['name']} {p['version']} | {p['license']} | {p['source']}" for p in lock["packages"])
    result = io.BytesIO()
    with tarfile.open(fileobj=result, mode="w") as archive:
        directory = tarfile.TarInfo("usr/share/loopy")
        directory.type, directory.mode = tarfile.DIRTYPE, 0o755
        archive.addfile(directory)
        for name, content in (("desktop.lock.json", json.dumps(lock, sort_keys=True, indent=2)),
                              ("desktop-config.json", json.dumps(config, sort_keys=True, indent=2)),
                              ("DESKTOP-NOTICE.txt", "\n".join(notice))):
            data = (content + "\n").encode()
            entry = tarfile.TarInfo("usr/share/loopy/" + name)
            entry.mode, entry.size = 0o644, len(data)
            archive.addfile(entry, io.BytesIO(data))
    return result.getvalue()


def prepare_desktop(output: Path | None = None, *, workspace: Path = ROOT,
                    lock_path: Path | None = None, config: Path | None = None,
                    max_rootfs_bytes: int = MAX_ROOTFS, max_entries: int = MAX_ENTRIES) -> dict:
    locked = lock_path or LOCK_PATH
    locked_bytes = locked.read_bytes()
    lock = load_desktop_lock(locked, content=locked_bytes)
    config_data, config_receipt = config_archive(config or workspace / "guest/desktop")
    base = workspace / "build/runtime/rootfs.tar.gz"
    if base.is_symlink() or not base.is_file() or base.stat().st_size != lock["base"]["size_bytes"]:
        raise guest.GuestError("Desktop base rootfs must match the pinned minirootfs")
    if hashlib.sha256(base.read_bytes()).hexdigest() != lock["base"]["sha256"]:
        raise guest.GuestError("Desktop base rootfs SHA-256 mismatch")
    with gzip.open(base, "rb") as source:
        base_tar = source.read(guest.MAX_TAR + 1)
    if len(base_tar) > guest.MAX_TAR:
        raise guest.GuestError("Desktop base rootfs exceeds decompression limit")
    with tarfile.open(fileobj=io.BytesIO(base_tar)) as archive:
        installed = guest.parse_records(archive.extractfile("./lib/apk/db/installed").read().decode())
    resolved = resolve_desktop([guest.package_record(p) for p in lock["packages"]],
                               installed, lock["requested"])
    if {p["P"] for p in resolved} != {p["name"] for p in lock["packages"]}:
        raise guest.GuestError("Desktop lock contains packages outside the dependency closure")
    output = (output or workspace / "build/desktop").expanduser().resolve()
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".prepare-", dir=output) as temporary:
        stage, root = Path(temporary), Path(temporary) / "rootfs"
        guest.safe_extract(base_tar, root)
        check_budget(root, max_rootfs_bytes, max_entries)
        for package in lock["packages"]:
            data = guest.fetch_package(package, output / "packages", max_compressed=MAX_COMPRESSED,
                                       max_tar=MAX_ARCHIVE)
            payload = guest.verify_apk(data, package, max_compressed=MAX_COMPRESSED, max_tar=MAX_ARCHIVE)
            guest.safe_extract(payload, root, max_tar=MAX_ARCHIVE)
            check_budget(root, max_rootfs_bytes, max_entries)
        guest.safe_extract(config_data, root)
        guest.safe_extract(metadata_archive(lock, config_receipt), root)
        required = ["usr/bin/" + program for program in PROGRAMS] + [BROWSER, "bin/bash", "usr/local/bin/loopy-desktop"]
        for name in required:
            path = root / name
            if not path.resolve().is_relative_to(root.resolve()) or not path.is_file() or not path.stat().st_mode & 0o111:
                raise guest.GuestError(f"Required desktop executable is missing: /{name}")
        budget = check_budget(root, max_rootfs_bytes, max_entries)
        packed = stage / "rootfs.tar.gz"
        guest.pack_rootfs(root, packed)
        receipt = {"schema_version": 1, "rootfs": str(output / "rootfs.tar.gz"),
                   "sha256": hashlib.sha256(packed.read_bytes()).hexdigest(), "size_bytes": packed.stat().st_size,
                   "base_sha256": lock["base"]["sha256"], "desktop_lock_sha256": hashlib.sha256(locked_bytes).hexdigest(),
                   "config": config_receipt, "rootfs_contents": budget, "added_packages": len(lock["packages"]),
                   "package_scripts_executed": False, "apk_database": "base preserved; added payloads tracked by desktop.lock.json",
                   "packages": [{key: p[key] for key in ("name", "version", "sha256", "license")} for p in lock["packages"]]}
        temporary_receipt = stage / "receipt.json"
        temporary_receipt.write_text(json.dumps(receipt, indent=2) + "\n")
        os.replace(packed, output / "rootfs.tar.gz")
        os.replace(temporary_receipt, output / "receipt.json")
    return receipt


def main() -> int:
    parser = argparse.ArgumentParser(description="Prepare a separate pinned Alpine ARM64 Sway desktop image")
    parser.add_argument("--output", type=Path, help="Output directory (default: build/desktop)")
    parser.add_argument("--config", type=Path, help="Guest configuration tree (default: guest/desktop)")
    args = parser.parse_args()
    try:
        receipt = prepare_desktop(args.output, config=args.config)
    except (OSError, ValueError, tarfile.TarError) as error:
        print(f"Desktop preparation failed: {error}", file=sys.stderr)
        return 1
    print(json.dumps({key: value for key, value in receipt.items() if key != "packages"}, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
