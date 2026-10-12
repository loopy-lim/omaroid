"""Five-button mouse and keypad traces through the production Android routers."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class WaylandInputKeysTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-wayland-keys-")
        cls.addClassCleanup(cls.temporary.cleanup)
        sources = list((ROOT / "tests/java/terminal-fixtures").rglob("*.java"))
        sources += [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "TerminalInput.java", "KeyboardRouter.java", "PointerRouter.java",
            "GestureRecognizer.java", "InputSettings.java", "EvdevKeys.java")]
        sources.append(ROOT / "tests/java/WaylandInputKeysTests.java")
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", cls.temporary.name,
                                 *map(str, sources)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def execute(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", self.temporary.name,
                                 "dev.loopy.desktop.WaylandInputKeysTests", case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_five_mouse_buttons_have_balanced_down_up(self):
        self.execute("mouse-down-up")

    def test_extra_mouse_button_events_do_not_duplicate_presses(self):
        self.execute("mouse-button")

    def test_focus_loss_and_cancel_release_extra_buttons_once(self):
        self.execute("mouse-release")

    def test_mouse_side_key_pairs_do_not_trigger_android_back(self):
        self.execute("mouse-key")

    def test_physical_escape_survives_oem_back_conversion(self):
        self.execute("physical-escape")

    def test_keypad_fallback_sends_evdev_keys_and_suppresses_repeat(self):
        self.execute("keypad-fallback")

    def test_physical_keypad_scan_and_release_remain_authoritative(self):
        self.execute("keypad-physical")


if __name__ == "__main__":
    unittest.main()
