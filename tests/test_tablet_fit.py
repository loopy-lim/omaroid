"""Tablet framebuffer/input regressions at the real Android event boundary."""
import subprocess
import tempfile
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')

class TabletFitTests(unittest.TestCase):
    def run_case(self, case):
        with tempfile.TemporaryDirectory() as output:
            sources = list((ROOT / 'tests/java/terminal-fixtures').rglob('*.java'))
            sources += [ROOT / 'android/src/dev/loopy/desktop' / name for name in
                        ('TerminalInput.java', 'KeyboardRouter.java', 'PointerRouter.java',
                         'GestureRecognizer.java', 'InputSettings.java', 'EvdevKeys.java')]
            sources.append(ROOT / 'tests/java/TabletFitTests.java')
            compile = subprocess.run([str(JDK / 'javac'), '-d', output, *map(str, sources)], capture_output=True, text=True)
            self.assertEqual(compile.returncode, 0, compile.stderr)
            run = subprocess.run([str(JDK / 'java'), '-cp', output, 'dev.loopy.desktop.TabletFitTests', case], capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr)

    def test_physical_mac_order_copy_redo_and_disconnect(self): self.run_case('mac')
    def test_current_keybridge_caps_function_and_workspace_keys(self): self.run_case('caps')
    def test_numbered_workspaces_move_shift_zero_and_balanced_release(self): self.run_case('numbers')
    def test_alt_numbers_reach_tmux_as_native_alt_chords(self): self.run_case('tmuxNumbers')
    def test_alt_tab_and_shift_tab_switch_linux_windows(self): self.run_case('switcher')
    def test_alt_minus_is_font_zoom_out_not_window_lifecycle(self): self.run_case('zoomMinus')
    def test_alt_shift_equals_is_font_zoom_in(self): self.run_case('zoomEqualsShift')
    def test_alt_plus_without_scan_is_font_zoom_in(self): self.run_case('zoomPlus')
    def test_alt_keypad_add_is_font_zoom_in(self): self.run_case('zoomKeypadAdd')
    def test_alt_keypad_subtract_is_font_zoom_out(self): self.run_case('zoomKeypadSubtract')
    def test_unmodified_plus_and_keypad_are_not_reinterpreted(self): self.run_case('zoomPlain')
    def test_scaled_pointer_hits_exact_framebuffer_edges(self): self.run_case('viewport')

    def test_floating_drag_uses_a_single_sway_modifier(self):
        # Unlike bindsym, Sway's floating_modifier grammar accepts one modifier.
        paths = [ROOT / 'guest/desktop' / name for name in (
            'root/.config/sway/config', 'usr/share/loopy/defaults/sway/config')]
        for path in paths:
            line, = [line for line in path.read_text().splitlines() if line.startswith('floating_modifier ')]
            self.assertIn(line.split()[1], {'Shift', 'Ctrl', 'Control', 'Mod1', 'Mod2', 'Mod3', 'Mod4', 'Mod5'})
        self.assertEqual(paths[0].read_bytes(), paths[1].read_bytes())

    def test_balanced_framebuffer_preserves_orientation_and_small_displays(self):
        with tempfile.TemporaryDirectory() as output:
            sources = [ROOT / 'tests/java/ViewportPolicyTests.java']
            policy = ROOT / 'android/src/dev/loopy/desktop/DesktopViewportPolicy.java'
            if policy.exists(): sources.append(policy)
            compile = subprocess.run([str(JDK / 'javac'), '-d', output, *map(str, sources)], capture_output=True, text=True)
            self.assertEqual(compile.returncode, 0, compile.stderr)
            run = subprocess.run([str(JDK / 'java'), '-cp', output, 'dev.loopy.desktop.ViewportPolicyTests'], capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr)

if __name__ == '__main__': unittest.main()
