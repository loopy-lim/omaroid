"""Production observer/Os adapter contracts; VM verifies the real Android syscall path."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_tablet_input import JDK, ROOT, SOURCE, STUBS

HANDLER = '''package android.os;
public final class Handler {
private static final java.util.concurrent.ConcurrentLinkedQueue<Runnable> tasks=new java.util.concurrent.ConcurrentLinkedQueue<>();
public Handler(Looper l){} public boolean post(Runnable r){tasks.add(r);return true;}
public static int size(){return tasks.size();}public static void drain(){Runnable r;while((r=tasks.poll())!=null)r.run();}
}'''


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class GuestCommandErrorsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix="loopy-guest-errors-")
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.output = Path(cls.tmp.name)
        files = []
        for name, value in dict(STUBS, **{"android/os/Handler.java": HANDLER}).items():
            path = cls.output / "stubs" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(value)
            files.append(path)
        files += list((ROOT / "tests/java/guest-error-fixtures").rglob("*.java"))
        files += [ROOT / "tests/java/GuestCommandErrorsHarness.java", SOURCE / "DesktopCommands.java", SOURCE / "ImeInputPolicy.java",
                  ROOT / "tests/java/terminal-fixtures/android/view/KeyEvent.java", ROOT / "tests/java/input-fixtures/android/view/InputDevice.java"]
        files += [path for path in SOURCE.glob("GuestCommandError*.java")]
        files += [SOURCE / "GuestReadySettings.java"]
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(cls.output), *map(str, files)],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_contract(self, mode):
        with tempfile.TemporaryDirectory(prefix="loopy-guest-error-files-") as temporary:
            os.mkfifo(Path(temporary) / "fifo")
            result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.output),
                                     "dev.loopy.desktop.GuestCommandErrorsHarness", mode, temporary],
                                    capture_output=True, text=True, timeout=8)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_only_known_type_only_guest_error_formats_are_accepted(self): self.run_contract("parser")
    def test_android_adapter_requires_safe_flags_regular_fd_and_always_closes(self): self.run_contract("adapter")
    def test_android_adapter_rejects_overflow_and_mutating_stat(self): self.run_contract("bounded")
    def test_one_published_error_delivers_once_but_new_inode_delivers_again(self): self.run_contract("dedup")
    def test_ui_callback_is_cancelled_on_token_change_and_session_end(self): self.run_contract("session")
    def test_inflight_read_cannot_report_into_replacement_session(self): self.run_contract("inflight")
    def test_delayed_main_thread_has_only_one_pending_observer_callback(self): self.run_contract("backlog")
    def test_close_cancels_queued_callback_and_prevents_restart(self): self.run_contract("close")
    def test_default_desktop_commands_constructor_creates_no_observer_or_os_reads(self): self.run_contract("default-off")
    def test_opt_in_desktop_commands_factory_observes_only_active_session(self): self.run_contract("factory")
    def test_invalid_tokens_do_not_read_and_valid_session_uses_fixed_delay(self): self.run_contract("inactive")
    def test_session_replacements_share_one_pending_ui_callback_slot(self): self.run_contract("transition-backlog")


if __name__ == "__main__":
    unittest.main()
