"""Independent regressions for owned descendants and exact APK receipts."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]


class RuntimeReviewTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory()
        cls.launcher = Path(cls.temporary.name) / "launcher"
        subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror",
                        str(ROOT / "native/runtime-supervisor.c"), "-o", str(cls.launcher)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.temporary.cleanup()

    def launch_owned_descendant(self, directory, detached, exit_parent):
        worker = directory / "worker.py"
        pid_file = directory / "descendant.pid"
        worker.write_text(f'''import pathlib, subprocess, time
child = subprocess.Popen(['/bin/sleep', '30'], start_new_session={detached!r})
pathlib.Path({str(pid_file)!r}).write_text(str(child.pid))
{'pass' if exit_parent else 'time.sleep(30)'}
''')
        supervisor = subprocess.Popen([str(self.launcher), sys.executable, str(worker)],
                                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = time.monotonic() + 3
        while not pid_file.exists() and time.monotonic() < deadline:
            time.sleep(.01)
        if not pid_file.exists():
            supervisor.kill()
            supervisor.wait(timeout=3)
            self.fail("owned descendant never started")
        return supervisor, int(pid_file.read_text())

    @staticmethod
    def is_live(pid):
        try:
            os.kill(pid, 0)
            # Linux adopted children may briefly remain zombies until reaped.
            status = Path(f"/proc/{pid}/stat")
            if status.exists() and status.read_text().split(")", 1)[1].split()[0] == "Z":
                return False
            return True
        except ProcessLookupError:
            return False

    def cleanup_owned(self, supervisor, descendant):
        if supervisor.poll() is None:
            supervisor.kill()
        supervisor.wait(timeout=3)
        try:
            os.kill(descendant, signal.SIGKILL)
        except ProcessLookupError:
            pass

    def test_normal_exit_does_not_leave_an_owned_background_child(self):
        with tempfile.TemporaryDirectory() as temp:
            supervisor, descendant = self.launch_owned_descendant(Path(temp), False, True)
            unrelated = subprocess.Popen(["/bin/sleep", "30"])
            try:
                self.assertEqual(supervisor.wait(timeout=3), 0)
                self.assertFalse(self.is_live(descendant), "owned background child survived supervisor exit")
                self.assertIsNone(unrelated.poll(), "normal exit signaled an unrelated same-UID job")
            finally:
                self.cleanup_owned(supervisor, descendant)
                unrelated.terminate()
                unrelated.wait(timeout=3)

    def test_stop_does_not_leave_an_owned_child_that_created_a_session(self):
        with tempfile.TemporaryDirectory() as temp:
            supervisor, descendant = self.launch_owned_descendant(Path(temp), True, False)
            unrelated = subprocess.Popen(["/bin/sleep", "30"])
            try:
                supervisor.terminate()
                supervisor.wait(timeout=3)
                self.assertFalse(self.is_live(descendant), "setsid descendant survived supervisor stop")
                self.assertIsNone(unrelated.poll(), "stop signaled an unrelated same-UID job")
            finally:
                self.cleanup_owned(supervisor, descendant)
                unrelated.terminate()
                unrelated.wait(timeout=3)

    def test_vm_runner_rejects_a_stale_build_receipt_before_install(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            (project / "tools").mkdir()
            (project / "build").mkdir()
            script = project / "tools/test_android_vm.py"
            shutil.copyfile(ROOT / "tools/test_android_vm.py", script)
            app = project / "build/loopy-desktop-debug.apk"
            test = project / "build/loopy-desktop-test.apk"
            app.write_bytes(b"current-app-apk")
            test.write_bytes(b"current-test-apk")
            receipt = {"apks": {"app": {"sha256": hashlib.sha256(b"older-app-apk").hexdigest()},
                                "test": {"sha256": hashlib.sha256(test.read_bytes()).hexdigest()}}}
            (project / "build/build-receipt.json").write_text(json.dumps(receipt))
            calls = project / "calls.jsonl"
            report = {"uid": 10224, "selinux_context": "u:r:untrusted_app:s0", "target_sdk": 36,
                      "sdk": 36, "failures": 0, "tests": [
                          {"name": name, "passed": True} for name in (
                              "executesRealLinux", "preservesNonzeroExit", "timesOutAndCanRunAgain",
                              "boundsOutputWithoutBlocking")]}
            adb = project / "adb"
            adb.write_text(f'''#!{sys.executable}
import json, sys
with open({str(calls)!r}, 'a') as stream: stream.write(json.dumps(sys.argv[1:]) + '\\n')
args = sys.argv[1:]
if 'get-state' in args: print('device')
elif 'getprop' in args: print('1')
elif 'install' in args: print('Success')
elif 'instrument' in args: print('INSTRUMENTATION_RESULT: report=' + {json.dumps(report)!r})
''')
            adb.chmod(0o755)
            result = subprocess.run([sys.executable, str(script), "--adb", str(adb),
                                     "--serial", "emulator-review", "--output", str(project / "receipt")],
                                    text=True, capture_output=True, timeout=10)
            self.assertNotEqual(result.returncode, 0, "stale source/artifact provenance was accepted")
            invoked = [json.loads(line) for line in calls.read_text().splitlines()]
            self.assertFalse(any("install" in call for call in invoked), "stale receipt reached installation")


if __name__ == "__main__":
    unittest.main()
