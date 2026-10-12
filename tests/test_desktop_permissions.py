"""Execute the real setup policy without Android permission grants or device changes."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class DesktopPermissionsTests(unittest.TestCase):
    def test_manifest_resolves_as_home_without_mixing_launcher_role(self):
        manifest = ET.parse(ROOT / "android/AndroidManifest.xml").getroot()
        attribute = "{http://schemas.android.com/apk/res/android}name"
        main = next(item for item in manifest.findall("application/activity") if item.get(attribute) == ".MainActivity")
        filters = [(set(item.get(attribute) for item in entry.findall("action")),
                    set(item.get(attribute) for item in entry.findall("category")))
                   for entry in main.findall("intent-filter")]
        homes = [(actions, categories) for actions, categories in filters if "android.intent.category.HOME" in categories]
        self.assertEqual(len(homes), 1, "Android must discover exactly one MainActivity home entry")
        self.assertIn("android.intent.action.MAIN", homes[0][0])
        self.assertIn("android.intent.category.DEFAULT", homes[0][1])
        self.assertNotIn("android.intent.category.LAUNCHER", homes[0][1], "launcher and home must resolve independently")
        self.assertTrue(any("android.intent.category.LAUNCHER" in categories and "android.intent.category.HOME" not in categories
                            for _, categories in filters), "ordinary app launching must remain available")

    def test_first_dock_and_permission_recovery_policy(self):
        sources = [ROOT / "tests/java/DesktopPermissionPolicyTests.java"]
        policy = ROOT / "android/src/dev/loopy/desktop/DesktopPermissionPolicy.java"
        if policy.exists():
            sources.append(policy)
        with tempfile.TemporaryDirectory(prefix="loopy-permission-policy-") as output:
            compiled = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", output, *map(str, sources)],
                                      text=True, capture_output=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            result = subprocess.run([str(JDK / "bin/java"), "-cp", output, "dev.loopy.desktop.DesktopPermissionPolicyTests"],
                                    text=True, capture_output=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
