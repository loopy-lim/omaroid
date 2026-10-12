"""Actual pure Focus decisions and actual fixed-code/diagnostic vocabulary.

No WindowInfos registration, Android Binder or device observation is claimed.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'android/src/dev/loopy/desktop'
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')


def block(source, signature):
    if source.count(signature) != 1:
        raise AssertionError('ambiguous actual focus seam: ' + signature)
    start = source.index(signature); at = source.index('{', start); end = at + 1; depth = 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}'); end += 1
    if depth:
        raise AssertionError('unterminated actual focus seam')
    return source[start:end]


class FocusReasonTests(unittest.TestCase):
    def test_same_uid_window_shape_is_distinct_from_foreign_uid_without_admission_change(self):
        source = (JAVA / 'AndroidInsideFocus.java').read_text()
        focus = '\n'.join(block(source, signature) for signature in (
            'static final class Scope', 'static final class Sample', 'static final class Snapshot',
            'private static void validate(Scope scope, Snapshot value)',
            'static boolean decide(Scope scope, Snapshot queried, Snapshot current)',
            'private static void check(boolean value, String code)'))
        display = (JAVA / 'AndroidInsideDisplay.java').read_text()
        codes = display[display.index('    private static final java.util.Set<String> FIXED_CODES'): 
                        display.index('    /** Carries a constructor-validated constant')]
        fixed = block(display, 'static final class FixedFailure extends Exception')
        check = block(display, 'static void check(boolean allowed, String fixedCode)')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            f = root / 'AndroidInsideFocus.java'
            f.write_text('package dev.loopy.desktop;\nimport java.util.HashSet;\nimport java.util.Objects;\n'
                         'final class AndroidInsideFocus {\n' + focus + '\n}\n')
            d = root / 'AndroidInsideDisplay.java'
            d.write_text('package dev.loopy.desktop;\nfinal class AndroidInsideDisplay {\n'
                         + codes + fixed + '\n' + check + '\n}\n')
            compiled = subprocess.run([str(JDK / 'javac'), '--release', '8', '-d', directory,
                                       str(f), str(d), str(JAVA / 'AndroidInsideChildDiagnostic.java'),
                                       str(ROOT / 'tests/java/AndroidInsideFocusReasonTests.java')],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run([str(JDK / 'java'), '-cp', directory,
                                     'dev.loopy.desktop.AndroidInsideFocusReasonTests'],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == '__main__': unittest.main()
