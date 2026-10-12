"""Actual TargetGuard/Ticket admission; optional pure TaskGroup after it exists.

Before the feature exists, the adapter calls the real legacy two-argument admit.
The desired concurrent admission then fails on TASK_CONFLICT, not absent APIs.
Group behavior is reached only after that admission works; its execution marker
must be true in the eventual GREEN log. No Android/device operations are used.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'android/src/dev/loopy/desktop'
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')


class SharedTaskTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(); cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        names = ['AndroidInsideUri', 'AndroidInsideProtocol', 'AndroidInsideTargetGuard']
        if (JAVA / 'AndroidInsideTaskGroup.java').is_file(): names.append('AndroidInsideTaskGroup')
        sources = [str(JAVA / (name + '.java')) for name in names]
        sources.append(str(ROOT / 'tests/java/AndroidInsideSharedTasksTests.java'))
        result = subprocess.run([str(JDK / 'javac'), '-encoding', 'UTF-8', '--release', '8',
            '-d', str(cls.directory), *sources], capture_output=True, text=True, timeout=30)
        if result.returncode: raise AssertionError(result.stderr)

    def exercise(self, case):
        result = subprocess.run([str(JDK / 'java'), '-cp', str(self.directory),
            'dev.loopy.desktop.AndroidInsideSharedTasksTests', case], capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stderr)
        if case == 'concurrent': self.assertIn('group_branch_executed=true', result.stdout)

    def test_claimed_owned_mode4_task_allows_distinct_second_lease(self): self.exercise('concurrent')
    def test_unowned_same_uid_or_package_still_refuses(self): self.exercise('unowned')
    def test_legacy_two_argument_admission_stays_conservative(self): self.exercise('legacy')
    def test_descriptor_change_still_refuses_before_start(self): self.exercise('changed')


if __name__ == '__main__': unittest.main()
