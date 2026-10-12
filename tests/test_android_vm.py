"""Check VM instrumentation case selection without contacting an Android device."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "tools/test_android_vm.py"


class VmCaseSelectionTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        (self.root / "tools").mkdir()
        (self.root / "build").mkdir()
        shutil.copyfile(SCRIPT, self.root / "tools/test_android_vm.py")
        app = self.root / "build/loopy-desktop-debug.apk"
        tests = self.root / "build/loopy-desktop-test.apk"
        app.write_bytes(b"fake app")
        tests.write_bytes(b"fake tests")
        hashes = {"app": hashlib.sha256(app.read_bytes()).hexdigest(),
                  "test": hashlib.sha256(tests.read_bytes()).hexdigest()}
        (self.root / "build/build-receipt.json").write_text(json.dumps({
            "apks": {name: {"sha256": value} for name, value in hashes.items()}
        }))
        self.endpoint = self.root / "endpoint.json"
        self.endpoint.write_text(json.dumps({"host": "127.0.0.1", "user": "loopy-fixture", "port": 32123,
                                             "nonce": "a" * 32, "public_key": "ssh-rsa " + "A" * 256}))
        self.calls = self.root / "calls.jsonl"
        self.setting = self.root / "immersive-setting.txt"
        self.setting.write_text("null")
        self.adb = self.root / "adb"
        self.adb.write_text(
            "#!/usr/bin/env python3\n"
            "import json,os,shlex,sys\n"
            "from pathlib import Path\n"
            "args=sys.argv[1:]\n"
            "with open(os.environ['FAKE_ADB_CALLS'],'a') as f: f.write(json.dumps(args)+'\\n')\n"
            "remote=args[args.index('shell')+1:] if 'shell' in args else []\n"
            "remote=shlex.split(remote[0]) if len(remote)==1 else remote\n"
            "setting=Path(os.environ['FAKE_ADB_SETTING'])\n"
            "if remote[:1]==['settings'] and remote[2]=='system': setting=setting.with_name('pin-setting.txt'); setting.write_text('null') if not setting.exists() else None\n"
            "if remote[:2]==['settings','get']: print(setting.read_text())\n"
            "elif remote[:2]==['settings','put']:\n"
            " if os.environ.get('FAKE_ADB_IGNORE_PUT')!='1': setting.write_text(remote[-1])\n"
            "elif remote[:2]==['settings','delete']: setting.write_text('null')\n"
            "elif 'get-state' in args: print('device')\n"
            "elif 'getprop' in args: print('1')\n"
            "elif 'install' in args: print('Success')\n"
            "elif 'instrument' in remote: print('INSTRUMENTATION_RESULT: report='+os.environ['FAKE_ADB_REPORT'])\n"
        )
        self.adb.chmod(0o755)

    def invoke(self, report, *extra, ignore_put=False):
        output = self.root / "result"
        env = dict(os.environ, FAKE_ADB_CALLS=str(self.calls), FAKE_ADB_REPORT=json.dumps(report),
                   FAKE_ADB_SETTING=str(self.setting), FAKE_ADB_IGNORE_PUT="1" if ignore_put else "0")
        result = subprocess.run(
            [sys.executable, str(self.root / "tools/test_android_vm.py"),
             "--adb", str(self.adb), "--serial", "emulator-5580", "--output", str(output),
             "--ssh-fixture-endpoint", str(self.endpoint),
             *extra],
            capture_output=True, text=True, timeout=10, env=env,
        )
        calls = [json.loads(line) for line in self.calls.read_text().splitlines()] if self.calls.exists() else []
        receipt = json.loads((output / "receipt.json").read_text()) if output.exists() else None
        return result, calls, receipt

    def test_single_case_is_forwarded_and_receipted(self):
        report = {"uid": 10123, "failures": 0,
                  "tests": [{"name": "desktopUnicodeInput", "passed": True}]}
        result, calls, receipt = self.invoke(report, "--suite", "desktop", "--case", "desktopUnicodeInput")
        self.assertEqual(result.returncode, 0, result.stderr)
        instrument = next(__import__("shlex").split(call[-1]) for call in calls if call[-1].startswith("am instrument"))
        self.assertEqual(instrument[instrument.index("case") - 1:instrument.index("case") + 2],
                         ["-e", "case", "desktopUnicodeInput"])
        self.assertEqual(instrument[instrument.index("ssh_fixture_key") + 1], "ssh-rsa " + "A" * 256)
        self.assertEqual(receipt["suite"], "desktop")
        self.assertEqual(receipt["case"], "desktopUnicodeInput")
        self.assertEqual(receipt["status"], "passed")
        self.assertIsNone(receipt["vm_setup"]["original"])
        self.assertTrue(receipt["vm_setup"]["verified"])
        self.assertTrue(receipt["vm_setup"]["restored"])
        self.assertEqual(self.setting.read_text(), "null")

    def test_single_case_does_not_accept_a_different_or_extra_test(self):
        report = {"uid": 10123, "failures": 0,
                  "tests": [{"name": "desktopUnicodeInput", "passed": True},
                            {"name": "desktopClipboardRoundTrip", "passed": True}]}
        result, _, receipt = self.invoke(report, "--case", "desktopUnicodeInput")
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertEqual(receipt["status"], "failed")

    def test_bad_case_is_rejected_before_any_adb_call(self):
        report = {"uid": 10123, "failures": 0, "tests": []}
        result, calls, receipt = self.invoke(report, "--case", "desktopUnicodeInput;id")
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertIn("case", result.stderr)
        self.assertEqual(calls, [])
        self.assertIsNone(receipt)

    def test_short_full_suite_cannot_pass(self):
        report = {"uid": 10123, "failures": 0,
                  "tests": [{"name": str(index), "passed": True} for index in range(4)]}
        result, _, receipt = self.invoke(report)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIsNone(receipt["case"])
        self.assertEqual(receipt["status"], "failed")
        self.assertTrue(receipt["screen_pin_setup"]["restored"])
        self.assertEqual(self.setting.with_name("pin-setting.txt").read_text(), "null")

    def test_pin_case_failure_restores_owned_vm_setting(self):
        name = "linuxFocusBlocksHomeAndEmergencyKeepsGuest"
        report = {"uid": 10123, "failures": 1, "tests": [{"name": name, "passed": False}]}
        result, calls, receipt = self.invoke(report, "--case", name)
        self.assertEqual(result.returncode, 1, result.stderr)
        setup = receipt["screen_pin_setup"]
        self.assertTrue(setup["snapshot_read"] and setup["write_attempted"] and setup["restored"])
        self.assertIsNone(setup["original"])
        self.assertEqual(self.setting.with_name("pin-setting.txt").read_text(), "null")
        self.assertFalse(any("grant" in str(call) for call in calls))

    def test_already_confirmed_skips_setting_write(self):
        self.setting.write_text("confirmed")
        report = {"uid": 10123, "failures": 0,
                  "tests": [{"name": "desktopUnicodeInput", "passed": True}]}
        result, calls, receipt = self.invoke(report, "--case", "desktopUnicodeInput")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(receipt["vm_setup"]["write_attempted"])
        self.assertTrue(receipt["vm_setup"]["restored"])
        self.assertFalse(any("settings put" in str(call) or "settings delete" in str(call)
                             for call in calls))

    def test_original_value_with_shell_metacharacters_is_restored_literally(self):
        original = "prior value;$(id)"
        self.setting.write_text(original)
        report = {"uid": 10123, "failures": 0,
                  "tests": [{"name": "desktopUnicodeInput", "passed": True}]}
        result, _, receipt = self.invoke(report, "--case", "desktopUnicodeInput")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(receipt["vm_setup"]["original"], original)
        self.assertTrue(receipt["vm_setup"]["restored"])
        self.assertEqual(self.setting.read_text(), original)

    def test_setup_readback_failure_stops_before_install(self):
        report = {"uid": 10123, "failures": 0,
                  "tests": [{"name": "desktopUnicodeInput", "passed": True}]}
        result, calls, receipt = self.invoke(report, "--case", "desktopUnicodeInput", ignore_put=True)
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertFalse(any("install" in call or "instrument" in call for call in calls))
        self.assertEqual(receipt["status"], "failed")
        self.assertFalse(receipt["vm_setup"]["verified"])
        self.assertTrue(receipt["vm_setup"]["restored"])
        self.assertEqual(self.setting.read_text(), "null")


if __name__ == "__main__":
    unittest.main()
