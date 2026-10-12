"""Offline, pinned Shizuku dependencies and a content-derived UserService version."""
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import zipfile

LOCK = "third_party/shizuku.lock.json"
MIT_LICENSE = "third_party/shizuku/SHIZUKU-MIT-LICENSE.txt"
APACHE_LICENSE = "third_party/shizuku/ANNOTATION-APACHE-LICENSE.txt"
APACHE_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt"
MIT_URL = ("https://raw.githubusercontent.com/RikkaApps/Shizuku-API/"
           "fc653fa67b73388be5643763d30a5b11fec2c7cb/LICENSE")
NAMES = ("api", "provider", "aidl", "shared", "annotation")
MAX_ARTIFACT = 8 * 1024 * 1024
MAX_JAR = 4 * 1024 * 1024


def _relative(root, path):
    path = Path(path)
    if not path.is_absolute():
        path = root / path
    if not path.is_relative_to(root) or ".." in path.parts:
        raise ValueError("Shizuku input must stay inside project root")
    relative = path.relative_to(root)
    if not relative.parts:
        raise ValueError("Shizuku input must be a file")
    return path, relative


def _read(root, path, maximum):
    """Walk directory FDs without following symlinks; special files never block."""
    path, relative = _relative(root, path)
    directory = descriptor = None
    try:
        directory = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        for part in relative.parts[:-1]:
            next_directory = os.open(part, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW,
                                     dir_fd=directory)
            os.close(directory)
            directory = next_directory
        descriptor = os.open(relative.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK,
                             dir_fd=directory)
        before = os.fstat(descriptor)
        if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= maximum:
            raise ValueError(f"Shizuku input must be regular and bounded: {relative}")
        with os.fdopen(descriptor, "rb") as stream:
            descriptor = None
            data = stream.read(maximum + 1)
            after = os.fstat(stream.fileno())
        if len(data) != before.st_size or (before.st_size, before.st_mtime_ns) != (after.st_size, after.st_mtime_ns):
            raise ValueError(f"Shizuku input changed while reading: {relative}")
        return data
    except OSError as error:
        raise ValueError(f"Shizuku input unavailable or symlink denied: {relative}") from error
    finally:
        if descriptor is not None:
            os.close(descriptor)
        if directory is not None:
            os.close(directory)


def _object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate Shizuku lock key")
        result[key] = value
    return result


def _coordinate(name):
    version, extension = ("1.3.0", "jar") if name == "annotation" else ("13.1.5", "aar")
    filename = f"{name}-{version}.{extension}"
    base = ("https://dl.google.com/dl/android/maven2/androidx/annotation/annotation"
            if name == "annotation" else f"https://repo.maven.apache.org/maven2/dev/rikka/shizuku/{name}")
    return {"name": name, "version": version, "format": extension,
            "path": f"third_party/shizuku/{filename}", "url": f"{base}/{version}/{filename}",
            "license": "Apache-2.0" if name == "annotation" else "MIT"}


def _payload(root, row, maximum):
    if type(row.get("bytes")) is not int or not 0 < row["bytes"] <= maximum \
            or not isinstance(row.get("sha256"), str) or not re.fullmatch(r"[0-9a-f]{64}", row["sha256"]):
        raise ValueError("Malformed Shizuku input size or SHA256")
    data = _read(root, row["path"], maximum)
    if len(data) != row["bytes"] or hashlib.sha256(data).hexdigest() != row["sha256"]:
        raise ValueError(f"Shizuku input size/SHA256 mismatch: {row['path']}")
    return data


def _admit(root):
    root = Path(root).resolve()
    lock_bytes = _read(root, LOCK, 65536)
    try:
        lock = json.loads(lock_bytes, object_pairs_hook=_object)
    except (UnicodeError, json.JSONDecodeError) as error:
        raise ValueError("Malformed Shizuku lock") from error
    if not isinstance(lock, dict) or set(lock) != {"schema", "api_version", "artifacts", "license", "annotation_license"} \
            or type(lock.get("schema")) is not int or lock["schema"] != 1 or lock.get("api_version") != "13.1.5":
        raise ValueError("Unsupported Shizuku lock schema/version")
    rows = lock.get("artifacts")
    if not isinstance(rows, list) or len(rows) != len(NAMES) or any(not isinstance(row, dict) for row in rows):
        raise ValueError("Shizuku requires all five pinned dependencies")
    if {row.get("name") for row in rows if isinstance(row.get("name"), str)} != set(NAMES):
        raise ValueError("Unexpected, duplicate or missing Shizuku transitive")
    indexed = {row["name"]: row for row in rows}
    blobs = {LOCK: lock_bytes}
    for name in NAMES:
        row, expected = indexed[name], _coordinate(name)
        if set(row) != set(expected) | {"bytes", "sha256"} or any(row.get(key) != value for key, value in expected.items()):
            raise ValueError(f"Shizuku artifact coordinate is not pinned: {name}")
        blobs[row["path"]] = _payload(root, row, MAX_ARTIFACT)
    for key, path, url in (("license", MIT_LICENSE, MIT_URL),
                           ("annotation_license", APACHE_LICENSE, APACHE_URL)):
        license_row = lock.get(key)
        if not isinstance(license_row, dict) or set(license_row) != {"path", "url", "bytes", "sha256"} \
                or license_row.get("path") != path or license_row.get("url") != url:
            raise ValueError("Shizuku dependency license source is not pinned")
        blobs[path] = _payload(root, license_row, 65536)
    helper = "tools/shizuku_inputs.py"
    _read(root, helper, 1024 * 1024)
    return root, indexed, blobs, helper


def checked_inputs(root):
    root, _, blobs, helper = _admit(root)
    return [root / name for name in sorted((*blobs, helper))]


def stage_license_assets(root, assets):
    root, _, blobs, _ = _admit(root)
    assets, _ = _relative(root, assets)
    for current in (assets, *assets.parents):
        if current == root:
            break
        if not stat.S_ISDIR(current.lstat().st_mode):
            raise ValueError("Shizuku license assets require regular directories")
    notice = ("Shizuku API 13.1.5: api, provider, aidl, shared.\n"
              "Copyright (c) 2021 RikkaW. License: MIT.\n"
              "Source: https://github.com/RikkaApps/Shizuku-API\n"
              "Full license: SHIZUKU-MIT-LICENSE.txt\n\n"
              "AndroidX annotation 1.3.0: Android Open Source Project.\n"
              "License: Apache-2.0.\n"
              "Source: https://developer.android.com/jetpack/androidx/releases/annotation#1.3.0\n"
              "Full license: ANNOTATION-APACHE-LICENSE.txt\n").encode("utf-8")
    for filename, data in (("SHIZUKU-MIT-LICENSE.txt", blobs[MIT_LICENSE]),
                           ("ANNOTATION-APACHE-LICENSE.txt", blobs[APACHE_LICENSE]),
                           ("SHIZUKU-NOTICE.txt", notice)):
        with (assets / filename).open("xb") as stream:
            stream.write(data)


def _jar(data):
    if not 0 < len(data) <= MAX_JAR:
        raise ValueError("Shizuku classes JAR is empty or too large")
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            entries = archive.infolist()
            names = [entry.filename for entry in entries]
            if not entries or len(entries) > 512 or len(set(names)) != len(names) \
                    or sum(entry.file_size for entry in entries) > MAX_JAR:
                raise ValueError("Shizuku JAR entries are unbounded or duplicate")
            for entry in entries:
                name = PurePosixPath(entry.filename)
                mode = entry.external_attr >> 16
                if name.is_absolute() or ".." in name.parts or "\\" in entry.filename \
                        or stat.S_ISLNK(mode) or name.suffix == ".class" and name.parts[0] in ("android", "java"):
                    raise ValueError("Shizuku JAR cannot package unsafe paths or compile-only framework classes")
    except (zipfile.BadZipFile, OSError) as error:
        raise ValueError("Malformed Shizuku classes JAR") from error
    return data


def extract_jars(root, workspace):
    root, rows, blobs, _ = _admit(root)
    workspace, relative = _relative(root, workspace)
    for current in (workspace, *workspace.parents):
        if current == root:
            break
        if not stat.S_ISDIR(current.lstat().st_mode):
            raise ValueError("Shizuku build workspace must use regular directories")
    output = workspace / "shizuku-jars"
    output.mkdir(exist_ok=False)
    result = []
    for name in NAMES:
        row = rows[name]
        data = blobs[row["path"]]
        if row["format"] == "aar":
            try:
                with zipfile.ZipFile(io.BytesIO(data)) as archive:
                    matches = [entry for entry in archive.infolist() if entry.filename == "classes.jar"]
                    if len(matches) != 1 or not 0 < matches[0].file_size <= MAX_JAR \
                            or stat.S_ISLNK(matches[0].external_attr >> 16):
                        raise ValueError("Shizuku AAR requires one bounded regular classes.jar")
                    data = archive.read(matches[0])
            except (zipfile.BadZipFile, OSError) as error:
                raise ValueError("Malformed Shizuku AAR") from error
        destination = output / f"{name}-{row['version']}.jar"
        with destination.open("xb") as stream:
            stream.write(_jar(data))
        result.append(destination)
    return result


def version_for_id(identity):
    if not isinstance(identity, str) or not re.fullmatch(r"[0-9a-f]{64}", identity):
        raise ValueError("Android inside build identity must be SHA256")
    return max(1, int(identity[:7], 16))


def build_identity(root, sources):
    root, _, blobs, _ = _admit(root)
    blobs["android/AndroidManifest.xml"] = _read(root, "android/AndroidManifest.xml", 1024 * 1024)
    names = set()
    for source in sources:
        _, relative = _relative(root, source)
        name = relative.as_posix()
        if relative.suffix != ".java" or not name.startswith("android/src/") or name in names:
            raise ValueError("Android inside build requires unique project Java source paths")
        names.add(name)
        blobs[name] = _read(root, relative, 1024 * 1024)
    if not names:
        raise ValueError("Android inside build requires Java sources")
    digest = hashlib.sha256()
    for name, data in sorted(blobs.items()):
        encoded = name.encode("utf-8")
        digest.update(len(encoded).to_bytes(4, "big"))
        digest.update(encoded)
        digest.update(len(data).to_bytes(8, "big"))
        digest.update(data)
    identity = digest.hexdigest()
    return identity, version_for_id(identity)
