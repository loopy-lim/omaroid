#!/usr/bin/env python3
"""Pinned, bounded Zstandard decoder build; Android execution is a separate gate."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import posixpath
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path: sys.path.insert(0, str(ROOT))
from tools.android_elf import verify_android_elf
from tools.zstd_inputs import SOURCES, digest, checked_inputs


def extract_source(archive, destination, commit):
    destination = Path(destination)
    if destination.exists() or destination.is_symlink(): raise ValueError("source destination already exists")
    prefix = "zstd-" + commit
    members, seen, regular, links, total = [], set(), set(), {}, 0
    with tarfile.open(archive, "r:gz") as reader:
        for member in reader:
            parts = PurePosixPath(member.name).parts
            name = str(PurePosixPath(member.name))
            if not parts or parts[0] != prefix or ".." in parts or name in seen or len(name) > 4096 \
                    or not (member.isdir() or member.isfile() or member.issym()):
                raise ValueError("unsafe, duplicate or wrong-project Zstandard source entry")
            seen.add(name); members.append(member)
            if len(members) > 4096 or member.size < 0 or member.size > 16 * 1024 * 1024:
                raise ValueError("Zstandard source entry budget exceeded")
            if member.isfile(): regular.add(name); total += member.size
            if member.issym():
                target = PurePosixPath(posixpath.normpath(str(PurePosixPath(name).parent / member.linkname)))
                if not member.linkname or PurePosixPath(member.linkname).is_absolute() or target.parts[0] != prefix:
                    raise ValueError("Zstandard source link escapes project")
                links[name] = str(target)
            if total > 64 * 1024 * 1024: raise ValueError("Zstandard source byte budget exceeded")
        for name in seen:
            if any(str(parent) in regular or str(parent) in links for parent in PurePosixPath(name).parents):
                raise ValueError("Zstandard source file used as a parent")
        if any(target not in regular for target in links.values()):
            raise ValueError("Zstandard source link target is not a regular source file")
        destination.mkdir(parents=True)
        for member in members:
            path = destination / member.name
            if member.isdir(): path.mkdir(parents=True, exist_ok=True); continue
            if member.issym(): continue
            path.parent.mkdir(parents=True, exist_ok=True)
            with reader.extractfile(member) as source, path.open("xb") as output:
                remaining = member.size
                while remaining:
                    block = source.read(min(65536, remaining))
                    if not block: raise ValueError("truncated Zstandard source payload")
                    output.write(block); remaining -= len(block)
        for name in links:
            path = destination / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.symlink_to(next(member.linkname for member in members if member.name == name))
    return destination / prefix


def publish_bundle(library, artifact, license_bytes, receipt):
    targets = [artifact, artifact.with_name("ZSTD-LICENSE.txt"), artifact.with_suffix(".receipt.json")]
    if any(path.exists() or path.is_symlink() for path in targets):
        raise ValueError("native decoder publication destination already exists")
    with tempfile.TemporaryDirectory(prefix="loopy-zstd-publish-", dir=artifact.parent) as folder:
        staged = [library, Path(folder) / "license", Path(folder) / "receipt"]
        staged[1].write_bytes(license_bytes)
        staged[2].write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
        created = []
        try:
            for source, target in zip(staged, targets):
                os.link(source, target); created.append((target, digest(source)))
        except OSError:
            for target, expected in reversed(created):
                if not target.is_symlink() and target.is_file() and digest(target) == expected: target.unlink()
            raise


def source_archive(lock):
    commit = lock.get("commit", "")
    if not re.fullmatch("[0-9a-f]{40}", commit) or lock.get("archive_file") != f"zstd-{commit}.tar.gz" \
            or lock.get("archive_url") != f"https://codeload.github.com/facebook/zstd/tar.gz/{commit}" \
            or not re.fullmatch("[0-9a-f]{64}", lock.get("archive_sha256", "")) \
            or not 0 < lock.get("archive_bytes", 0) <= 16 * 1024 * 1024:
        raise ValueError("invalid pinned Zstandard source lock")
    cache = ROOT / "build/zstd-sources" / lock["archive_file"]
    if cache.is_symlink(): raise ValueError("Zstandard source cache is a symlink")
    if not cache.exists():
        cache.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=cache.parent, delete=False) as output:
            temporary = Path(output.name)
            try:
                deadline, count = time.monotonic() + 180, 0
                with urllib.request.urlopen(lock["archive_url"], timeout=30) as response:
                    while True:
                        block = response.read(65536)
                        if not block: break
                        count += len(block)
                        if count > lock["archive_bytes"] or time.monotonic() > deadline:
                            raise ValueError("Zstandard source download budget exceeded")
                        output.write(block)
                output.flush()
                if count != lock["archive_bytes"] or digest(temporary) != lock["archive_sha256"]:
                    raise ValueError("Zstandard source download hash mismatch")
                os.link(temporary, cache)
            finally: temporary.unlink(missing_ok=True)
    if cache.stat().st_size != lock["archive_bytes"] or digest(cache) != lock["archive_sha256"]:
        raise ValueError("Zstandard cached source hash mismatch")
    return cache


def run(command):
    result = subprocess.run(list(map(str, command)), capture_output=True, text=True, timeout=180)
    if result.returncode: raise ValueError("Zstandard build failed: " + result.stdout + result.stderr)
    return result.stdout


def build(ndk):
    lock = json.loads((ROOT / SOURCES[0]).read_text())
    if lock.get("ndk") != "27.1.12297006" or lock.get("android_api") != 28 \
            or lock.get("architecture") != "aarch64" or lock.get("decoder_window_log_max") != 27 \
            or lock.get("decoded_bytes_max") != 17179869184:
        raise ValueError("Zstandard Android ABI or byte budget differs")
    properties = ndk / "source.properties"
    if not properties.is_file() or "Pkg.Revision = " + lock["ndk"] not in properties.read_text():
        raise ValueError("pinned Android NDK is unavailable")
    host = "darwin-x86_64" if sys.platform == "darwin" else "linux-x86_64"
    bin_dir = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    clang, readelf = bin_dir / "aarch64-linux-android28-clang", bin_dir / "llvm-readelf"
    if not clang.is_file() or not readelf.is_file(): raise ValueError("pinned Android compiler unavailable")
    artifact = ROOT / "build/native/arm64-v8a/libloopy_zstd.so"
    if artifact.exists() or artifact.is_symlink():
        selected, _ = checked_inputs(ROOT)
        if selected != artifact: raise ValueError("existing decoder is not a matching build")
        return json.loads(artifact.with_suffix(".receipt.json").read_text())
    inputs = {name: digest(ROOT / name) for name in SOURCES}
    archive = source_archive(lock)
    artifact.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="loopy-zstd-build-", dir=ROOT / "build") as folder:
        work = Path(folder)
        upstream = extract_source(archive, work / "source", lock["commit"])
        files = sorted((upstream / "lib/common").glob("*.c")) + sorted((upstream / "lib/decompress").glob("*.c"))
        if len(files) != 12: raise ValueError("pinned decoder source file set differs")
        library = work / artifact.name
        command = [clang, "-shared", "-fPIC", "-O3", "-fvisibility=hidden", "-DZSTD_LEGACY_SUPPORT=0",
                   "-DZSTD_DISABLE_ASM=1", "-I" + str(upstream / "lib"), ROOT / SOURCES[1], *files,
                   "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384", "-o", library]
        run(command)
        alignment = verify_android_elf(library.read_bytes())
        dynamic = run([readelf, "-d", library])
        dependencies = re.findall(r"\(NEEDED\).*\[([^\]]+)\]", dynamic)
        if set(dependencies) - {"libc.so", "libdl.so", "libm.so"}:
            raise ValueError("decoder depends on an unbundled native library")
        symbols = run([readelf, "--dyn-syms", "--wide", library])
        for method in ("create", "decode", "release"):
            if f"Java_dev_loopy_desktop_ZstdInputStream_{method}" not in symbols:
                raise ValueError("decoder JNI symbol missing")
        if inputs != {name: digest(ROOT / name) for name in SOURCES} or digest(archive) != lock["archive_sha256"]:
            raise ValueError("Zstandard source changed during build")
        license_path = artifact.with_name("ZSTD-LICENSE.txt")
        license_bytes = (upstream / "LICENSE").read_bytes()
        if b"Redistribution and use" not in license_bytes: raise ValueError("BSD license missing from source")
        receipt = {"schema_version": 1, "generated_at": datetime.now(timezone.utc).isoformat(), "lock": lock,
                   "inputs": inputs, "artifact": {"path": str(artifact.relative_to(ROOT)),
                   "bytes": library.stat().st_size, "sha256": digest(library)},
                   "license": {"path": str(license_path.relative_to(ROOT)),
                   "sha256": hashlib.sha256(license_bytes).hexdigest()}, "elf": alignment,
                   "dependencies": dependencies, "compiler_version": run([clang, "--version"]).splitlines()[0],
                   "android_app_uid_execution": False, "physical_device_validation": False}
        publish_bundle(library, artifact, license_bytes, receipt)
    checked_inputs(ROOT)
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path, default=Path.home() / "Library/Android/sdk/ndk/27.1.12297006")
    args = parser.parse_args()
    try:
        receipt = build(args.ndk.resolve())
        print(json.dumps(receipt, ensure_ascii=False, indent=2)); return 0
    except (ValueError, OSError, subprocess.TimeoutExpired) as failure:
        print(str(failure), file=sys.stderr); return 1


if __name__ == "__main__": raise SystemExit(main())
