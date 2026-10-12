"""A physical device or missing serial must never reach APK installation."""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "tools/test_android_vm.py"


class DeviceGuardTests(unittest.TestCase):
    def invoke(self, extra, qemu="0", state="device"):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            calls = root / "calls.jsonl"
            adb = root / "adb"
            adb.write_text(
                "#!/usr/bin/env python3\nimport sys,json\n"
                f"with open({str(calls)!r},'a') as f: f.write(json.dumps(sys.argv[1:])+'\\n')\n"
                f"print({state!r} if 'get-state' in sys.argv else {qemu!r})\n"
            )
            adb.chmod(0o755)
            output = root / "receipt"
            command = [sys.executable, str(SCRIPT), "--adb", str(adb), "--output", str(output), *extra]
            result = subprocess.run(command, capture_output=True, text=True, timeout=10)
            invoked = [json.loads(line) for line in calls.read_text().splitlines()] if calls.exists() else []
            return result, invoked, output.exists()

    def test_physical_device_refused_before_install_or_artifacts(self):
        result, calls, output = self.invoke(["--serial", "physical-serial"])
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertIn("VM", result.stderr)
        self.assertFalse(output)
        self.assertFalse(any("install" in call for call in calls), calls)

    def test_disconnected_device_refused(self):
        result, calls, output = self.invoke(["--serial", "emulator-5580"], qemu="1", state="offline")
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertIn("offline", result.stderr)
        self.assertFalse(output)
        self.assertFalse(any("install" in call for call in calls), calls)

    def test_missing_serial_does_not_call_adb(self):
        result, calls, output = self.invoke([])
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertIn("serial", result.stderr)
        self.assertEqual(calls, [])
        self.assertFalse(output)


if __name__ == "__main__":
    unittest.main()
