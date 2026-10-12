"""Real Java settings observer and job publication; host Os boundary is synthetic."""
import os
import json
import re
from pathlib import Path
import subprocess
import tempfile
import unittest
import time

from test_tablet_input import JDK, ROOT, SOURCE, STUBS
from test_guest_command_errors import HANDLER

DELAYED_RUNTIME = '''package dev.loopy.desktop;
public class RuntimeSession implements AutoCloseable {
public static final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1);
public static final java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
public RuntimeSession(android.content.Context context){}
public RuntimeResult run(java.util.List<String> args,long timeout)throws InterruptedException {
entered.countDown();if(!release.await(3,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("worker gate timed out");
return new RuntimeResult();}public void close(){} }'''


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class GuestReadySettingsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-ready-settings-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.classes = Path(cls.temp.name)
        files = []
        for name, value in dict(STUBS, **{'android/os/Handler.java': HANDLER,
                                       'dev/loopy/desktop/RuntimeSession.java': DELAYED_RUNTIME}).items():
            path = cls.classes / 'stubs' / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(value)
            files.append(path)
        files += list((ROOT / 'tests/java/guest-error-fixtures').rglob('*.java'))
        files += [ROOT / 'tests/java/GuestReadySettingsHarness.java', SOURCE / 'DesktopCommands.java',
                  SOURCE / 'GuestCommandErrors.java', SOURCE / 'ImeInputPolicy.java',
                  ROOT / 'tests/java/terminal-fixtures/android/view/KeyEvent.java',
                  ROOT / 'tests/java/input-fixtures/android/view/InputDevice.java']
        files += list(SOURCE.glob('GuestReadySettings*.java'))
        run = subprocess.run([str(JDK / 'bin/javac'), '-encoding', 'UTF-8', '-d', str(cls.classes),
                              *map(str, files)], capture_output=True, text=True, timeout=30)
        if run.returncode:
            raise AssertionError(run.stdout + run.stderr)

    def contract(self, mode):
        with tempfile.TemporaryDirectory(prefix='loopy-ready-files-') as folder:
            os.mkfifo(Path(folder) / 'fifo')
            run = subprocess.run([str(JDK / 'bin/java'), '-cp', str(self.classes),
                                  'dev.loopy.desktop.GuestReadySettingsHarness', mode, folder],
                                 capture_output=True, text=True, timeout=10)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            if mode == 'timestamps':
                # Feed the exact Java-published records to the real guest generation fence.
                from test_omarchy_actions import module
                worker = module('session_actions')
                cutoff = int(re.search(r'CUTOFF ([0-9]+)', run.stdout).group(1))
                self.assertLessEqual(cutoff, time.monotonic_ns())
                directory = Path(folder) / 'wayland'
                (directory / 'actions-old.generation.json').write_text(json.dumps(
                    {'signature': 'abcdef123_101_999', 'minimum_ns': cutoff}))
                applied = []
                class Commands:
                    def execute(self, job): applied.append(job)
                with worker.Worker(directory, 'old', Commands()) as queue:
                    queue.ready('abcdef123_101_999')
                    queue.consume()
                self.assertEqual(applied, [{'action': 'window', 'operation': 'scale-125'}])
                self.assertFalse((directory / 'error-old.log').exists(), 'valid retired scale should be quiet')
                self.assertEqual(list(directory.glob('command-old-*.json')), [])

    def test_actual_commands_reapply_latest_scale_on_first_and_replacement_ready(self): self.contract('commands')
    def test_ready_republish_same_signature_does_not_duplicate(self): self.contract('dedup')
    def test_delayed_callback_uses_latest_scale_and_retires_on_token_change(self): self.contract('callbacks')
    def test_inflight_read_cannot_adopt_replacement_owner_under_same_token(self): self.contract('inflight')
    def test_same_token_owner_change_retires_callback_without_duplicate_rearm(self): self.contract('owners')
    def test_closed_and_non_omarchy_sessions_do_not_watch(self): self.contract('inactive')
    def test_reader_requires_typed_current_private_regular_record(self): self.contract('reader')
    def test_reader_rejects_fifo_symlink_overflow_and_stat_drift(self): self.contract('unsafe')
    def test_queued_old_scale_timestamp_is_preserved_and_reapply_is_fresh(self): self.contract('timestamps')


if __name__ == '__main__': unittest.main()
