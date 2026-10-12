"""Run the real session/presentation recovery policy without mutating a device."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class DesktopLifecycleTests(unittest.TestCase):
    def test_stale_readiness_queued_restart_and_explicit_surface_retry(self):
        sources = [ROOT / "android/src/dev/loopy/desktop/DesktopLifecyclePolicy.java",
                   ROOT / "tests/java/DesktopLifecycleTests.java"]
        with tempfile.TemporaryDirectory(prefix="loopy-lifecycle-") as output:
            compiled = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", output, *map(str, sources)],
                                      text=True, capture_output=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            result = subprocess.run([str(JDK / "bin/java"), "-cp", output, "dev.loopy.desktop.DesktopLifecycleTests"],
                                    text=True, capture_output=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
