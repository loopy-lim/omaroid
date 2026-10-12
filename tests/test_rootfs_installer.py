"""Host IO boundary tests run the production Java rootfs installer and tar parser."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin")
JAVAC = str(JBR / "javac") if (JBR / "javac").is_file() else shutil.which("javac")
JAVA = str(JBR / "java") if (JBR / "java").is_file() else shutil.which("java")


@unittest.skipUnless(JAVAC and JAVA, "installed JDK required")
class RootfsInstallerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-rootfs-java-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.classes = cls.temporary.name
        sources = sorted((ROOT / "tests/java/rootfs-fixtures").rglob("*.java"))
        sources += [ROOT / path for path in (
            "android/src/dev/loopy/desktop/RootfsInstaller.java",
            "android/src/dev/loopy/desktop/TarArchive.java",
            "tests/java/RootfsInstallerTests.java",
        )]
        subprocess.run([JAVAC, "-encoding", "UTF-8", "-d", cls.classes, *map(str, sources)],
                       check=True, capture_output=True, text=True)

    def run_case(self, name):
        result = subprocess.run([JAVA, "-cp", self.classes, "dev.loopy.desktop.RootfsInstallerTests", name],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("PASS rootfs asset cache: " + name, result.stdout)

    def test_same_apk_hashes_once_across_contexts(self):
        self.run_case("same-apk")

    def test_changed_apk_path_rehashes_and_preserves_previous_guest(self):
        self.run_case("changed-apk")

    def test_partial_read_is_not_cached(self):
        self.run_case("failed-read")

    def test_failed_close_is_not_cached(self):
        self.run_case("failed-close")

    def test_marker_is_checked_after_cached_hash(self):
        self.run_case("marker")


if __name__ == "__main__":
    unittest.main()
