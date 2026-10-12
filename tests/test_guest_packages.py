"""Dependency, APK integrity and safe guest archive behavior."""

from __future__ import annotations

import base64
import contextlib
import gzip
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib
import io
import json
import os
from pathlib import Path
import struct
import tarfile
import tempfile
import threading
import unittest
from unittest.mock import patch
import urllib.request

try:
    guest = importlib.import_module("tools.prepare_guest")
except ModuleNotFoundError:
    guest = None


def tar_bytes(entries):
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode="w", format=tarfile.PAX_FORMAT) as archive:
        for name, kind, body in entries:
            info = tarfile.TarInfo(name)
            if kind == "file":
                info.size = len(body)
                info.mode = 0o755
                archive.addfile(info, io.BytesIO(body))
            else:
                info.type = tarfile.SYMTYPE if kind == "symlink" else tarfile.LNKTYPE
                info.linkname = body
                archive.addfile(info)
    return output.getvalue()


def apk_fixture(body=b"payload", architecture="aarch64", entries=None):
    data = gzip.compress(tar_bytes(entries or [("usr/bin/foot", "file", body)]), mtime=0)
    control = gzip.compress(tar_bytes([(".PKGINFO", "file", (
        f"pkgname = foot\npkgver = 1.22.3-r0\narch = {architecture}\ndatahash = "
        + hashlib.sha256(data).hexdigest() + "\n"
    ).encode())]), mtime=0)
    signature = gzip.compress(tar_bytes([(".SIGN.RSA.fixture", "file", b"signature")]), mtime=0)
    package = signature + control + data
    return package, {
        "name": "foot", "version": "1.22.3-r0", "architecture": architecture,
        "size_bytes": len(package), "sha256": hashlib.sha256(package).hexdigest(),
        "apk_checksum": "Q1" + base64.b64encode(hashlib.sha1(control).digest()).decode(),
    }


class GuestPackageTests(unittest.TestCase):
    def setUp(self):
        self.assertIsNotNone(guest, "The guest package preparer has not been implemented")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)

    @contextlib.contextmanager
    def package_server(self, body):
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        original_open = urllib.request.OpenerDirector.open

        def open_fixture(opener, request, *args, **kwargs):
            original = request.full_url
            response = original_open(opener, f"http://127.0.0.1:{server.server_port}/package.apk", *args, **kwargs)
            response.url = original
            return response

        try:
            with patch("urllib.request.OpenerDirector.open", new=open_fixture):
                yield
        finally:
            server.shutdown()
            server.server_close()
            thread.join()

    def test_real_http_package_download_is_verified_and_cache_reused(self):
        package, lock = apk_fixture()
        lock["url"] = "https://dl-cdn.alpinelinux.org/alpine/v3.22/community/aarch64/foot-1.22.3-r0.apk"
        with self.package_server(package):
            self.assertEqual(guest.fetch_package(lock, self.directory / "packages"), package)
        with patch("urllib.request.OpenerDirector.open", side_effect=AssertionError("unexpected network")):
            self.assertEqual(guest.fetch_package(lock, self.directory / "packages"), package)

    def test_failed_package_update_preserves_previous_cache(self):
        package, lock = apk_fixture()
        lock["url"] = "https://dl-cdn.alpinelinux.org/alpine/v3.22/community/aarch64/foot-1.22.3-r0.apk"
        with self.package_server(package):
            guest.fetch_package(lock, self.directory / "packages")
        newer, updated = apk_fixture(b"different payload")
        updated["url"] = lock["url"]
        with self.package_server(package):
            with self.assertRaises(guest.GuestError):
                guest.fetch_package(updated, self.directory / "packages")
        self.assertEqual((self.directory / "packages/foot-1.22.3-r0.apk").read_bytes(), package)

    def configure_preparation(self, entries=None):
        package, item = apk_fixture(entries=entries)
        item.update(repository="community", provides=[], dependencies=[], license="MIT", source="https://example.org/source")
        item["url"] = "https://dl-cdn.alpinelinux.org/alpine/v3.22/community/aarch64/foot-1.22.3-r0.apk"
        workspace = self.directory / "workspace"
        base = workspace / "build/runtime/rootfs.tar.gz"
        base.parent.mkdir(parents=True)
        data = gzip.compress(tar_bytes([("./lib/apk/db/installed", "file", b"")]), mtime=0)
        base.write_bytes(data)
        lock = {"schema_version": 1, "requested": ["foot"], "base": {
            "sha256": hashlib.sha256(data).hexdigest(), "size_bytes": len(data)}, "packages": [item]}
        locked = self.directory / "terminal.lock.json"
        locked.write_text(json.dumps(lock))
        for binding, value in (("ROOT", workspace), ("LOCK_PATH", locked)):
            patcher = patch.object(guest, binding, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        return package

    def test_package_cache_directory_symlink_is_rejected_without_external_write(self):
        package, lock = apk_fixture()
        lock["url"] = "https://dl-cdn.alpinelinux.org/alpine/v3.22/community/aarch64/foot-1.22.3-r0.apk"
        outside = self.directory / "outside"
        outside.mkdir()
        cache = self.directory / "packages"
        cache.symlink_to(outside, target_is_directory=True)
        with self.package_server(package):
            with self.assertRaisesRegex(guest.GuestError, "symlink"):
                guest.fetch_package(lock, cache)
        self.assertEqual(list(outside.iterdir()), [])

    def test_prepared_metadata_never_writes_through_guest_directory_symlink(self):
        outside = self.directory / "outside"
        outside.mkdir()
        package = self.configure_preparation(entries=[("usr/share/loopy", "symlink", str(outside))])
        with self.package_server(package):
            receipt = guest.prepare_guest(self.directory / "guest")
        self.assertEqual(list(outside.iterdir()), [])
        with tarfile.open(receipt["rootfs"]) as archive:
            self.assertTrue(archive.getmember("usr/share/loopy/terminal.lock.json").isfile())

    def test_preparation_is_deterministic_across_umasks(self):
        package = self.configure_preparation(entries=[("usr/bin/foot", "file", b"payload"),
                                                       ("usr/bin/terminal", "symlink", "foot")])
        output = self.directory / "guest"
        old_umask = os.umask(0o022)
        try:
            with self.package_server(package):
                first = guest.prepare_guest(output)
            os.umask(0o077)
            second = guest.prepare_guest(output)
        finally:
            os.umask(old_umask)
        self.assertEqual(first["sha256"], second["sha256"])

    def test_dependency_closure_reuses_installed_providers(self):
        installed = [{"P": "musl", "V": "1.2.5-r12", "p": "so:libc.so=1"}]
        index = [
            {"P": "foot", "V": "1.0-r0", "D": "so:libc.so fonts=2-r0 so:libwayland.so"},
            {"P": "fonts", "V": "2-r0"},
            {"P": "wayland", "V": "3-r0", "p": "so:libwayland.so=3", "D": "so:libc.so"},
            {"P": "musl", "V": "9-r0", "p": "so:libc.so=9"},
        ]
        closure = guest.resolve_dependencies(index, installed, ["foot"])
        self.assertEqual([item["P"] for item in closure], ["fonts", "foot", "wayland"])

    def test_missing_or_mismatched_dependency_fails(self):
        index = [{"P": "foot", "V": "1-r0", "D": "fonts=2-r0"}, {"P": "fonts", "V": "1-r0"}]
        with self.assertRaisesRegex(guest.GuestError, "fonts=2-r0"):
            guest.resolve_dependencies(index, [], ["foot"])

    def test_apk_checksum_hashes_compressed_control_and_data_members(self):
        package, lock = apk_fixture()
        data = guest.verify_apk(package, lock)
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:") as archive:
            self.assertEqual(archive.extractfile("usr/bin/foot").read(), b"payload")

    def test_noarch_data_packages_are_accepted_with_pinned_declared_architecture(self):
        package, lock = apk_fixture(architecture="noarch")
        try:
            data = guest.verify_apk(package, lock)
        except guest.GuestError as error:
            self.fail(f"Valid pinned noarch payload was rejected: {error}")
        self.assertTrue(data)

    def test_apk_index_digest_mismatch_rejected_even_with_whole_file_hash(self):
        package, lock = apk_fixture()
        lock["apk_checksum"] = "Q1" + base64.b64encode(b"x" * 20).decode()
        with self.assertRaisesRegex(guest.GuestError, "control"):
            guest.verify_apk(package, lock)

    def test_signature_member_must_not_be_empty(self):
        package, lock = apk_fixture()
        members = guest.gzip_members(package)
        package = gzip.compress(tar_bytes([]), mtime=0) + members[1][0] + members[2][0]
        lock["sha256"] = hashlib.sha256(package).hexdigest()
        lock["size_bytes"] = len(package)
        with self.assertRaisesRegex(guest.GuestError, "signature"):
            guest.verify_apk(package, lock)

    def test_control_datahash_mismatch_rejected(self):
        package, lock = apk_fixture()
        members = guest.gzip_members(package)
        altered = members[0][0] + members[1][0] + gzip.compress(tar_bytes([("usr/bin/foot", "file", b"tampered")]), mtime=0)
        lock["sha256"] = hashlib.sha256(altered).hexdigest()
        lock["size_bytes"] = len(altered)
        with self.assertRaisesRegex(guest.GuestError, "datahash"):
            guest.verify_apk(altered, lock)

    def test_rejects_parent_traversal_before_write(self):
        archive = tar_bytes([("../escaped", "file", b"unsafe")])
        with self.assertRaisesRegex(guest.GuestError, "path"):
            guest.safe_extract(archive, self.directory / "rootfs")
        self.assertFalse((self.directory / "escaped").exists())

    def test_rejects_parent_directory_symlink_before_write(self):
        archive = tar_bytes([("usr", "symlink", "/private/tmp"), ("usr/escaped", "file", b"unsafe")])
        with self.assertRaisesRegex(guest.GuestError, "symlink"):
            guest.safe_extract(archive, self.directory / "rootfs")
        self.assertFalse((self.directory / "rootfs/usr/escaped").is_file())

    def test_preserves_regular_modes_safe_symlinks_and_hardlinks(self):
        archive = tar_bytes([
            ("bin/tool", "file", b"safe"), ("bin/relative", "symlink", "tool"),
            ("bin/absolute", "symlink", "/bin/tool"), ("bin/hard", "hardlink", "bin/tool"),
            (".PKGINFO", "file", b"metadata excluded"),
        ])
        root = self.directory / "rootfs"
        guest.safe_extract(archive, root)
        self.assertEqual((root / "bin/tool").stat().st_mode & 0o777, 0o755)
        self.assertEqual((root / "bin/relative").readlink(), Path("tool"))
        self.assertEqual((root / "bin/absolute").readlink(), Path("/bin/tool"))
        self.assertEqual((root / "bin/hard").stat().st_ino, (root / "bin/tool").stat().st_ino)
        self.assertFalse((root / ".PKGINFO").exists())

    def test_regular_payload_replaces_existing_symlink_without_following_it(self):
        root = self.directory / "rootfs"
        root.mkdir()
        outside = self.directory / "outside"
        outside.write_bytes(b"preserve")
        (root / "entry").symlink_to(outside)
        try:
            guest.safe_extract(tar_bytes([("entry", "file", b"new")]), root)
        except guest.GuestError as error:
            self.fail(f"Safe symlink replacement was rejected: {error}")
        self.assertEqual((root / "entry").read_bytes(), b"new")
        self.assertFalse((root / "entry").is_symlink())
        self.assertEqual(outside.read_bytes(), b"preserve")

    def test_regular_overlay_does_not_truncate_existing_hardlink_alias(self):
        root = self.directory / "rootfs"
        root.mkdir()
        outside = self.directory / "outside"
        outside.write_bytes(b"preserve")
        os.link(outside, root / "entry")
        guest.safe_extract(tar_bytes([("entry", "file", b"new")]), root)
        self.assertEqual((root / "entry").read_bytes(), b"new")
        self.assertEqual(outside.read_bytes(), b"preserve")

    def test_rejects_special_devices(self):
        buffer = io.BytesIO()
        with tarfile.open(fileobj=buffer, mode="w") as archive:
            info = tarfile.TarInfo("dev/device")
            info.type = tarfile.CHRTYPE
            archive.addfile(info)
        with self.assertRaisesRegex(guest.GuestError, "special"):
            guest.safe_extract(buffer.getvalue(), self.directory / "rootfs")

    def test_rejects_wrong_elf_architecture(self):
        header = bytearray(64)
        header[:7] = b"\x7fELF\x02\x01\x01"
        struct.pack_into("<HHI", header, 16, 3, 62, 1)
        with self.assertRaisesRegex(guest.GuestError, "AArch64"):
            guest.safe_extract(tar_bytes([("usr/bin/foot", "file", header)]), self.directory / "rootfs")

    def test_archive_output_is_deterministic_and_preserves_hardlinks(self):
        root = self.directory / "rootfs"
        guest.safe_extract(tar_bytes([("bin/foot", "file", b"safe"), ("bin/alias", "hardlink", "bin/foot")]), root)
        first = self.directory / "first.tar.gz"
        second = self.directory / "second.tar.gz"
        guest.pack_rootfs(root, first)
        guest.pack_rootfs(root, second)
        self.assertEqual(first.read_bytes(), second.read_bytes())
        with tarfile.open(first) as archive:
            self.assertTrue(archive.getmember("bin/foot").islnk() or archive.getmember("bin/alias").islnk())


if __name__ == "__main__":
    unittest.main()
