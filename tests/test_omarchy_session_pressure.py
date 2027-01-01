import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch
import uuid

TERMUX = Path(__file__).resolve().parents[1] / 'termux'
sys.path.insert(0, str(TERMUX))
try:
    import omarchy_runtime as runtime
    import processes
finally:
    sys.path.pop(0)


PEER = '''
import json, signal, socket, sys
from pathlib import Path
short, component = Path(sys.argv[1]), sys.argv[2]
if component == 'x11':
    signal.pause()
path = short / 'wayland-omaroid'
if component == 'hyprland':
    path = short / 'hypr/abcdef0_1_2/.socket.sock'
    path.parent.mkdir(parents=True)
with socket.socket(socket.AF_UNIX) as server:
    server.bind(str(path))
    server.listen()
    while True:
        client, _ = server.accept()
        with client:
            if client.recv(128) == b'j/version':
                client.sendall(json.dumps({'commit': 'a' * 40}).encode())
'''

HOST = '''
import sys
from pathlib import Path
from types import SimpleNamespace
sys.path.insert(0, {termux!r})
import omarchy_runtime as m
class Desktop(m.Runtime):
    def __init__(self, home, prefix):
        super().__init__({home!r}, {prefix!r})
    def installed(self): pass
    def choose_display(self): return ':20'
    def x_ready(self, display): return True
    def screen(self, display): return 2560, 1706
    def commands(self, value):
        return [([sys.executable, {peer!r}, str(self.short), name], self.env) for name in m.COMPONENTS]
m.Runtime = Desktop
m.start_audio = lambda *args: SimpleNamespace(poll=lambda: None)
m.start_android = lambda *args: None
m.main()
'''


class SupervisorCadenceTests(unittest.TestCase):
    def test_idle_scan_waits_but_supervised_exit_and_stop_are_not_deferred(self):
        from unittest.mock import Mock, call
        stopping = Mock()
        stopping.wait.return_value = False
        child = Mock()
        child.poll.return_value = None
        self.assertFalse(runtime.wait_for_scan(stopping, [child]))
        self.assertEqual(stopping.wait.call_args_list, [call(.25)] * 4)
        self.assertEqual(child.poll.call_count, 4)
        stopping.wait.reset_mock()
        child.poll.return_value = 1
        with self.assertRaisesRegex(runtime.Failure, 'x11-exited'):
            runtime.wait_for_scan(stopping, [child])
        stopping.wait.assert_called_once_with(.25)
        stopping.wait.return_value = True
        self.assertTrue(runtime.wait_for_scan(stopping, [child]))


class SessionPressureTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir='/tmp', prefix='om-')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        home, prefix = self.root / 'files/home', self.root / 'files/usr'
        home.mkdir(parents=True)
        (prefix / 'bin').mkdir(parents=True)
        (prefix / 'bin/python3').symlink_to(sys.executable)
        self.desktop = runtime.Runtime(home, prefix)
        self.short = self.desktop.short
        peer = self.root / 'peer.py'
        peer.write_text(PEER)
        self.launcher = self.desktop.root / 'omarchy_runtime.py'
        self.launcher.write_text(HOST.format(termux=str(TERMUX), home=str(home), prefix=str(prefix), peer=str(peer)))

    def run_action(self, action, expected=0):
        result = subprocess.run([sys.executable, '-B', str(self.launcher), action, str(uuid.uuid4())],
                                capture_output=True, text=True, timeout=55)
        self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
        return json.loads(result.stdout)

    def wait_pressure(self, expected):
        deadline = time.monotonic() + 6
        while time.monotonic() < deadline:
            state = self.desktop.state()
            self.assertEqual(state['phase'], 'ready', state.get('reason'))
            if state.get('resourcePressure') == expected:
                return state
            time.sleep(.05)
        self.fail(f"expected {expected}, observed {state.get('resourcePressure')}")

    @unittest.skipUnless(sys.platform == 'linux', 'Linux subreaper, procfs and Unix peer credentials')
    def test_busy_apps_keep_the_same_session_and_recover_before_verified_stop(self):
        started = self.run_action('start')
        self.assertEqual(started['status'], 'ready')
        path = self.short / 'large-temp'
        files = [self.short / (f'temp-{i}-' + 'x' * 90) for i in range(257)]
        try:
            original = self.desktop.state()['processes']
            signal_process = runtime.signal_process
            def grow_before_signal(owner, sig):
                with path.open('wb') as stream:
                    stream.truncate(64 * 1024 * 1024 + 1)
                return signal_process(owner, sig)
            with patch.object(runtime, 'signal_process', side_effect=grow_before_signal):
                refused = self.desktop.run('stop', str(uuid.uuid4()))
            self.assertEqual(refused['reason'], 'resource-pressure')
            self.wait_pressure('resource-bounds')
            status = self.run_action('status')
            self.assertEqual(status['status'], 'ready')
            self.assertEqual(status['recovery'], 'save-and-close-busy-apps')
            self.assertEqual(status['resourcePressure'], 'resource-bounds')
            self.assertEqual(self.run_action('stop', 1)['reason'], 'resource-pressure')
            self.assertEqual(self.run_action('start')['token'], started['token'])
            for item in files: item.touch()
            path.unlink()
            self.wait_pressure('regular-resource-count')
            for item in files[200:]: item.unlink()
            state = self.wait_pressure(None)
            self.assertEqual(state['processes'], original)
            self.assertFalse(state['regularResources'])
            self.assertEqual(self.run_action('doctor')['recovery'], 'none')
        finally:
            path.unlink(missing_ok=True)
            for item in files[200:]: item.unlink(missing_ok=True)
            stopped = self.run_action('stop')
        self.assertTrue(stopped['terminationConfirmed'])
        self.assertEqual(set(os.listdir(self.short)), {'owner.json'})
        self.assertTrue(processes.read_json(self.desktop.path)['terminationConfirmed'])
        self.assertTrue(all(processes.identity(row['pid']) is None for row in original))

    def test_app_rebind_and_exit_writes_preserve_data_and_allow_restart(self):
        peer = self.root / 'peer.py'
        peer.write_text(PEER.replace('    signal.pause()', '''    def save(*args):
        (short / 'final-save').write_text('preserve')
        (short / 'replacement').write_text('last edit')
        (short / 'replacement').replace(short / 'autosave')
        sys.exit(0)
    signal.signal(signal.SIGTERM, save)
    signal.pause()'''))
        started = self.run_action('start')
        try:
            folder = self.short / 'tmux-1000'
            folder.mkdir()
            (self.short / 'autosave').write_text('initial')
            (self.short / 'app-tmp' / 'doc').write_text('working')
            path = folder / 'default'
            with socket.socket(socket.AF_UNIX) as first:
                first.bind(str(path))
                time.sleep(1.2)
                folder.rename(self.root / 'previous')
                folder.mkdir()
                with socket.socket(socket.AF_UNIX) as second:
                    second.bind(str(path))
                    time.sleep(1.2)
                    self.assertEqual(self.run_action('doctor')['token'], started['token'])
        finally:
            self.run_action('stop')
        status = self.run_action('status')
        saved = self.desktop.root / status['exitQuarantine']['directory']
        self.assertEqual((saved / 'final-save').read_text(), 'preserve')
        self.assertEqual((saved / 'autosave').read_text(), 'last edit')
        self.assertEqual((saved / 'app-tmp/doc').read_text(), 'working')
        self.assertTrue((saved / 'tmux-1000/default').is_socket())
        self.assertEqual(set(os.listdir(self.short)), {'owner.json'})
        try:
            self.assertNotEqual(self.run_action('start')['token'], started['token'])
        finally:
            self.run_action('stop')

    def test_app_directories_do_not_accumulate_or_authorize_core_replacement(self):
        self.short.mkdir()
        value = dict(runtime=runtime.stamp(self.short), display=':20', appStorage='session')
        for n in range(20):
            dirs = [self.short / (f'temp-{n}-{i}-' + 'x' * 215) for i in range(250)]
            for item in dirs: item.mkdir()
            runtime.capture(self.short, self.desktop.prefix, value, [])
            for item in dirs: item.rmdir()
            self.assertEqual(value['directories'], {'.': value['runtime']})
        core = self.short / 'hypr'
        core.mkdir()
        runtime.capture(self.short, self.desktop.prefix, value, [])
        core.rename(self.root / 'saved')
        core.mkdir()
        with self.assertRaisesRegex(runtime.ResourceFailure, 'runtime-parent-changed'):
            runtime.capture(self.short, self.desktop.prefix, value, [])

    def test_exit_validates_core_before_preserving_replaced_app_fifo(self):
        self.short.mkdir()
        (self.short / 'owner.json').touch()
        tmp = self.short / 'app-tmp'
        tmp.mkdir()
        value = dict(runtime=runtime.stamp(self.short), display=':20', appStorage='session', appTemp=runtime.stamp(tmp))
        pipe = self.short / 'app-pipe'
        os.mkfifo(pipe)
        core = self.short / 'wayland-omaroid'
        with socket.socket(socket.AF_UNIX) as server:
            server.bind(str(core))
            runtime.capture(self.short, self.desktop.prefix, value, [])
        pipe.rename(self.root / 'old-pipe')
        os.mkfifo(pipe)
        core.rename(self.root / 'old-socket')
        core.write_text('foreign')
        with self.assertRaisesRegex(runtime.ResourceFailure, 'resource-replaced'):
            runtime.quarantine_unrecorded(self.desktop, value, retired=True)
        self.assertTrue(pipe.is_fifo())
        self.assertEqual(core.read_text(), 'foreign')
        self.assertTrue(tmp.is_dir())
        core.unlink()
        (self.root / 'old-socket').rename(core)
        report = runtime.quarantine_unrecorded(self.desktop, value, retired=True)
        self.assertTrue((self.desktop.root / report['directory'] / pipe.name).is_fifo())
        self.assertFalse(tmp.exists())
        runtime.cleanup(self.short, self.desktop.prefix, value)
        self.assertEqual(set(os.listdir(self.short)), {'owner.json'})

    def test_empty_tmp_is_not_quarantined_and_unknown_empty_directory_is_preserved(self):
        self.short.mkdir()
        path = self.short / 'app-tmp'
        path.mkdir()
        value = dict(runtime=runtime.stamp(self.short), appTemp=runtime.stamp(path), appStorage='session')
        self.assertIsNone(runtime.quarantine_unrecorded(self.desktop, value, retired=True))
        self.assertFalse(path.exists())
        self.assertFalse(list(self.desktop.root.glob('.exit-quarantine-*')))
        path.mkdir()
        value['appTemp'][1] = path.stat().st_ino + 1
        report = runtime.quarantine_unrecorded(self.desktop, value, retired=True)
        self.assertTrue((self.desktop.root / report['directory'] / path.name).is_dir())

    def test_replaced_tmp_mount_is_never_adopted_as_a_regular_file(self):
        self.short.mkdir()
        (self.short / 'owner.json').touch()
        path = self.short / 'app-tmp'
        path.mkdir()
        value = dict(runtime=runtime.stamp(self.short), display=':20', appTemp=runtime.stamp(path), appStorage='session')
        path.rename(self.root / 'original')
        path.write_bytes(b'preserve')
        runtime.capture(self.short, self.desktop.prefix, value, [])
        self.assertNotIn('app-tmp', value['regularResources'])
        report = runtime.quarantine_unrecorded(self.desktop, value, retired=True)
        runtime.cleanup(self.short, self.desktop.prefix, value)
        self.assertEqual((self.desktop.root / report['directory'] / path.name).read_bytes(), b'preserve')

    def test_reader_reports_only_bounded_evidence_and_recommends_a_viable_action(self):
        value = dict(phase='failed', processes=[{}], cleanupEvidence={'stage': 'resources',
                     'resourceReason': 'resource-replaced', 'errorType': 'ResourceFailure', 'path': '/private/name'},
                     bootQuarantine={'directory': '.boot-quarantine-' + '1' * 32, 'moved': ['private']})
        self.assertEqual(runtime.recovery_guidance(value, [True], False), 'recover')
        evidence = runtime.public_evidence(value)
        self.assertNotIn('private', json.dumps(evidence))
        self.assertEqual(evidence['bootQuarantine']['movedCount'], 1)
        self.assertEqual(evidence['cleanupEvidence']['resourceReason'], 'resource-replaced')
        value['cleanupEvidence']['stage'] = 'terminate'
        self.assertEqual(runtime.recovery_guidance(value, [True], False), 'inspect-cleanup')

    def test_readers_share_control_but_never_cross_a_writer(self):
        from concurrent.futures import ThreadPoolExecutor
        from threading import Barrier
        barrier = Barrier(2)
        def status(request):
            barrier.wait(timeout=2)
            return {'status': 'stopped'}
        with patch.object(self.desktop, 'status', side_effect=status), ThreadPoolExecutor(2) as pool:
            results = list(pool.map(lambda action: self.desktop.run(action, str(uuid.uuid4())), ['doctor', 'status']))
        self.assertEqual([r['action'] for r in results], ['doctor', 'status'])
        with (self.desktop.root / 'runtime-control.lock').open('r+b') as stream:
            runtime.fcntl.flock(stream, runtime.fcntl.LOCK_EX)
            self.assertEqual(self.run_action('doctor', 1)['reason'], 'control-busy')

    def test_only_present_links_count_towards_capacity_without_forgetting_replacement_witnesses(self):
        self.short.mkdir()
        value = dict(runtime=runtime.stamp(self.short), display=':20')
        for i in range(260):
            link = self.short / f'temp-{i}'
            link.symlink_to('target')
            runtime.capture(self.short, self.desktop.prefix, value, [])
            link.rename(self.root / f'saved-{i}')
        runtime.capture(self.short, self.desktop.prefix, value, [])
        (self.short / 'temp-0').symlink_to('other')
        with self.assertRaisesRegex(runtime.ResourceFailure, 'resource-replaced'):
            runtime.capture(self.short, self.desktop.prefix, value, [])

    def test_capacity_is_not_permission_to_adopt_sockets_or_delete_unrecorded_files(self):
        self.short.mkdir()
        value = dict(runtime=runtime.stamp(self.short), display=':20', token=str(uuid.uuid4()), phase='ready')
        session = self.desktop.root / 'sessions' / value['token']
        session.mkdir(parents=True)
        value.update(schema=1, root=runtime.stamp(self.desktop.root), uid=os.getuid(), session=runtime.stamp(session),
                     runtimeGone=True, processes=[])
        self.desktop.publish(value)
        path = self.short / 'wayland-omaroid'
        with socket.socket(socket.AF_UNIX) as original, socket.socket(socket.AF_UNIX) as other:
            original.bind(str(path))
            runtime.monitor_resources(self.desktop, value, [], 42)
            for i in range(257): (self.short / str(i)).touch()
            runtime.monitor_resources(self.desktop, value, [], 42)
            self.assertEqual(value['regularResources'], {})
            with self.assertRaisesRegex(runtime.ResourceFailure, 'runtime-entry-unrecorded'):
                runtime.cleanup(self.short, self.desktop.prefix, value)
            self.assertTrue((self.short / '0').exists())
            path.rename(self.root / 'original')
            other.bind(str(path))
            with self.assertRaisesRegex(runtime.ResourceFailure, 'resource-replaced'):
                runtime.monitor_resources(self.desktop, value, [], 42)
            with (self.short / '0').open('wb') as stream:
                stream.truncate(64 * 1024 * 1024 + 1)
            with self.assertRaisesRegex(runtime.ResourceFailure, 'resource-replaced'):
                runtime.monitor_resources(self.desktop, value, [], 42)
            x = self.desktop.prefix / 'tmp/.X11-unix/X20'
            x.parent.mkdir(parents=True)
            with socket.socket(socket.AF_UNIX) as foreign:
                foreign.bind(str(x))
                with self.assertRaisesRegex(runtime.ResourceFailure, 'x-peer-unowned'):
                    runtime.monitor_resources(self.desktop, value, [], 42)
        self.assertTrue(path.is_socket())

    def test_failed_start_and_stop_report_nonzero_with_json(self):
        self.desktop.path.write_text('{}')
        for action in ('start', 'stop'):
            result = self.run_action(action, 1)
            self.assertEqual(result['status'], 'failed')
            self.assertEqual(result['reason'], 'state-identity')

    def test_state_budget_is_specific_to_owned_sessions(self):
        data = dict(token=str(uuid.uuid4()), data='a' * 16385)
        (self.desktop.root / 'sessions' / data['token']).mkdir(parents=True)
        with self.assertRaises(ValueError): processes.atomic_json(self.root / 'marker', data)
        self.desktop.publish(data)
        with self.assertRaises(ValueError): processes.read_json(self.desktop.path)
        with self.assertRaises(ValueError): self.desktop.publish(dict(data, data='a' * runtime.SESSION_STATE_LIMIT))
        self.assertEqual(json.loads(self.desktop.path.read_bytes()), data)
