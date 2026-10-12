"""Pure bootstrap identity/quoting/receipt tests; every subprocess entry is forbidden."""
import json
import shlex
import tempfile
import types
import unittest
import subprocess
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'dev/android-inside-host'


def module():
    if not SOURCE.exists():
        raise AssertionError('production inside bootstrap is missing')
    result = types.ModuleType('inside_host_tests')
    result.__file__ = str(SOURCE)
    exec(compile(SOURCE.read_bytes(), str(SOURCE), 'exec'), result.__dict__)
    return result


class BootstrapTests(unittest.TestCase):
    def setUp(self):
        self.block = patch('subprocess.run', side_effect=AssertionError('device execution forbidden'))
        self.block.start(); self.addCleanup(self.block.stop)
        self.popen = patch('subprocess.Popen', side_effect=AssertionError('process execution forbidden'))
        self.popen.start(); self.addCleanup(self.popen.stop)

    def test_exact_pm_uid_and_monolithic_base_path_only(self):
        m = module()
        self.assertEqual(m.package_uid('package:dev.loopy.desktop uid:10330\n'), 10330)
        self.assertEqual(m.apk_path('package:/data/app/~~abc/dev.loopy.desktop-xyz/base.apk\n'),
                         '/data/app/~~abc/dev.loopy.desktop-xyz/base.apk')
        for value in ('package:org.other uid:10330\n', 'package:dev.loopy.desktop uid:2000\n',
                      'package:dev.loopy.desktop uid:10330\npackage:org.other uid:10\n'):
            with self.assertRaises(m.Failure): m.package_uid(value)
        for value in ('package:/data/app/../base.apk\n', 'package:/data/app/a/base.apk\npackage:/data/app/a/split.apk\n',
                      'package:/data/app/a/$(id)/base.apk\n'):
            with self.assertRaises(m.Failure): m.apk_path(value)

    def test_pid_birth_and_exact_cmdline_fence_reuse_and_private_args(self):
        m = module(); line = '42 (own (shell)) S 1 ' + ' '.join(['0'] * 17 + ['999'])
        self.assertEqual(m.parse_stat(line, 42), dict(pid=42, ppid=1, state='S', birth=999))
        for changed in (line.replace('42 (', '43 ('), line.replace(') S ', ') Z '), '42 malformed'):
            with self.assertRaises(m.Failure): m.parse_stat(changed, 42)
        args = m.broker_argv('token-1', 10330, 7)
        raw = b'\0'.join(v.encode() for v in args) + b'\0'
        self.assertEqual(m.commandline(raw, args), args)
        with self.assertRaises(m.Failure): m.commandline(raw.replace(b'token-1', b'token-2'), args)
        with self.assertRaises(m.Failure): m.commandline(raw + b'private\0', args)

    def test_generated_script_has_only_fixed_commands_and_safe_exact_arguments(self):
        m = module(); path = '/data/app/~~abc/dev.loopy.desktop-xyz/base.apk'
        text = m.startup_script(path, 'token-1', 10330, 7).decode('ascii')
        self.assertNotIn('eval', text); self.assertNotIn('su ', text)
        self.assertIn('CLASSPATH=' + shlex.quote(path), text)
        self.assertEqual(shlex.split(text.split('exec ')[-1].strip()), m.broker_argv('token-1', 10330, 7))
        for token in ('x;id', 'x$(id)', '../x', 'x\nother'):
            with self.assertRaises(m.Failure): m.startup_script(path, token, 10330, 7)

    def test_status_exact_pid_tgid_and_all_four_uids(self):
        m = module(); row = 'Name:\tapp_process\nTgid:\t42\nPid:\t42\nUid:\t2000\t2000\t2000\t2000\n'
        self.assertEqual(m.parse_status(row, 42, 2000), dict(pid=42, tgid=42, uid=2000))
        for changed in (row.replace('Pid:\t42', 'Pid:\t43'), row.replace('Tgid:\t42', 'Tgid:\t43'),
                        row.replace('2000\t2000\t2000\t2000', '2000\t0\t2000\t2000'),
                        row+'Uid:\t2000\t2000\t2000\t2000\n', row.replace('Uid:', 'Other:'),
                        row+'Pid:\t42\n', row+'x'*16384, row.replace('Tgid:\t42', 'Tgid:\t42 42')):
            with self.assertRaises(m.Failure): m.parse_status(changed, 42, 2000)
        self.assertNotIn('stat -c %u', m.status_guard(42, 2000))
        self.assertIn('/proc/42/status', m.status_guard(42, 2000))

    def test_stop_mismatch_never_signals_and_success_is_exact_pid_only(self):
        m = module(); expected = dict(uid=2000, pid=42, birth=999, argv=m.broker_argv('token-1', 10330, 7),
                                     classpath='/data/app/a/base.apk', apk_sha256='a'*64)
        calls = []
        for field, value in (('birth', 1000), ('uid', 10330), ('argv', ['sh']), ('apk_sha256', 'b'*64),
                             ('classpath', '/data/app/other/base.apk')):
            with self.assertRaises(m.Failure): m.stop_verified(expected, {**expected, field:value}, calls.append)
            self.assertEqual(calls, [])
        m.stop_verified(expected, expected.copy(), calls.append)
        self.assertEqual(calls, [['kill', '-TERM', '42']])

    def test_receipt_no_clobber_and_redirect_guard(self):
        m = module()
        with tempfile.TemporaryDirectory() as d:
            root = Path(d); (root/'build').mkdir(); p = root/'build/receipt.json'
            m.write_receipt(p, {'schema':1}, root)
            with self.assertRaises(m.Failure): m.write_receipt(p, {'schema':2}, root)
            self.assertEqual(json.loads(p.read_bytes()), {'schema':1})
            link = root/'build/link'; link.symlink_to(root/'build', target_is_directory=True)
            with self.assertRaises(m.Failure): m.write_receipt(link/'other.json', {'schema':1}, root)

    def test_only_fixed_broker_log_token_is_exportable(self):
        m = module()
        self.assertEqual(m.broker_logs(b'', b''), [])
        self.assertEqual(m.broker_logs(b'', b'LOOPY_INSIDE_HOST_UNAVAILABLE\n'), ['HOST_UNAVAILABLE'])
        for out, err in ((b'pixels', b''), (b'', b'private stack\n'), (b'', b'LOOPY_INSIDE_HOST_UNAVAILABLE\n'*2)):
            with self.assertRaises(m.Failure): m.broker_logs(out, err)

    def test_remote_missing_proc_preserves_exit_code_and_stderr(self):
        m = module(); d = m.Device('/tmp/adb', 'public-serial')
        failure = subprocess.CompletedProcess([], 1, b'', b'fixed absent\n')
        with patch.object(m.subprocess, 'run', return_value=failure) as run:
            response = d.shell(['test', '-d', '/proc/42'], success=False)
            self.assertEqual(response.returncode, 1)
            self.assertEqual(response.stderr, b'fixed absent\n')
            self.assertEqual(run.call_args[0][0][3:5], ['shell', '-T'])
            with self.assertRaises(m.Failure): d.shell(['test', '-d', '/proc/42'])

    def test_remote_guard_script_uses_exit_status_transport(self):
        m = module(); d = m.Device('/tmp/adb', 'public-serial')
        with patch.object(m.subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, b'', b'')) as run:
            d.script('test -d /proc/42')
            self.assertEqual(run.call_args[0][0][3:5], ['shell', '-T'])


if __name__ == '__main__':
    unittest.main()
