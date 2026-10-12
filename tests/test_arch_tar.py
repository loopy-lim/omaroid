"""The actual large runtime requires PAX without weakening the old APK parser."""
import io
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin")
JAVAC = str(JBR / "javac") if (JBR / "javac").is_file() else shutil.which("javac")
JAVA = str(JBR / "java") if (JBR / "java").is_file() else shutil.which("java")


@unittest.skipUnless(JAVAC and JAVA, "installed JDK required")
class ArchTarTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compilation = tempfile.TemporaryDirectory(prefix="loopy-arch-java-")
        cls.addClassCleanup(cls.compilation.cleanup)
        sources = [ROOT / "tests/java/ArchTarTests.java"]
        implementation = ROOT / "android/src/dev/loopy/desktop/ArchTarArchive.java"
        if implementation.is_file(): sources.append(implementation)
        subprocess.run([JAVAC, "-encoding", "UTF-8", "-d", cls.compilation.name, *map(str, sources)],
                       check=True, capture_output=True, text=True)

    def run_archive(self, data, mode="reject", byte_limit=1024 * 1024, entry_limit=100, long_name="unused"):
        with tempfile.TemporaryDirectory(prefix="loopy-arch-pax-") as directory:
            base = Path(directory); archive = base / "fixture.tar"; archive.write_bytes(data)
            result = subprocess.run([JAVA, "-cp", self.compilation.name, "dev.loopy.desktop.ArchTarTests",
                                     mode, str(archive), str(base / "root"), str(byte_limit), str(entry_limit), long_name],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("PASS Arch " + mode, result.stdout)

    @staticmethod
    def archive(entries):
        output = io.BytesIO()
        with tarfile.open(fileobj=output, mode="w", format=tarfile.PAX_FORMAT) as archive:
            for name, payload, kind, pax in entries:
                member = tarfile.TarInfo(name); member.type = kind; member.mode = 0o755; member.pax_headers = pax
                if kind in (tarfile.REGTYPE, tarfile.XHDTYPE, tarfile.XGLTYPE):
                    member.size = len(payload); archive.addfile(member, io.BytesIO(payload))
                else:
                    member.linkname = payload; archive.addfile(member)
        return output.getvalue()

    def test_actual_pax_utf8_path_link_and_materialized_hardlink(self):
        segment = "한글-" * 12
        long_name = "usr/share/doc/" + "/".join([segment] * 3) + "/readme"
        data = self.archive([(long_name, b"LOOPY_ARCH_FIXTURE", tarfile.REGTYPE, {}),
                             ("usr/bin/long-alias", "../share/doc/" + "/".join([segment] * 3) + "/readme", tarfile.SYMTYPE, {}),
                             ("usr/bin/hard-alias", long_name, tarfile.LNKTYPE, {})])
        self.run_archive(data, "accept", long_name=long_name)

    def test_pax_cannot_replace_safe_header_with_traversal(self):
        self.run_archive(self.archive([("safe", b"x", tarfile.REGTYPE, {"path": "../escape"})]))

    def test_links_cannot_escape_even_through_pax_linkpath(self):
        self.run_archive(self.archive([("usr/bin/link", "safe", tarfile.SYMTYPE, {"linkpath": "../../../escape"})]))

    def test_a_symlink_parent_cannot_redirect_later_file_writes(self):
        self.run_archive(self.archive([("directory", "elsewhere", tarfile.SYMTYPE, {}),
                                       ("directory/file", b"x", tarfile.REGTYPE, {})]))

    def test_duplicate_paths_are_rejected_before_overwrite(self):
        self.run_archive(self.archive([("tool", b"first", tarfile.REGTYPE, {}),
                                       ("tool", b"second", tarfile.REGTYPE, {})]))

    def test_hardlink_copy_counts_against_extraction_budget(self):
        self.run_archive(self.archive([("tool", b"x" * 64, tarfile.REGTYPE, {}),
                                       ("alias", "tool", tarfile.LNKTYPE, {})]), byte_limit=100)

    def test_entry_budget_does_not_allow_pax_to_hide_payload_entries(self):
        self.run_archive(self.archive([("a" * 110, b"one", tarfile.REGTYPE, {}),
                                       ("b" * 110, b"two", tarfile.REGTYPE, {})]), entry_limit=1)

    def test_malformed_or_duplicated_pax_records_are_rejected(self):
        for record in (b"999999999999 path=foo\n", b"12 path=foo\n12 path=bar\n", b"15 weird=value\n"):
            with self.subTest(record=record):
                self.run_archive(self.archive([("PaxHeader", record, tarfile.XHDTYPE, {}),
                                               ("safe", b"x", tarfile.REGTYPE, {})]))

    def test_global_or_orphaned_pax_headers_are_not_ignored(self):
        for kind in (tarfile.XGLTYPE, tarfile.XHDTYPE):
            with self.subTest(kind=kind):
                self.run_archive(self.archive([("PaxHeader", b"12 path=foo\n", kind, {})]))

    def test_truncated_end_marker_cannot_publish_a_partial_rootfs(self):
        data = self.archive([("tool", b"x", tarfile.REGTYPE, {})])
        self.run_archive(data[:1024])

    def test_interruption_stops_before_creating_archive_files(self):
        self.run_archive(self.archive([("tool", b"x", tarfile.REGTYPE, {})]), "interrupt")


if __name__ == "__main__":
    unittest.main()
