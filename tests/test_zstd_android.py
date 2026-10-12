"""Pinned decoder source extraction and Android packaging provenance."""
import hashlib
import importlib
import io
import json
from pathlib import Path
import struct
import tarfile
import tempfile
import unittest


def elf():
    data = bytearray(512)
    data[:6] = b"\x7fELF\x02\x01"
    struct.pack_into("<HH", data, 16, 3, 183)
    struct.pack_into("<Q", data, 32, 64)
    struct.pack_into("<HHH", data, 52, 64, 56, 1)
    struct.pack_into("<IIQQQQQQ", data, 64, 1, 5, 0, 0, 0, 512, 512, 16384)
    return bytes(data)


class ZstdSourceTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="loopy-zstd-source-")
        self.addCleanup(self.folder.cleanup); self.base = Path(self.folder.name)
        try: self.builder = importlib.import_module("tools.build_zstd_android")
        except ModuleNotFoundError as missing: self.fail("pinned Android decoder builder is missing: " + str(missing))

    def archive(self, entries):
        path = self.base / "source.tar.gz"
        with tarfile.open(path, "w:gz") as writer:
            for name, kind, data in entries:
                member = tarfile.TarInfo(name); member.type = kind
                if kind == tarfile.REGTYPE:
                    member.size = len(data); writer.addfile(member, io.BytesIO(data))
                else:
                    member.linkname = data; writer.addfile(member)
        return path

    def test_actual_source_and_license_bytes_are_preserved(self):
        archive = self.archive([("zstd-abc/lib/zstd.h", tarfile.REGTYPE, b"public C header"),
                                ("zstd-abc/LICENSE", tarfile.REGTYPE, b"BSD fixture")])
        source = self.builder.extract_source(archive, self.base / "out", "abc")
        self.assertEqual((source / "lib/zstd.h").read_bytes(), b"public C header")
        self.assertEqual((source / "LICENSE").read_bytes(), b"BSD fixture")

    def test_traversal_links_duplicate_or_wrong_project_rejected_before_writes(self):
        fixtures = [[("zstd-abc/../escape", tarfile.REGTYPE, b"x")],
                    [("zstd-other/header", tarfile.REGTYPE, b"x")],
                    [("zstd-abc/link", tarfile.SYMTYPE, "header")],
                    [("zstd-abc/link", tarfile.LNKTYPE, "zstd-abc/header")],
                    [("zstd-abc/header", tarfile.REGTYPE, b"a"), ("zstd-abc/./header", tarfile.REGTYPE, b"b")],
                    [("zstd-abc/lib", tarfile.REGTYPE, b"x"), ("zstd-abc/lib/header", tarfile.REGTYPE, b"y")]]
        for entries in fixtures:
            with self.subTest(entries=entries):
                with self.assertRaises(ValueError):
                    self.builder.extract_source(self.archive(entries), self.base / "out", "abc")
                self.assertFalse((self.base / "out").exists())

    def test_source_extraction_never_overwrites_a_preexisting_directory(self):
        target = self.base / "out"; target.mkdir(); (target / "sentinel").write_text("keep")
        with self.assertRaises(ValueError):
            self.builder.extract_source(self.archive([("zstd-abc/header", tarfile.REGTYPE, b"x")]), target, "abc")
        self.assertEqual((target / "sentinel").read_text(), "keep")

    def test_upstream_cli_aliases_are_preserved_when_the_target_is_in_source(self):
        archive = self.archive([("zstd-abc/tests/bin/zstd", tarfile.REGTYPE, b"public script"),
                                ("zstd-abc/tests/bin/unzstd", tarfile.SYMTYPE, "zstd")])
        source = self.builder.extract_source(archive, self.base / "out", "abc")
        self.assertTrue((source / "tests/bin/unzstd").is_symlink())
        self.assertEqual((source / "tests/bin/unzstd").read_bytes(), b"public script")

    def test_partial_native_publication_does_not_leave_a_decoder_without_its_license(self):
        destination = self.base / "publish"; destination.mkdir()
        library = self.base / "decoder"; library.write_bytes(b"native fixture")
        existing = destination / "ZSTD-LICENSE.txt"; existing.write_text("keep existing")
        with self.assertRaises(ValueError):
            self.builder.publish_bundle(library, destination / "libloopy_zstd.so", b"BSD fixture", {"fixture": True})
        self.assertFalse((destination / "libloopy_zstd.so").exists())
        self.assertEqual(existing.read_text(), "keep existing")


class ZstdInputsTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory(prefix="loopy-zstd-inputs-")
        self.addCleanup(self.folder.cleanup); self.root = Path(self.folder.name)
        try: self.inputs = importlib.import_module("tools.zstd_inputs")
        except ModuleNotFoundError as missing: self.fail("decoder packaging guard is missing: " + str(missing))

    def fixture(self):
        artifact = self.root / "build/native/arm64-v8a/libloopy_zstd.so"
        artifact.parent.mkdir(parents=True, exist_ok=True); artifact.write_bytes(elf())
        lock = {"ndk": "27.1.12297006", "android_api": 28, "architecture": "aarch64",
                "decoder_window_log_max": 27, "decoded_bytes_max": 17179869184}
        sources = {"third_party/zstd.lock.json": json.dumps(lock), "native/omarchy/zstd_stream_jni.c": "C fixture",
                   "android/src/dev/loopy/desktop/ZstdInputStream.java": "package dev.loopy.desktop; final class ZstdInputStream {}",
                   "tools/build_zstd_android.py": "builder fixture", "tools/zstd_inputs.py": "guard fixture",
                   "tools/android_elf.py": "ELF fixture"}
        hashes = {}
        for name, text in sources.items():
            path = self.root / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(text)
            hashes[name] = hashlib.sha256(path.read_bytes()).hexdigest()
        license_path = artifact.with_name("ZSTD-LICENSE.txt"); license_path.write_text("BSD fixture")
        receipt = {"schema_version": 1, "lock": lock, "inputs": hashes,
                   "artifact": {"path": str(artifact.relative_to(self.root)), "bytes": 512,
                                "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest()},
                   "license": {"path": str(license_path.relative_to(self.root)),
                               "sha256": hashlib.sha256(license_path.read_bytes()).hexdigest()}}
        path = artifact.with_suffix(".receipt.json"); path.write_text(json.dumps(receipt))
        return artifact, path, receipt

    def test_absent_decoder_does_not_change_existing_apk_inputs(self):
        self.assertEqual(self.inputs.checked_inputs(self.root), (None, []))

    def test_matching_android_decoder_and_license_selected(self):
        artifact, _, _ = self.fixture()
        selected, paths = self.inputs.checked_inputs(self.root)
        self.assertEqual(selected, artifact)
        self.assertIn(artifact.with_name("ZSTD-LICENSE.txt"), paths)

    def test_modified_source_artifact_license_or_unrecorded_guard_rejected(self):
        for kind in ("source", "artifact", "license", "unrecorded"):
            with self.subTest(kind=kind):
                artifact, path, receipt = self.fixture()
                if kind == "source": (self.root / "native/omarchy/zstd_stream_jni.c").write_text("modified")
                if kind == "artifact": artifact.write_bytes(elf() + b"changed")
                if kind == "license": artifact.with_name("ZSTD-LICENSE.txt").write_text("modified")
                if kind == "unrecorded":
                    receipt["inputs"].pop("tools/zstd_inputs.py"); path.write_text(json.dumps(receipt))
                with self.assertRaises(ValueError): self.inputs.checked_inputs(self.root)

    def test_hash_matched_wrong_abi_and_4k_page_alignment_still_rejected(self):
        for kind in ("abi", "alignment"):
            with self.subTest(kind=kind):
                artifact, path, receipt = self.fixture(); data = bytearray(elf())
                if kind == "abi": struct.pack_into("<H", data, 18, 62)
                else: struct.pack_into("<Q", data, 112, 4096)
                artifact.write_bytes(data); receipt["artifact"]["sha256"] = hashlib.sha256(data).hexdigest()
                path.write_text(json.dumps(receipt))
                with self.assertRaises(ValueError): self.inputs.checked_inputs(self.root)


if __name__ == "__main__": unittest.main()
