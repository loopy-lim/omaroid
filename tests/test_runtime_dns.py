"""Compile the public Android DNS observer; run its pure numeric/file policy on host."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin")
SDK = Path.home() / "Library/Android/sdk/platforms/android-36/android.jar"


class RuntimeDnsTests(unittest.TestCase):
    def test_numeric_configuration_and_safe_atomic_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            compile_result = subprocess.run([
                str(JBR / "javac"), "-encoding", "UTF-8", "-cp", str(SDK), "-d", temporary,
                str(ROOT / "android/src/dev/loopy/desktop/RuntimeDns.java"),
                str(ROOT / "tests/java/RuntimeDnsTests.java")
            ], capture_output=True, text=True)
            self.assertEqual(compile_result.returncode, 0, compile_result.stdout + compile_result.stderr)
            result = subprocess.run([str(JBR / "java"), "-cp", temporary + ":" + str(SDK),
                                     "dev.loopy.desktop.RuntimeDnsTests"], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("checks passed", result.stdout)


if __name__ == "__main__":
    unittest.main()
