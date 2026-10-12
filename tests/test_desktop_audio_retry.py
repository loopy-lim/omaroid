"""Behavioral retry RED through real launcher/player, supervisor and owned children.

The host fixtures replace Android native audio and guest spawn only. They do
not consume resume requests or implement recovery. ROOT alone runs this suite.
No microphone data, real sound output, network or existing desktop is used.
"""
import importlib.util
from contextlib import contextmanager
import json
import os
from pathlib import Path
import shlex
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'android/assets/omarchy-bridge'
JAVA = ROOT / 'android/src/dev/loopy/desktop'
FIXTURES = ROOT / 'tests/java/audio-retry-fixtures'
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
TOKEN = 'owned-audio-retry-current'


def load(name):
    path = ASSETS / (name + '.py')
    spec = importlib.util.spec_from_file_location('audio_retry_' + name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def private_json(path, value):
    temporary = path.with_name('.fixture-' + path.name + '.new')
    with temporary.open('x') as target:
        json.dump(value, target)
    temporary.chmod(0o600)
    temporary.replace(path)


def wait_until(predicate, timeout=3):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(.01)
    return False


def program_fixture(scope, directory, ready=True):
    """Only fixed owned executable names, public files and bounded child lifetime."""
    programs = {}
    for name in ('pipewire', 'wireplumber', 'pipewire-pulse', 'pactl'):
        path = scope / name
        implementation = scope / (name + '.py')
        implementation.write_text('import os,pathlib,sys,time\n'
            'base=pathlib.Path(os.environ["OWNED_AUDIO_TEST_SCOPE"])\n'
            'name=pathlib.Path(__file__).stem\n'
            'assert os.environ["HOME"]=="PRESERVED_AUDIO_HOME"\n'
            'assert os.environ["XDG_CONFIG_HOME"].endswith("/audio/config")\n'
            'if name=="pactl":\n'
            ' if sys.argv[1:]==["get-default-sink"] and (base/"sink-enabled").exists():\n'
            '  print("loopy_android_sink");raise SystemExit(0)\n'
            ' raise SystemExit(1)\n'
            'with (base/(name+".starts")).open("a") as log:log.write(str(os.getpid())+"\\n")\n'
            'time.sleep(15)\n')
        path.write_text('#!/bin/sh\nexec ' + shlex.quote(sys.executable) + ' '
                        + shlex.quote(str(implementation)) + ' "$@"\n')
        path.chmod(0o700)
        programs[name] = str(path)
    if ready:
        (scope / 'sink-enabled').write_text('ready\n')
    desktop = scope / 'desktop.sh'
    desktop.write_text('#!/bin/sh\n'
        'test "$XDG_CONFIG_HOME" = PRESERVED_AUDIO_CONFIG || exit 33\n'
        'printf "%s\\n" "$$" > "$1/desktop.pid"\n'
        'printf "%s\\n" ready > "$1/desktop.ready"\n'
        'i=0\nwhile [ ! -f "$1/desktop.release" ] && [ "$i" -lt 600 ]; do\n'
        ' sleep 0.02\n i=$((i+1))\ndone\n'
        'test -f "$1/desktop.release" || exit 34\nexit 7\n')
    desktop.chmod(0o700)
    supervisor = scope / 'supervisor.py'
    supervisor.write_text('import importlib.util,os,pathlib,signal,sys\n'
        'source=pathlib.Path(' + repr(str(ASSETS / 'audio_services.py')) + ')\n'
        'spec=importlib.util.spec_from_file_location("actual_owned_audio_retry",source)\n'
        'module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)\n'
        'scope=pathlib.Path(sys.argv[1]);audio=scope/"o12345678/audio"\n'
        'signal.signal(signal.SIGTERM,lambda *_:sys.exit(143))\n'
        'programs={name:str(scope/name) for name in module.PROGRAMS}\n'
        'sys.exit(module.serve(["/bin/sh",str(scope/"desktop.sh"),str(scope)],audio,dict(os.environ),programs,readiness_seconds=.3))\n')
    return programs, desktop


def service_fixture(scope, native_ready=False, sink_ready=True):
    directory = scope / 'audio'
    directory.mkdir(mode=0o700)
    (directory / 'config').mkdir(mode=0o700)
    (directory / 'session').write_text(TOKEN + '\n')
    (directory / 'session').chmod(0o600)
    os.mkfifo(directory / 'audio.pcm', 0o600)
    private_json(directory / 'android-state.json', dict(schema=1, session=TOKEN, generation=1,
                 state='ready' if native_ready else 'unavailable'))
    if native_ready:
        private_json(directory / 'service-command.json',
                     dict(schema=1, session=TOKEN, generation=1, action='START'))
    programs, desktop = program_fixture(scope, directory, sink_ready)
    environment = dict(os.environ, OWNED_AUDIO_TEST_SCOPE=str(scope), LOOPY_SESSION=TOKEN,
                       HOME='PRESERVED_AUDIO_HOME', XDG_CONFIG_HOME='PRESERVED_AUDIO_CONFIG')
    return directory, programs, ['/bin/sh', str(desktop), str(scope)], environment


def child_pids(scope):
    return {name: [int(line) for line in (scope / (name + '.starts')).read_text().splitlines()]
            if (scope / (name + '.starts')).exists() else []
            for name in ('pipewire', 'wireplumber', 'pipewire-pulse')}


def ready_state(directory):
    try:
        return json.loads((directory / 'state.json').read_text()).get('ready') is True
    except (OSError, ValueError):
        return False


class ServiceRetryTests(unittest.TestCase):
    @contextmanager
    def running(self, scope, native_ready=False, sink_ready=True):
        module = load('audio_services')
        directory, programs, command, environment = service_fixture(scope, native_ready, sink_ready)
        result, failures = [], []

        def original_supervisor():
            try:
                result.append(module.serve(command, directory, environment, programs, readiness_seconds=.3))
            except BaseException as failure:
                failures.append(failure)

        owner = threading.Thread(target=original_supervisor, name='actual-audio-supervisor')
        owner.start()
        try:
            self.assertTrue(wait_until(lambda: (scope / 'desktop.ready').exists()),
                            'Original desktop did not start while audio was unavailable')
            yield directory, owner, result, failures
        finally:
            # The thread and all children retire before TemporaryDirectory can remove this scope.
            self.finish(scope, owner, result, failures)

    def finish(self, scope, owner, result, failures):
        # release only this fixture child, then let the real supervisor reap its children.
        (scope / 'desktop.release').write_text('release\n')
        owner.join(4)
        self.assertFalse(owner.is_alive(), 'Owned supervisor did not retire')
        self.assertEqual(failures, [], 'The real supervisor crashed')
        self.assertEqual(result, [7], 'Audio retry changed the original desktop exit code')
        for values in child_pids(scope).values():
            for pid in values:
                with self.assertRaises(ProcessLookupError):
                    os.kill(pid, 0)

    def command(self, directory, action, generation=1, token=TOKEN):
        private_json(directory / 'service-command.json',
                     dict(schema=1, session=token, generation=generation, action=action))

    def test_initial_native_unavailable_does_not_start_services_or_claim_ready(self):
        with tempfile.TemporaryDirectory(prefix='loopy-audio-retry-initial-') as temporary:
            scope = Path(temporary)
            with self.running(scope) as (directory, owner, result, failures):
                time.sleep(.15)
                self.assertEqual(child_pids(scope), {name: [] for name in child_pids(scope)},
                                 'Services started before a live native output and explicit START')
                self.assertFalse(ready_state(directory), 'No native output was advertised as ready')

    def test_explicit_start_recovers_failed_services_without_replacing_desktop(self):
        with tempfile.TemporaryDirectory(prefix='loopy-audio-retry-services-') as temporary:
            scope = Path(temporary)
            with self.running(scope, native_ready=True, sink_ready=False) as (directory, owner, result, failures):
                original = int((scope / 'desktop.pid').read_text())
                fifo = (directory / 'audio.pcm').stat()
                first = child_pids(scope)
                time.sleep(.1)
                self.assertFalse(ready_state(directory))
                (scope / 'sink-enabled').write_text('ready\n')
                private_json(directory / 'android-state.json',
                             dict(schema=1, session=TOKEN, generation=2, state='ready'))
                self.command(directory, 'START', generation=2)
                recovered = wait_until(lambda: ready_state(directory), timeout=1)
                self.assertTrue(recovered, 'A live supervisor ignored explicit service recovery')
                self.assertEqual(int((scope / 'desktop.pid').read_text()), original)
                os.kill(original, 0)
                after = (directory / 'audio.pcm').stat()
                self.assertEqual((after.st_dev, after.st_ino), (fifo.st_dev, fifo.st_ino))
                for name, previous in first.items():
                    self.assertEqual(len(child_pids(scope)[name]), len(previous) + 1)
                    for pid in previous:
                        with self.assertRaises(ProcessLookupError):
                            os.kill(pid, 0)
                self.command(directory, 'START', generation=2)
                time.sleep(.15)
                self.assertEqual({name: len(values) for name, values in child_pids(scope).items()},
                                 {name: len(values) + 1 for name, values in first.items()},
                                 'Duplicate generation started another set of owned services')

    def test_native_failure_clears_ready_and_quiesce_ack_precedes_recovery(self):
        with tempfile.TemporaryDirectory(prefix='loopy-audio-retry-native-') as temporary:
            scope = Path(temporary)
            with self.running(scope, native_ready=True) as (directory, owner, result, failures):
                self.assertTrue(ready_state(directory))
                private_json(directory / 'android-state.json',
                             dict(schema=1, session=TOKEN, generation=1, state='unavailable'))
                self.assertTrue(wait_until(lambda: json.loads((directory / 'state.json').read_text())['running'] is False))
                self.assertFalse(ready_state(directory), 'Dead native output retained ready=true')
                self.command(directory, 'QUIESCE', generation=2)
                def stopped():
                    try:
                        value = json.loads((directory / 'service-state.json').read_text())
                        return value == dict(schema=1, session=TOKEN, generation=2, state='STOPPED')
                    except (OSError, ValueError):
                        return False
                self.assertTrue(wait_until(stopped, timeout=1), 'No owned-child reap acknowledgment')
                for values in child_pids(scope).values():
                    for pid in values:
                        with self.assertRaises(ProcessLookupError):
                            os.kill(pid, 0)


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class LauncherRetryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compilation = tempfile.TemporaryDirectory(prefix='loopy-audio-retry-java-')
        cls.classes = Path(cls.compilation.name)
        sources = sorted(FIXTURES.rglob('*.java')) + [ROOT / 'tests/java/AudioRetryLaunchCase.java']
        sources += [JAVA / name for name in ('OmarchyDesktopLaunch.java', 'DesktopAudioPlayer.java',
                    'DesktopAudioFiles.java', 'DesktopAudioControl.java', 'PcmFrames.java',
                    'PlaybackFocus.java', 'RuntimeResult.java')]
        # A future real session manager is compiled, never substituted by a test recovery class.
        sources += [path for path in sorted(JAVA.glob('DesktopAudio*.java')) if path not in sources]
        compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(cls.classes), *map(str, sources)],
                                  capture_output=True, text=True, timeout=25)
        if compiled.returncode != 0:
            cls.compilation.cleanup()
            raise AssertionError('Fixture compilation must pass before behavioral RED:\n' + compiled.stdout + compiled.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.compilation.cleanup()

    def trial(self, scenario):
        with tempfile.TemporaryDirectory(prefix='loopy-audio-retry-launch-') as temporary:
            scope = Path(temporary)
            program_fixture(scope, scope / 'o12345678/audio')
            child = subprocess.Popen([str(JDK / 'bin/java'), '-Daudio.retry.python=' + sys.executable,
                                      '-cp', str(self.classes), 'dev.loopy.desktop.AudioRetryLaunchCase',
                                      scenario, str(scope)], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            try:
                self.assertTrue(wait_until(lambda: (scope / 'fixture.ready').exists(), timeout=4),
                                'Production launcher/player failed before the requested recovery')
                before = json.loads((scope / 'fixture.ready').read_text())
                directory = scope / before['audio']
                if scenario == 'stale-owner':
                    (scope / 'driver-requested').write_text('request\n')
                    self.assertTrue(wait_until(lambda: (scope / 'owner-changed').exists()))
                load('audio_control').resume(directory, TOKEN)
                (scope / 'driver-requested').write_text('request\n')
                (scope / 'driver-published').write_text('request\n')
                if scenario == 'duplicate-recovery':
                    if wait_until(lambda: (scope / 'native-second-pending').exists(), timeout=1):
                        for _ in range(3):
                            load('audio_control').resume(directory, TOKEN)
                        (scope / 'native-second-release').write_text('release\n')
                stdout, stderr = child.communicate(timeout=8)
                self.assertEqual(child.returncode, 0, 'Actual launcher/player fixture failed: ' + stderr.decode(errors='replace'))
                self.assertEqual(stdout, b'')
                self.assertEqual(stderr, b'')
                result = json.loads((scope / 'result.json').read_text())
                if scenario in ('failed-first', 'duplicate-recovery'):
                    observed = scope / 'before-close-state.json'
                    result['services_ready'] = False
                    if observed.exists():
                        state = json.loads(observed.read_bytes())
                        result['services_ready'] = state.get('ready') is True and state.get('running') is True
                self.assertEqual((directory / 'session').read_bytes(), (TOKEN + '\n').encode('ascii'))
                self.assertTrue(stat.S_ISFIFO((directory / 'audio.pcm').stat().st_mode))
                self.assertFalse((directory / 'microphone-request.json').exists(), 'Output retry manufactured microphone consent')
                for values in child_pids(scope).values():
                    for pid in values:
                        with self.assertRaises(ProcessLookupError):
                            os.kill(pid, 0)
                return before, result
            finally:
                (scope / 'native-second-release').write_text('release\n')
                (scope / 'desktop.release').write_text('release\n')
                if child.poll() is None:
                    try:
                        child.communicate(timeout=4)
                    except subprocess.TimeoutExpired:
                        child.terminate()
                        try:
                            child.communicate(timeout=3)
                        except subprocess.TimeoutExpired:
                            child.kill(); child.communicate(timeout=3)

    def kept_desktop_and_mic_denial(self, result):
        self.assertTrue(result['same_desktop'], 'Retry replaced the real owned desktop PID/birth')
        self.assertTrue(result['same_fifo'], 'Retry unlinked or replaced the retained PCM FIFO')
        self.assertEqual(result['desktop_starts'], 1)
        self.assertEqual(result['desktop_exit'], 7)
        self.assertTrue(result['finished'])
        self.assertFalse(result['launch_failed'])
        self.assertEqual(result['native_after_exit'], 0)
        self.assertLessEqual(result['maximum_active'], 1, 'Two native output workers overlapped')
        self.assertLessEqual(result['mic_bindings'], 1, 'Output retry rebound the microphone')
        self.assertEqual(result['permission_checks'], 0)
        self.assertEqual(result['microphone_creations'], 0)

    def test_real_first_native_failure_then_resume_recovers_in_same_hypr_child(self):
        before, result = self.trial('failed-first')
        self.kept_desktop_and_mic_denial(result)
        self.assertEqual(before['attempts'], 1, 'Output retried without an explicit request')
        self.assertTrue(result['supervisor_present'], 'First native failure bypassed the audio supervisor')
        self.assertEqual(result['attempts'], 2, 'No living session consumer retried failed native initialization')
        self.assertEqual(result['active'], 1, 'Explicit resume did not leave a live output')
        self.assertTrue(result['services_ready'], 'Native recovery did not restart the real Linux sound services')
        self.assertFalse(result['request_retained'], 'The single session consumer never claimed resume')

    def test_repeated_requests_during_recovery_do_not_create_parallel_output(self):
        before, result = self.trial('duplicate-recovery')
        self.kept_desktop_and_mic_denial(result)
        self.assertEqual(before['attempts'], 1)
        self.assertEqual(result['attempts'], 2, 'Pending resume was dropped or spawned another native generation')
        self.assertEqual(result['active'], 1)
        self.assertTrue(result['services_ready'], 'Merged recovery never reached live native and Linux output')

    def test_live_player_is_not_the_request_file_consumer(self):
        _, result = self.trial('player-only')
        self.assertTrue(result['request_retained'], 'Standalone player stole the session manager request')
        self.assertEqual(result['attempts'], 1, 'Focus resume recreated a healthy output')
        self.assertEqual(result['abandon_before_close'], 0, 'Player handled a file request without the session owner')

    def test_changed_active_session_cannot_consume_old_runtime_resume(self):
        before, result = self.trial('stale-owner')
        self.kept_desktop_and_mic_denial(result)
        self.assertEqual(before['attempts'], 1)
        self.assertEqual(result['attempts'], 1)
        self.assertTrue(result['request_retained'], 'Old player consumed a request after the active token changed')


if __name__ == '__main__':
    unittest.main()
