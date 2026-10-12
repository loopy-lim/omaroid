"""Production accessibility key, motion and dock dispatch under native desktop ownership."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
JDK = Path(os.environ.get("JAVA_HOME", str(JBR)))


@unittest.skipUnless((JDK / "bin/javac").is_file() and (JDK / "bin/java").is_file(), "host JDK required")
class InputTargetTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-input-target-")
        cls.addClassCleanup(cls.temporary.cleanup)
        sources = list((ROOT / "tests/java/priority-fixtures").rglob("*.java"))
        sources += [ROOT / "tests/java/input-fixtures" / name for name in (
            "android/hardware/input/InputManager.java", "android/view/InputDevice.java",
            "android/os/Handler.java", "android/os/Looper.java")]
        sources += [ROOT / "tests/java/terminal-fixtures" / name for name in (
            "android/os/Build.java", "android/view/MotionEvent.java", "android/content/SharedPreferences.java")]
        sources += [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "InputPriorityService.java", "InputSettings.java", "InputDevices.java", "ModePolicy.java",
            "DesktopPreferences.java", "DisplayProfile.java", "KeyCapturePolicy.java")]
        policy = ROOT / "android/src/dev/loopy/desktop/InputTargetPolicy.java"
        if policy.is_file():
            sources.append(policy)
        sources.append(ROOT / "tests/java/InputTargetTests.java")
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", cls.temporary.name,
                                 *map(str, sources)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def execute(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", self.temporary.name,
                                 "dev.loopy.desktop.InputTargetTests", case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_native_i3_chords_and_modifiers_pass_without_builtin_launch(self):
        self.execute("chords")

    def test_auto_dock_respects_native_owner_and_keeps_latest_snapshot(self):
        self.execute("dock")

    def test_native_emergency_returns_controls_once_with_balanced_escape(self):
        self.execute("emergency")

    def test_native_handoff_blocks_stale_motion_and_balances_old_key_release(self):
        self.execute("late")

    def test_failed_native_return_preserves_the_escape_pair(self):
        self.execute("failed")

    def test_explicit_builtin_return_restores_launcher_and_workspace_chords(self):
        self.execute("builtin")


if __name__ == "__main__":
    unittest.main()
