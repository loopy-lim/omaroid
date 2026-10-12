"""Actual owned-source JNI/PAX install transactions preserve existing HOME."""
from compression import zstd
import hashlib
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from tests import test_arch_tar as tar_tests, test_zstd_stream as stream_tests
ROOT, JDK, CLANG = stream_tests.ROOT, stream_tests.JDK, stream_tests.CLANG


@unittest.skipUnless(CLANG and (JDK / "bin/javac").is_file(), "installed C compiler/JDK required")
class ArchInstallerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        stream_tests.ZstdStreamTests.setUpClass()
        cls.addClassCleanup(stream_tests.ZstdStreamTests.compilation.cleanup)
        cls.base = stream_tests.ZstdStreamTests.base
        sources = [ROOT / "tests/java/ArchInstallerTests.java"]
        implementation = ROOT / "android/src/dev/loopy/desktop/ArchRootfsInstaller.java"
        if implementation.is_file(): sources.append(implementation)
        completed = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-classpath", str(cls.base),
                                    "-d", str(cls.base), *map(str, sources)], capture_output=True, text=True)
        if completed.returncode: raise AssertionError(completed.stdout + completed.stderr)

    def install(self, mode, entries=None, bad_hash=False, wrong_bytes=False, wrong_entries=False, extra=b""):
        entries = entries or [("usr/bin/tool", b"PUBLIC_TOOL", tarfile.REGTYPE, {})]
        compressed = zstd.compress(tar_tests.ArchTarTests.archive(entries)) + extra
        with tempfile.TemporaryDirectory(prefix="loopy-arch-install-") as directory:
            base = Path(directory); archive = base / "root.tar.zst"; archive.write_bytes(compressed)
            sha = "0" * 64 if bad_hash else hashlib.sha256(compressed).hexdigest()
            completed = subprocess.run([str(JDK / "bin/java"), "-Djava.library.path=" + str(self.base),
                                        "-cp", str(self.base), "dev.loopy.desktop.ArchInstallerTests", mode,
                                        str(archive), str(base / "files"), sha, str(len(compressed)),
                                        "12" if wrong_bytes else "11", "2" if wrong_entries else "1"],
                                       capture_output=True, text=True, timeout=20)
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("PASS Arch install " + mode, completed.stdout)

    def test_valid_install_publishes_only_after_full_stream_verification(self): self.install("accept")
    def test_verified_version_is_reused_without_reading_new_source(self): self.install("reuse")
    def test_wrong_container_hash_leaves_no_rootfs_or_staging(self): self.install("hash", bad_hash=True)
    def test_pinned_materialized_bytes_and_entry_count_must_match(self):
        self.install("budget", wrong_bytes=True); self.install("entries", wrong_entries=True)
    def test_pax_escape_cleans_only_owned_stage(self):
        self.install("escape", [("usr/bin/tool", b"PUBLIC_TOOL", tarfile.REGTYPE, {"path": "../escape"})])
    def test_compressed_trailing_garbage_is_rejected_before_publication(self): self.install("trailing", extra=b"invalid suffix")
    def test_interruption_releases_source_and_owned_stage(self): self.install("interrupt")
    def test_interruption_during_streaming_removes_the_already_created_stage(self): self.install("mid-interrupt")
    def test_failed_source_close_cannot_publish_or_cache_a_version(self): self.install("close")
    def test_existing_incomplete_version_and_other_user_home_are_preserved(self): self.install("incomplete")


if __name__ == "__main__": unittest.main()
