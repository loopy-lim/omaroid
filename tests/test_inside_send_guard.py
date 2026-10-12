"""Exercise the exact packet guard against identity changes and partial-write budgets."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', str(Path.home() / '.sdkman/candidates/java/17.0.10-tem')))


@unittest.skipUnless((JDK / 'bin/javac').is_file() and (JDK / 'bin/java').is_file(), 'host JDK required')
class InsideSendGuardTests(unittest.TestCase):
    def test_packet_identity_and_deadline_survive_partial_writes(self):
        with tempfile.TemporaryDirectory() as directory:
            sources = [ROOT / 'android/src/dev/loopy/desktop/AndroidInsideSendGuard.java',
                       ROOT / 'tests/java/AndroidInsideSendGuardTests.java']
            compiled = subprocess.run([str(JDK / 'bin/javac'), '-encoding', 'UTF-8', '-d', directory,
                                       *map(str, sources)], capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            result = subprocess.run([str(JDK / 'bin/java'), '-cp', directory,
                                     'dev.loopy.desktop.AndroidInsideSendGuardTests'],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS inside send guard:', result.stdout)
