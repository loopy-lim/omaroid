"""Compile against older Android APIs and execute the production bounded request reader."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin")
SDK = Path("/Users/loopy/Library/Android/sdk/platforms/android-33/android.jar")
LAMBDAS = Path("/Users/loopy/Library/Android/sdk/build-tools/33.0.1/core-lambda-stubs.jar")


@unittest.skipUnless((JDK / "javac").is_file() and SDK.is_file() and LAMBDAS.is_file(), "installed JDK and Android 33 SDK required")
class AndroidAppsCompatibilityTests(unittest.TestCase):
    def test_older_android_compile_and_bounded_request_io(self):
        with tempfile.TemporaryDirectory(prefix="loopy-apps-compat-") as classes:
            result = subprocess.run([str(JDK / "javac"), "-source", "8", "-target", "8", "-bootclasspath", str(SDK) + ":" + str(LAMBDAS),
                "-d", classes, str(ROOT / "android/src/dev/loopy/desktop/AndroidApps.java"),
                str(ROOT / "android/src/dev/loopy/desktop/DirectoryEvents.java"),
                str(ROOT / "android/src/dev/loopy/desktop/AndroidAppCatalog.java"),
                str(ROOT / "tests/java/AndroidAppsRequestTests.java")], capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            run = subprocess.run([str(JDK / "java"), "-cp", classes + ":" + str(SDK),
                "dev.loopy.desktop.AndroidAppsRequestTests"], capture_output=True, text=True, timeout=15)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            self.assertIn("5 cases", run.stdout)


if __name__ == "__main__":
    unittest.main()
