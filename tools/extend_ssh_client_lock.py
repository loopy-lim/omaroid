#!/usr/bin/env python3
"""Extend the existing desktop lock from its already pinned official main index."""
from __future__ import annotations

import hashlib
import io
import json
import os
from pathlib import Path
import sys
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
from tools import prepare_desktop as desktop
from tools import prepare_guest as guest
from tools.fetch_runtime import RejectRedirects

CLIENT = "openssh-client-default"


def extend(workspace: Path = ROOT) -> dict:
    path = workspace / "third_party/desktop.lock.json"
    original = path.read_bytes()
    lock = desktop.load_desktop_lock(content=original)
    pinned = next(item for item in lock["indexes"] if "/main/" in item["url"])
    index_bytes = (workspace / "build/guest/indexes/main-APKINDEX.tar.gz").read_bytes()
    if len(index_bytes) != pinned["size_bytes"] or hashlib.sha256(index_bytes).hexdigest() != pinned["sha256"]:
        raise guest.GuestError("Cached main index differs from the existing fixed index")
    with tarfile.open(fileobj=io.BytesIO(index_bytes), mode="r:gz") as archive:
        entry = archive.getmember("APKINDEX")
        if not entry.isfile() or entry.size > 16 * 1024 * 1024:
            raise guest.GuestError("Pinned index payload is invalid")
        records = guest.parse_records(archive.extractfile(entry).read().decode())
    installed = [guest.package_record(p) for p in lock["packages"]]
    installed += [{"P": p["name"], "V": p["version"], "p": " ".join(p["provides"])} for p in lock["base_packages"]]
    added = desktop.resolve_desktop(records, installed, [CLIENT])
    cache = workspace / "build/desktop/packages"
    cache.mkdir(parents=True, exist_ok=True)
    if cache.is_symlink():
        raise guest.GuestError("Package cache cannot be a symlink")
    locked = []
    for item in added:
        package = {"name": item["P"], "version": item["V"], "repository": "main",
                   "architecture": item["A"], "index_architecture": "aarch64",
                   "size_bytes": int(item["S"]), "installed_size_bytes": int(item["I"]),
                   "apk_checksum": item["C"], "license": item["L"], "origin": item["o"],
                   "source_commit": item["c"], "upstream": item["U"],
                   "dependencies": item.get("D", "").split(), "provides": item.get("p", "").split()}
        package["url"] = f"{guest.APK_BASE}main/aarch64/{item['P']}-{item['V']}.apk"
        package["source"] = f"https://gitlab.alpinelinux.org/alpine/aports/-/blob/{item['c']}/main/{item['o']}/APKBUILD"
        destination = cache / f"{item['P']}-{item['V']}.apk"
        if destination.is_symlink():
            raise guest.GuestError("Package cache entry cannot be a symlink")
        if destination.exists():
            data = destination.read_bytes()
        else:
            opener = urllib.request.build_opener(RejectRedirects())
            with opener.open(package["url"], timeout=30) as response:
                if response.geturl() != package["url"]:
                    raise guest.GuestError("Package download escaped its fixed HTTPS URL")
                data = response.read(package["size_bytes"] + 1)
        package["sha256"] = hashlib.sha256(data).hexdigest()
        # SHA is derived only after the Q1 control checksum and .PKGINFO datahash
        # have tied these bytes to the existing fixed official APKINDEX.
        guest.verify_apk(data, package, max_compressed=desktop.MAX_COMPRESSED, max_tar=desktop.MAX_ARCHIVE)
        if not destination.exists():
            with destination.open("xb") as output:
                output.write(data)
        locked.append(package)
    candidate = dict(lock)
    candidate["packages"] = sorted(lock["packages"] + locked, key=lambda p: p["name"])
    candidate["requested"] = list(dict.fromkeys(lock["requested"] + [CLIENT]))
    base = [{"P": p["name"], "V": p["version"], "p": " ".join(p["provides"])} for p in lock["base_packages"]]
    resolved = desktop.resolve_desktop([guest.package_record(p) for p in candidate["packages"]], base, candidate["requested"])
    if {p["P"] for p in resolved} != {p["name"] for p in candidate["packages"]}:
        raise guest.GuestError("Extended lock differs from the complete dependency closure")
    updated = (json.dumps(candidate, indent=2, sort_keys=True) + "\n").encode()
    desktop.load_desktop_lock(content=updated)
    if path.read_bytes() != original:
        raise guest.GuestError("Desktop lock changed while preparing the SSH extension")
    if updated != original:
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
            temporary = Path(output.name)
            output.write(updated)
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
    return {"schema_version": 1, "main_index_sha256": pinned["sha256"],
            "previous_lock_sha256": hashlib.sha256(original).hexdigest(),
            "desktop_lock_sha256": hashlib.sha256(updated).hexdigest(), "package_count": len(candidate["packages"]),
            "added_packages": locked, "package_scripts_executed": False,
            "integrity": "fixed HTTPS APKINDEX SHA/size, APK Q1 control checksum, .PKGINFO identity/datahash; RSA not independently verified"}


if __name__ == "__main__":
    receipt = extend()
    destination = ROOT / "build/diagnostics/ssh-client-lock/receipt.json"
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open("x") as output:
        json.dump(receipt, output, indent=2)
        output.write("\n")
    print(json.dumps({key: value for key, value in receipt.items() if key != "added_packages"}, indent=2))
