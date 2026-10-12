"""Actual SendGuard + extracted actual Shell classifier/line + actual diagnostic scanner.

Only ROOT executes this pure host harness. Boundary stubs supply exception types;
there is no socket, proc, Android Binder, device timing or runtime-cause proof.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
JAVA = ROOT / 'android/src/dev/loopy/desktop'


def block(source, signature):
    if source.count(signature) != 1:
        raise AssertionError('missing or ambiguous send diagnostic boundary')
    start = source.index(signature)
    at = source.index('{', start)
    end, depth = at + 1, 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    if depth:
        raise AssertionError('unterminated send diagnostic boundary')
    return source[start:end]


STUBS = {
    'android/system/ErrnoException.java': '''package android.system;
public final class ErrnoException extends Exception {
 public final int errno; public ErrnoException(String ignored,int value){errno=value;}
}
''',
    'dev/loopy/desktop/AndroidInsideDisplay.java': '''package dev.loopy.desktop;
final class AndroidInsideDisplay {
 static final class FixedFailure extends Exception {
  final String code; FixedFailure(String value){code=value;}
 }
}
''',
    'dev/loopy/desktop/AndroidInsideTargetGuard.java': '''package dev.loopy.desktop;
final class AndroidInsideTargetGuard {
 enum Reason {TARGET_CHANGED}
 static final class Refused extends Exception {final Reason reason=Reason.TARGET_CHANGED;}
}
''',
    'dev/loopy/desktop/AndroidInsideBrokerPolicy.java': '''package dev.loopy.desktop;
final class AndroidInsideBrokerPolicy {
 enum ErrorCode {TASK_MISMATCH}
 static final class Rejected extends Exception {final ErrorCode code=ErrorCode.TASK_MISMATCH;}
}
''',
}


class SendDiagnosticTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.directory = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.directory.cleanup)
        root = Path(cls.directory.name)
        files = []
        for name, source in STUBS.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(source)
            files.append(path)
        shell = (JAVA / 'AndroidInsideShell.java').read_text()
        extracted = '\n'.join(block(shell, signature) for signature in (
            'enum Stage {', 'static String failureCode(Throwable failure)',
            'static String failureLine(Stage stage, Throwable failure, long sequence)'))
        path = root / 'dev/loopy/desktop/SendDiagnosticShell.java'
        path.write_text('package dev.loopy.desktop;\nimport java.io.IOException;\n'
                        'import android.system.ErrnoException;\n'
                        'final class SendDiagnosticShell {\n' + extracted + '\n}\n')
        files += [path, JAVA / 'AndroidInsideSendGuard.java',
                  JAVA / 'AndroidInsideChildDiagnostic.java',
                  ROOT / 'tests/java/AndroidInsideSendDiagnosticTests.java']
        result = subprocess.run([str(JDK / 'javac'), '--release', '8', '-d', str(root),
                                 *map(str, files)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stderr)

    def exercise(self, case):
        result = subprocess.run([str(JDK / 'java'), '-cp', self.directory.name,
                                 'dev.loopy.desktop.AndroidInsideSendDiagnosticTests', case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_partial_packet_timeout_is_typed_and_scanned_exactly(self): self.exercise('timeout')
    def test_final_flush_and_checks_consuming_budget_emit_same_typed_timeout(self): self.exercise('flush')
    def test_nested_io_and_reflection_wrappers_preserve_typed_reason(self): self.exercise('wrappers')
    def test_plain_io_message_never_becomes_typed_reason_or_raw_output(self): self.exercise('privacy')
    def test_peer_and_errno_failures_preserve_existing_classification(self): self.exercise('identity')
    def test_clock_chunk_failed_and_no_packet_remain_untyped(self): self.exercise('other')


if __name__ == '__main__':
    unittest.main()
