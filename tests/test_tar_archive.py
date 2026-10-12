"""Run extraction safety and Android-compatible package alias regressions."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')


class ArchiveTests(unittest.TestCase):
    def test_safe_extraction_and_bounded_materialized_hardlinks(self):
        with tempfile.TemporaryDirectory() as tmp:
            compiled = subprocess.run([str(JDK / 'javac'), '-d', tmp,
                str(ROOT / 'android/src/dev/loopy/desktop/TarArchive.java'),
                str(ROOT / 'tests/java/ArchiveTests.java')], capture_output=True, text=True)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run([str(JDK / 'java'), '-cp', tmp, 'ArchiveTests'], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
