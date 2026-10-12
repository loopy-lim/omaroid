"""Run production input policy and accessibility ownership through host Android boundaries."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
JDK = Path(os.environ.get("JAVA_HOME", str(JBR)))


@unittest.skipUnless((JDK / "bin/javac").is_file() and (JDK / "bin/java").is_file(), "host JDK required")
class InputOwnershipTests(unittest.TestCase):
    def execute(self, sources, main_class):
        with tempfile.TemporaryDirectory(prefix="loopy-input-ownership-") as directory:
            compile_result = subprocess.run(
                [str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", directory, *map(str, sources)],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(compile_result.returncode, 0, compile_result.stdout + compile_result.stderr)
            result = subprocess.run([str(JDK / "bin/java"), "-cp", directory, main_class],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            return result.stdout

    def test_classified_scroll_uses_pixels_and_preserves_batches(self):
        sources = list((ROOT / "tests/java/terminal-fixtures").rglob("*.java"))
        sources += [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "TerminalInput.java", "KeyboardRouter.java", "PointerRouter.java",
            "GestureRecognizer.java", "InputSettings.java", "EvdevKeys.java")]
        sources.append(ROOT / "tests/java/InputPolicyTests.java")
        output = self.execute(sources, "dev.loopy.desktop.InputPolicyTests")
        self.assertIn("classified scroll preserves batched deltas", output)

    def test_pointer_capture_requires_physical_mouse_focus_and_explicit_emergency_recovery(self):
        sources = [ROOT / "tests/java/PointerOwnershipTests.java"]
        implementation = ROOT / "android/src/dev/loopy/desktop/InputOwnershipPolicy.java"
        if implementation.is_file():
            sources.append(implementation)
        self.execute(sources, "dev.loopy.desktop.PointerOwnershipTests")

    def test_lost_granted_capture_retries_once_and_refusal_stays_quiet(self):
        self.execute([
            ROOT / "android/src/dev/loopy/desktop/InputOwnershipPolicy.java",
            ROOT / "tests/java/PointerCaptureRecoveryTests.java",
        ], "dev.loopy.desktop.PointerCaptureRecoveryTests")

    def test_mechanical_touchpad_button_keeps_cursor_and_does_not_duplicate_finger_tap(self):
        sources = list((ROOT / "tests/java/terminal-fixtures").rglob("*.java"))
        sources += [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "TerminalInput.java", "KeyboardRouter.java", "PointerRouter.java",
            "GestureRecognizer.java", "InputSettings.java", "EvdevKeys.java")]
        sources.append(ROOT / "tests/java/TouchpadButtonTests.java")
        self.execute(sources, "dev.loopy.desktop.TouchpadButtonTests")

    def test_android_controls_keep_pointer_and_fullscreen_claims_it(self):
        sources = list((ROOT / "tests/java/priority-fixtures").rglob("*.java"))
        sources += [ROOT / "tests/java/input-fixtures" / name for name in (
            "android/hardware/input/InputManager.java", "android/view/InputDevice.java",
            "android/os/Handler.java", "android/os/Looper.java")]
        sources += [ROOT / "tests/java/terminal-fixtures" / name for name in (
            "android/os/Build.java", "android/view/MotionEvent.java", "android/content/SharedPreferences.java")]
        sources += [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "InputPriorityService.java", "InputSettings.java", "InputDevices.java", "ModePolicy.java",
            "DesktopPreferences.java", "DisplayProfile.java", "KeyCapturePolicy.java", "InputTargetPolicy.java")]
        sources.append(ROOT / "tests/java/MotionOwnershipTests.java")
        self.execute(sources, "dev.loopy.desktop.MotionOwnershipTests")

    def test_capture_source_changes_keep_hardware_mouse_and_touchpad_classification(self):
        sources = list((ROOT / "tests/java/input-fixtures").rglob("*.java"))
        sources += [ROOT / "android/src/dev/loopy/desktop/InputDevices.java", ROOT / "tests/java/InputModeTests.java"]
        self.execute(sources, "InputModeTests")

    def test_auto_docking_preserves_explicit_intent_across_descriptor_refresh(self):
        sources = [ROOT / "android/src/dev/loopy/desktop/ModePolicy.java", ROOT / "tests/java/AutoDockPolicyTests.java"]
        implementation = ROOT / "android/src/dev/loopy/desktop/AutoDockPolicy.java"
        if implementation.is_file():
            sources.append(implementation)
        self.execute(sources, "dev.loopy.desktop.AutoDockPolicyTests")


if __name__ == "__main__":
    unittest.main()
