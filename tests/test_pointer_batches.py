"""Relative motion history is consumed by production input, with Android boundary fixtures."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
JDK = Path(os.environ.get("JAVA_HOME", str(JBR)))


@unittest.skipUnless((JDK / "bin/javac").is_file() and (JDK / "bin/java").is_file(), "host JDK required")
class PointerBatchTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-pointer-batch-")
        cls.addClassCleanup(cls.temporary.cleanup)
        sources = list((ROOT / "tests/java/terminal-fixtures").rglob("*.java"))
        sources += [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "TerminalInput.java", "KeyboardRouter.java", "PointerRouter.java",
            "GestureRecognizer.java", "InputSettings.java", "EvdevKeys.java")]
        sources.append(ROOT / "tests/java/PointerBatchTests.java")
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", cls.temporary.name,
                                 *map(str, sources)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def execute(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", self.temporary.name,
                                 "dev.loopy.desktop.PointerBatchTests", case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_captured_mouse_sums_xy_history_with_pointer_speed(self):
        self.execute("xy")

    def test_captured_legacy_mouse_sums_relative_axis_history(self):
        self.execute("relative")

    def test_absolute_mouse_uses_only_latest_position(self):
        self.execute("absolute")

    def test_batched_edge_reversal_matches_chronological_motion(self):
        self.execute("edges")

    def test_modifier_and_drag_release_remain_balanced_after_batch(self):
        self.execute("held")


if __name__ == "__main__":
    unittest.main()
