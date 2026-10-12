"""Actual Display.sharedTask callback with real TaskGroup/Guard/Ticket.

Only platform peer/VD/current-row observations are doubles. A synthetic start
counter follows real admission; stale own-task witnesses must block it.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'android/src/dev/loopy/desktop'
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')


def actual_method(source, signature):
    if source.count(signature) != 1: raise AssertionError('ambiguous actual sharedTask seam')
    start = source.index(signature); opening = source.index('{', start); end = opening + 1; depth = 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}'); end += 1
    if depth: raise AssertionError('unterminated actual sharedTask seam')
    return source[start:end]


PREFIX = '''package dev.loopy.desktop;
import dev.loopy.desktop.AndroidInsideTargetGuard.*;
final class AndroidInsideDisplay {
 interface PeerGuard{void check()throws Exception;}
 final PeerGuard peer=()->{};final Ticket ticket;final int taskId=500,displayId=20;
 TaskRecord live;int liveReads;
 AndroidInsideDisplay(Ticket ticket,TaskRecord live){this.ticket=ticket;this.live=live;}
 private void guardDisplay(){} // Same live private VD remains even if its former task left.
 private Object ownRow(boolean emptyAllowed,boolean mayClaim){
  if(emptyAllowed||mayClaim)throw new AssertionError("shared proof attempted cleanup ownership acquisition");
  liveReads++;if(live==null)throw new IllegalStateException("fixed-own-row-missing");return live;}
 private static TaskRecord record(Object row){return (TaskRecord)row;}
'''


class SharedTaskWitnessTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(); cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        fixture = cls.directory / 'dev/loopy/desktop/AndroidInsideDisplay.java'
        fixture.parent.mkdir(parents=True)
        source = (JAVA / 'AndroidInsideDisplay.java').read_text()
        fixture.write_text(PREFIX + actual_method(source,
            'boolean sharedTask(AndroidInsideTargetGuard.Descriptor requested, AndroidInsideTargetGuard.TaskRecord actual)') + '\n}\n')
        names = ['AndroidInsideUri', 'AndroidInsideProtocol', 'AndroidInsideTargetGuard', 'AndroidInsideTaskGroup']
        sources = [str(JAVA / (name + '.java')) for name in names]
        sources += [str(fixture), str(ROOT / 'tests/java/AndroidInsideSharedTaskWitnessTests.java')]
        result = subprocess.run([str(JDK / 'javac'), '-encoding', 'UTF-8', '--release', '8',
            '-d', str(cls.directory), *sources], capture_output=True, text=True, timeout=30)
        if result.returncode: raise AssertionError(result.stderr)

    def exercise(self, case):
        result = subprocess.run([str(JDK / 'java'), '-cp', str(self.directory),
            'dev.loopy.desktop.AndroidInsideSharedTaskWitnessTests', case], capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_stale_global_row_cannot_exempt_missing_moved_or_changed_live_task(self): self.exercise('stale')
    def test_live_same_lease_and_same_package_top_transition_still_admit(self): self.exercise('healthy')


if __name__ == '__main__': unittest.main()
