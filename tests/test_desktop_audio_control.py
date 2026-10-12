"""Explicit audio resume belongs to one private current-session file channel."""
import importlib.util
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
PYTHON = ROOT / 'android/assets/omarchy-bridge/audio_control.py'
JAVA = ROOT / 'android/src/dev/loopy/desktop/DesktopAudioControl.java'
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
TOKEN = 'current-owned-session'


def fixture(base):
    directory = base / 'audio'
    directory.mkdir(mode=0o700)
    session = directory / 'session'
    session.write_text(TOKEN + '\n')
    session.chmod(0o600)
    return directory


class PythonAudioControlTests(unittest.TestCase):
    def load(self):
        self.assertTrue(PYTHON.is_file(), 'No explicit Linux audio resume publisher')
        spec = importlib.util.spec_from_file_location('owned_audio_control', PYTHON)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module

    def test_current_session_publishes_exact_private_request_without_changing_session(self):
        module = self.load()
        with tempfile.TemporaryDirectory() as temporary:
            directory = fixture(Path(temporary).resolve())
            module.resume(directory, TOKEN)
            request = directory / 'resume-request'
            self.assertEqual(request.read_bytes(), (TOKEN + '\n').encode('ascii'))
            self.assertEqual(stat.S_IMODE(request.stat().st_mode), 0o600)
            self.assertEqual(request.stat().st_uid, os.geteuid())
            self.assertEqual((directory / 'session').read_text(), TOKEN + '\n')
            module.resume(directory, TOKEN)
            self.assertEqual(request.read_text(), TOKEN + '\n')
            self.assertEqual(sorted(path.name for path in directory.iterdir()), ['resume-request', 'session'])

    def test_stale_tokens_and_redirected_or_public_channels_do_not_write_outside(self):
        module = self.load()
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary).resolve()
            directory = fixture(base)
            outside = base / 'keep'
            outside.write_text(TOKEN + '\n')
            outside.chmod(0o600)
            for token in ('old-session', '', TOKEN + '\n', 'x' * 65):
                with self.subTest(token=token), self.assertRaises(ValueError):
                    module.resume(directory, token)
            linked = base / 'linked'
            linked.symlink_to(directory)
            with self.assertRaises((ValueError, OSError)):
                module.resume(linked, TOKEN)
            directory.chmod(0o755)
            with self.assertRaises(ValueError):
                module.resume(directory, TOKEN)
            directory.chmod(0o700)
            session = directory / 'session'
            session.unlink()
            session.symlink_to(outside)
            with self.assertRaises((ValueError, OSError)):
                module.resume(directory, TOKEN)
            session.unlink()
            session.write_text(TOKEN + '\n')
            session.chmod(0o600)
            request = directory / 'resume-request'
            request.symlink_to(outside)
            with self.assertRaises((ValueError, OSError)):
                module.resume(directory, TOKEN)
            self.assertTrue(request.is_symlink())
            self.assertEqual(outside.read_text(), TOKEN + '\n')
            self.assertFalse(any(path.name.endswith('.new') for path in directory.iterdir()))

    def test_main_rejects_unscoped_paths_and_non_resume_options(self):
        self.load()
        with tempfile.TemporaryDirectory() as temporary:
            directory = fixture(Path(temporary).resolve())
            for arguments, path in [(['--resume'], str(directory)),
                                    (['--other'], '/run/loopy/o12345678/audio'),
                                    (['--resume', 'extra'], '/run/loopy/o12345678/audio')]:
                run = subprocess.run([sys.executable, '-B', str(PYTHON), *arguments],
                    env=dict(os.environ, LOOPY_AUDIO_DIR=path, LOOPY_SESSION=TOKEN),
                    capture_output=True, text=True, timeout=10)
                self.assertNotEqual(run.returncode, 0)
                self.assertNotIn(TOKEN, run.stdout + run.stderr)
            self.assertEqual(sorted(path.name for path in directory.iterdir()), ['session'])


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class JavaAudioControlTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not JAVA.is_file():
            raise AssertionError('No bounded Android audio resume consumer')
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-audio-control-java-')
        cls.base = Path(cls.temp.name).resolve()
        harness = cls.base / 'AudioControlCase.java'
        harness.write_text('''package dev.loopy.desktop;
import java.nio.file.*;
public class AudioControlCase {
 public static void main(String[] args) {
  Path directory=Path.of(args[1]);
  if(args[0].equals("consume")) System.out.println(DesktopAudioControl.consume(directory,args[2]));
  else DesktopAudioControl.publish(directory,args[2]);
 }
}''')
        compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(cls.base), str(JAVA), str(harness)],
                                  capture_output=True, text=True, timeout=20)
        if compiled.returncode:
            cls.temp.cleanup()
            raise AssertionError(compiled.stdout + compiled.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def call(self, action, directory, value):
        run = subprocess.run([str(JDK / 'bin/java'), '-cp', str(self.base),
                              'dev.loopy.desktop.AudioControlCase', action, str(directory), value],
                             capture_output=True, text=True, timeout=10)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        return run.stdout.strip()

    def request(self, directory, text=TOKEN + '\n'):
        path = directory / 'resume-request'
        path.write_text(text)
        path.chmod(0o600)
        return path

    def test_current_request_consumes_once_and_preserves_session(self):
        with tempfile.TemporaryDirectory(dir=self.base) as temporary:
            directory = fixture(Path(temporary))
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            request = self.request(directory)
            self.assertEqual(self.call('consume', directory, TOKEN), 'true')
            self.assertFalse(request.exists())
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            self.assertEqual((directory / 'session').read_text(), TOKEN + '\n')

    def test_maximum_token_round_trips_between_real_python_publisher_and_java_consumer(self):
        spec = importlib.util.spec_from_file_location('owned_audio_control_maximum', PYTHON)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory(dir=self.base) as temporary:
            directory = fixture(Path(temporary))
            token = 'a' * 64
            (directory / 'session').write_text(token + '\n')
            module.resume(directory, token)
            self.assertEqual((directory / 'resume-request').stat().st_size, 65)
            self.assertEqual(self.call('consume', directory, token), 'true')

    def test_stale_malformed_public_and_linked_requests_are_preserved_and_rejected(self):
        with tempfile.TemporaryDirectory(dir=self.base) as temporary:
            base = Path(temporary)
            directory = fixture(base)
            for text in ('old-session\n', TOKEN, TOKEN + '\nextra', 'x' * 66):
                request = self.request(directory, text)
                self.assertEqual(self.call('consume', directory, TOKEN), 'false')
                self.assertEqual(request.read_text(), text)
            request = self.request(directory)
            request.chmod(0o644)
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            request.chmod(0o600)
            directory.chmod(0o755)
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            directory.chmod(0o700)
            session = directory / 'session'
            session.write_text('old-session\n')
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            session.write_text(TOKEN + '\n')
            linked = base / 'linked'
            linked.symlink_to(directory)
            self.assertEqual(self.call('consume', linked, TOKEN), 'false')
            outside = base / 'keep'
            outside.write_text(TOKEN + '\n')
            outside.chmod(0o600)
            request.unlink()
            request.symlink_to(outside)
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            self.assertTrue(request.is_symlink())
            self.assertEqual(outside.read_text(), TOKEN + '\n')
            request.unlink()
            self.request(directory)
            session.unlink()
            session.symlink_to(outside)
            self.assertEqual(self.call('consume', directory, TOKEN), 'false')
            self.assertTrue((directory / 'resume-request').exists())
            self.assertEqual(outside.read_text(), TOKEN + '\n')

    def test_status_is_bounded_private_json_and_never_follows_links(self):
        with tempfile.TemporaryDirectory(dir=self.base) as temporary:
            base = Path(temporary)
            directory = fixture(base)
            status_file = directory / 'android-state.json'
            for state in ('ready', 'unavailable', 'closed'):
                self.call('publish', directory, state)
                self.assertEqual(json.loads(status_file.read_text()), {'state': state})
                self.assertLessEqual(status_file.stat().st_size, 64)
                self.assertEqual(stat.S_IMODE(status_file.stat().st_mode), 0o600)
            self.call('publish', directory, 'raw failure data')
            self.assertEqual(json.loads(status_file.read_text()), {'state': 'closed'})
            outside = base / 'keep'
            outside.write_text('KEEP')
            outside.chmod(0o600)
            status_file.unlink()
            status_file.symlink_to(outside)
            self.call('publish', directory, 'ready')
            self.assertTrue(status_file.is_symlink())
            linked = base / 'linked'
            linked.symlink_to(directory)
            self.call('publish', linked, 'ready')
            self.assertEqual(outside.read_text(), 'KEEP')
            self.assertFalse(any(path.name.endswith('.new') for path in directory.iterdir()))
