"""The emergency chord must survive focus loss without leaking its Escape release."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class EmergencyExitTests(unittest.TestCase):
    def test_balanced_emergency_chord_across_devices_and_lifecycle(self):
        with tempfile.TemporaryDirectory() as output:
            sources = [ROOT / "android/src/dev/loopy/desktop/EmergencyExitPolicy.java",
                       ROOT / "tests/java/EmergencyExitTests.java"]
            result = subprocess.run([str(JDK / "bin/javac"), "-d", output, *map(str, sources)],
                                    capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stderr)
            result = subprocess.run([str(JDK / "bin/java"), "-cp", output,
                                     "dev.loopy.desktop.EmergencyExitTests"],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
