"""Termination must include stubborn descendants without signaling unrelated jobs."""
import os
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class RuntimeLauncherTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.launcher = Path(cls.temp.name) / "launcher"
        compiled = subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror",
                                   str(ROOT / "native/runtime-supervisor.c"), "-o", str(cls.launcher)],
                                  text=True, capture_output=True)
        if compiled.returncode:
            raise AssertionError("owned process supervisor unavailable: " + compiled.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def test_preserves_child_exit_status_and_output(self):
        result = subprocess.run([str(self.launcher), "/bin/sh", "-c", "printf owned-output; exit 7"],
                                text=True, capture_output=True, timeout=3)
        self.assertEqual(result.returncode, 7)
        self.assertEqual(result.stdout, "owned-output")

    def test_termination_kills_stubborn_process_group(self):
        pid_file = Path(self.temp.name) / "child.pid"
        script = 'trap "" TERM; echo $$ > "$1"; sleep 30 & wait'
        child = subprocess.Popen([str(self.launcher), "/bin/sh", "-c", script, "test", str(pid_file)],
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        deadline = time.monotonic() + 3
        while not pid_file.exists() and time.monotonic() < deadline:
            time.sleep(.01)
        self.assertTrue(pid_file.exists(), "owned child never started")
        guest_pid = int(pid_file.read_text())
        unrelated = subprocess.Popen(["/bin/sleep", "30"])
        try:
            child.terminate()
            child.communicate(timeout=3)
            self.assertIsNone(unrelated.poll(), "termination signaled an unrelated process")
            with self.assertRaises(ProcessLookupError):
                os.kill(guest_pid, 0)
        finally:
            if child.poll() is None:
                child.kill()
                child.communicate()
            unrelated.terminate()
            unrelated.wait(timeout=3)


if __name__ == "__main__":
    unittest.main()
