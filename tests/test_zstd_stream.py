"""Actual pinned C decoder plus production Java streaming boundary."""
from compression import zstd
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
CLANG = shutil.which("clang")
NDK_JNI = Path.home() / "Library/Android/sdk/ndk/27.1.12297006/toolchains/llvm/prebuilt/darwin-x86_64/sysroot/usr/include/jni.h"


@unittest.skipUnless(CLANG and (JDK / "bin/javac").is_file(), "installed C compiler and JDK required")
class ZstdStreamTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compilation = tempfile.TemporaryDirectory(prefix="loopy-zstd-jni-")
        cls.addClassCleanup(cls.compilation.cleanup); cls.base = Path(cls.compilation.name)
        source = ROOT / "android/src/dev/loopy/desktop/ZstdInputStream.java"
        sources = [ROOT / "tests/java/ZstdStreamTests.java", ROOT / "tests/java/ZstdTarTests.java",
                   ROOT / "tests/java/ZstdArtifactProbe.java",
                   ROOT / "android/src/dev/loopy/desktop/ArchTarArchive.java"]
        if source.is_file(): sources.append(source)
        subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(cls.base), *map(str, sources)],
                       check=True, capture_output=True, text=True)
        bridge = ROOT / "native/omarchy/zstd_stream_jni.c"
        if bridge.is_file():
            lock = json.loads((ROOT / "third_party/zstd.lock.json").read_text())
            archive = ROOT / "build/zstd-sources" / lock["archive_file"]
            if hashlib.sha256(archive.read_bytes()).hexdigest() != lock["archive_sha256"]:
                raise AssertionError("pinned upstream archive differs")
            with tarfile.open(archive, "r:gz") as reader: reader.extractall(cls.base / "source", filter="data")
            upstream = cls.base / "source" / ("zstd-" + lock["commit"])
            # Android Studio's trimmed JBR omits JNI headers. Compile the same
            # production ABI header without importing Android libc headers into macOS.
            headers = JDK / "include"
            if not (headers / "jni.h").is_file():
                headers = cls.base / "jni"
                headers.mkdir(); shutil.copyfile(NDK_JNI, headers / "jni.h")
            files = sorted((upstream / "lib/common").glob("*.c")) + sorted((upstream / "lib/decompress").glob("*.c"))
            compiled = subprocess.run([CLANG, "-dynamiclib", "-fPIC", "-O2", "-DZSTD_LEGACY_SUPPORT=0", "-DZSTD_DISABLE_ASM=1",
                            "-I" + str(headers), "-I" + str(headers / "darwin"),
                            "-I" + str(upstream / "lib"), str(bridge), *map(str, files),
                            "-o", str(cls.base / "libloopy_zstd.dylib")], capture_output=True, text=True)
            if compiled.returncode:
                raise AssertionError("JNI compilation failed: " + compiled.stdout + compiled.stderr)

    def run_stream(self, compressed, raw=b"", mode="accept", limit=1024 * 1024):
        fixture = self.base / "fixture.zst"; fixture.write_bytes(compressed)
        completed = subprocess.run([str(JDK / "bin/java"), "-Djava.library.path=" + str(self.base), "-cp", str(self.base),
                                    "dev.loopy.desktop.ZstdStreamTests", mode, str(fixture), str(limit), str(len(raw)),
                                    hashlib.sha256(raw).hexdigest()], capture_output=True, text=True, timeout=20)
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("PASS Zstd " + mode, completed.stdout)

    def test_native_stream_produces_exact_bytes_across_many_output_refills(self):
        raw = b"LOOPY_ZSTD_FIXTURE" * 20000
        self.run_stream(zstd.compress(raw), raw)

    def test_single_byte_input_fragments_do_not_drop_frame_data(self):
        raw = bytes(range(256)) * 300
        self.run_stream(zstd.compress(raw), raw, "fragment")

    def test_concatenated_empty_and_nonempty_frames_are_not_truncated(self):
        first, second = b"first fixture" * 2000, b"second fixture" * 7000
        self.run_stream(zstd.compress(b"") + zstd.compress(first) + zstd.compress(second) + zstd.compress(b""), first + second)

    def test_truncated_frame_is_not_accepted_as_clean_eof(self):
        self.run_stream(zstd.compress(b"LOOPY" * 20000)[:-1], mode="reject")

    def test_corrupt_frame_is_rejected(self):
        self.run_stream(b"not a Zstandard frame", mode="reject")

    def test_decoded_byte_budget_prevents_decompression_bomb(self):
        self.run_stream(zstd.compress(b"x" * 100000), mode="reject", limit=1000)

    def test_declared_window_larger_than_128_mib_is_rejected_before_allocation(self):
        # Official frame layout: no FCS/dictionary/checksum, 256MiB window, empty last block.
        self.run_stream(bytes.fromhex("28b52ffd0090010000"), mode="reject")

    def test_read_after_idempotent_close_fails_in_java_without_native_use_after_free(self):
        self.run_stream(zstd.compress(b"public fixture"), mode="closed")

    def test_interrupt_stops_decoder_and_releases_owned_source(self):
        self.run_stream(zstd.compress(b"public fixture"), mode="interrupt")

    def test_actual_native_stream_feeds_pax_utf8_files_links_and_hardlink_copies(self):
        from tests.test_arch_tar import ArchTarTests
        segment = "한글-" * 12
        path = "usr/share/doc/" + "/".join([segment] * 3) + "/readme"
        archive = ArchTarTests.archive([(path, b"LOOPY_ARCH_FIXTURE", tarfile.REGTYPE, {}),
                                       ("usr/bin/alias", "../share/doc/" + "/".join([segment] * 3) + "/readme", tarfile.SYMTYPE, {}),
                                       ("usr/bin/hard", path, tarfile.LNKTYPE, {})])
        fixture = self.base / "pax.tar.zst"; fixture.write_bytes(zstd.compress(archive))
        with tempfile.TemporaryDirectory(prefix="loopy-zstd-pax-") as output:
            completed = subprocess.run([str(JDK / "bin/java"), "-Djava.library.path=" + str(self.base),
                                        "-cp", str(self.base), "dev.loopy.desktop.ZstdTarTests",
                                        str(fixture), output, path], capture_output=True, text=True, timeout=20)
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("PASS actual Zstd PAX extraction", completed.stdout)


if __name__ == "__main__":
    unittest.main()
