"""Physical-device loss must not cancel another device's held modifier."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class InputDetachTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-device-detach-')
        cls.addClassCleanup(cls.temp.cleanup)
        sources = [ROOT / 'tests/java/priority-fixtures/android/content/Context.java']
        sources += [ROOT / 'tests/java/input-fixtures' / name for name in (
            'android/view/InputDevice.java', 'android/hardware/input/InputManager.java',
            'android/os/Handler.java', 'android/os/Looper.java')]
        sources += [ROOT / 'tests/java/terminal-fixtures' / name for name in (
            'android/view/KeyEvent.java', 'android/view/MotionEvent.java', 'android/os/Build.java',
            'android/content/SharedPreferences.java', 'dev/loopy/desktop/NativeBridge.java')]
        sources += [ROOT / 'android/src/dev/loopy/desktop' / name for name in (
            'InputDevices.java', 'TerminalInput.java', 'KeyboardRouter.java', 'PointerRouter.java',
            'GestureRecognizer.java', 'InputSettings.java', 'EvdevKeys.java')]
        sources.append(ROOT / 'tests/java/InputDetachTests.java')
        result = subprocess.run([str(JDK / 'bin/javac'), '-encoding', 'UTF-8', '-d', cls.temp.name,
                                 *map(str, sources)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, name):
        result = subprocess.run([str(JDK / 'bin/java'), '-cp', self.temp.name,
                                 'dev.loopy.desktop.InputDetachTests', name],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_mouse_removal_releases_button_and_preserves_other_keyboard(self): self.run_case('mouse')
    def test_one_keyboard_removal_preserves_shared_modifier_on_other_keyboard(self): self.run_case('keyboard')
    def test_capture_loss_preserves_keyboard_until_full_focus_loss(self): self.run_case('capture')
    def test_capture_descriptor_change_preserves_modifier(self): self.run_case('descriptor')
    def test_disabled_same_id_keyboard_releases_its_modifier(self): self.run_case('disabled')
