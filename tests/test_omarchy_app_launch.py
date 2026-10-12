"""The Android app transport must exec the actual command without shell reinterpretation."""
import json
import hashlib
import os
from pathlib import Path
import shlex
import subprocess
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
LAUNCH = ROOT / 'android/assets/omarchy-bridge/loopy-app-launch'
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
ORIGINAL_BROWSER = ROOT / 'build/omarchy-sources/omarchy/bin/omarchy-launch-browser'
BROWSER_TRANSPORT = '/usr/bin/python -B /usr/share/loopy/omarchy-bridge/browser_launch.py --'


class OmarchyAppLaunchTests(unittest.TestCase):
    def test_real_exec_preserves_argv_pid_and_exit_status(self):
        args = ['a b', '$(exit 99)', '; exit 99', '', '--flag', "a'b"]
        child = subprocess.Popen(['/bin/bash', str(LAUNCH), '--', sys.executable, '-c',
            'import json,os,sys; print(json.dumps([os.getpid(),sys.argv[1:]])); sys.exit(23)', *args],
            env=dict(os.environ, LOOPY_SESSION='public-app-launch-1'), stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, text=True)
        stdout, stderr = child.communicate(timeout=10)
        self.assertEqual(child.returncode, 23, stderr)
        self.assertEqual(json.loads(stdout), [child.pid, args])

    def test_invalid_session_or_options_do_not_start_a_command(self):
        for token, args in [('', ['--']), ('../old', ['--']), ('a' * 65, ['--']),
                            ('current', ['--scope']), ('current', [])]:
            with self.subTest(token=token, args=args):
                result = subprocess.run(['/bin/bash', str(LAUNCH), *args, sys.executable,
                    '-c', 'print("MUST_NOT_RUN")'], env=dict(os.environ, LOOPY_SESSION=token),
                    capture_output=True, text=True, timeout=10)
                self.assertEqual(result.returncode, 64, result.stderr)
                self.assertNotIn('MUST_NOT_RUN', result.stdout)

    def test_missing_command_is_an_actual_failure(self):
        result = subprocess.run(['/bin/bash', str(LAUNCH), '--', '/no-such-public-command'],
            env=dict(os.environ, LOOPY_SESSION='current'), capture_output=True, text=True, timeout=10)
        self.assertIn(result.returncode, (126, 127), result.stderr)


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class OriginalBrowserLaunchTests(unittest.TestCase):
    """A lingering systemd scope must not swallow the original browser command."""

    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-original-browser-')
        cls.base = Path(cls.temp.name)
        sources = {
            'android/content/Context.java': '''package android.content; public class Context {
 private final java.io.File f,a; public Context(java.io.File files,java.io.File assets){f=files;a=assets;}
 public java.io.File getFilesDir(){return f;}
 public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager(a);}}
''',
            'android/content/res/AssetManager.java': '''package android.content.res; public class AssetManager {
 private final java.io.File base;public AssetManager(java.io.File b){base=b;}
 public java.io.InputStream open(String name)throws java.io.IOException{return new java.io.FileInputStream(new java.io.File(base,name));}}
''',
            'dev/loopy/desktop/BrowserCallerCase.java': '''package dev.loopy.desktop;
import java.nio.file.*;import android.content.Context;
public class BrowserCallerCase {
 public static void main(String[] a)throws Exception {
  Path base=Path.of(a[0]),root=base.resolve("image"),source=root.resolve("usr/share/omarchy/bin/omarchy-launch-browser");
  byte[] original=Files.readAllBytes(source);
  try {
   java.util.Map<String,byte[]> files=OmarchyAppLaunchFiles.artifacts(new Context(base.toFile(),base.resolve("assets").toFile()),root);
   if(a.length>1)throw new AssertionError("invalid original browser caller accepted");
   Files.write(base.resolve("derived-browser"),files.get("launch-bin_omarchy-launch-browser"));
   Files.write(base.resolve("loopy-app-launch"),files.get("loopy-app-launch"));
   if(!java.util.Arrays.equals(original,Files.readAllBytes(source)))throw new AssertionError("original browser image modified");
  } catch(java.io.IOException expected) {
   if(a.length<2)throw expected;
   System.out.println(expected.getMessage());
  }
 }
}''',
        }
        java = []
        for name, body in sources.items():
            path = cls.base / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body)
            java.append(path)
        for name in ('OmarchySessionBridge', 'OmarchyAppLaunchFiles', 'OmarchyShellStartup', 'OmarchyFirstRun'):
            java.append(ROOT / f'android/src/dev/loopy/desktop/{name}.java')
        cls.classes = cls.base / 'classes'
        cls.classes.mkdir()
        compiled = subprocess.run([str(JDK / 'bin/javac'), '-d', str(cls.classes), *map(str, java)],
                                  capture_output=True, text=True, timeout=30)
        if compiled.returncode:
            cls.temp.cleanup()
            raise AssertionError(compiled.stdout + compiled.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def image(self, base, original=None):
        source = base / 'image/usr/share/omarchy/bin/omarchy-launch-browser'
        source.parent.mkdir(parents=True)
        source.write_bytes(ORIGINAL_BROWSER.read_bytes() if original is None else original)
        assets = base / 'assets/omarchy-bridge'
        assets.mkdir(parents=True)
        (assets / 'loopy-app-launch').write_bytes(LAUNCH.read_bytes())
        pinned = next(line for line in (ROOT / 'android/assets/omarchy-bridge/app-launch-sources.sha256')
                      .read_text().splitlines() if line.endswith('  bin/omarchy-launch-browser'))
        (assets / 'app-launch-sources.sha256').write_text(pinned + '\n')
        return source

    def derive(self, base, reject=False):
        command = [str(JDK / 'bin/java'), '-cp', str(self.classes),
                   'dev.loopy.desktop.BrowserCallerCase', str(base)]
        if reject:
            command.append('reject')
        run = subprocess.run(command, capture_output=True, text=True, timeout=10)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        return run

    def command(self, folder, name, body):
        path = folder / name
        path.write_text('#!/bin/bash\n' + body)
        path.chmod(0o700)
        return path

    def test_actual_derived_original_preserves_browser_handoff_private_flags_and_url(self):
        cases = [(family, private, handoff)
                 for family, private in [('chromium', '--incognito'), ('firefox', '--private-window'), ('edge', '--inprivate')]
                 for handoff in (False, True)]
        for family, private, handoff in cases:
            with self.subTest(family=family, handoff=handoff), tempfile.TemporaryDirectory(dir=self.base) as directory:
                base = Path(directory)
                self.image(base)
                self.derive(base)
                binary = base / 'commands'
                binary.mkdir()
                python = shlex.quote(sys.executable)
                self.command(binary, family, 'if [[ ${1:-} == --help ]]; then\n'
                    + ('  echo MOZ_LOG\n' if family == 'firefox' else '  echo help\n')
                    + '  exit 0\nfi\n' + python + ' -c '
                    + shlex.quote('import json,os,pathlib,sys; path=pathlib.Path(os.environ["BROWSER_ARGV"]); '
                                  'staged=path.with_suffix(".new"); staged.write_text(json.dumps(sys.argv[1:])); staged.replace(path)')
                    + ' "$@"\n')
                self.command(binary, 'omarchy-cmd-default-browser', 'echo fixture.desktop\n')
                self.command(binary, 'omarchy-cmd-browser-handoff', python + ' -c '
                    + shlex.quote('import json,os,sys; open(os.environ["HANDOFF_ARGV"],"w").write(json.dumps(sys.argv[1:]))')
                    + ' "$@"\nexit ' + ('0' if handoff else '1') + '\n')
                self.command(binary, 'systemd-run', 'echo UNAVAILABLE_SYSTEMD >&2; exit 88\n')
                self.command(binary, 'omarchy-hyprland-focus-app', 'printf "%s" "$1" > "$FOCUS_ARG"\n')
                apps = base / 'home/.local/share/applications'
                apps.mkdir(parents=True)
                (apps / 'fixture.desktop').write_text(f'[Desktop Entry]\nExec={binary / family} %U\n')
                derived = base / 'derived-browser'
                transport = base / 'loopy-app-launch'
                observed = base / 'startup-argv.json'
                observer = base / 'owned-startup-transport.py'
                observer.write_text('import json,os,pathlib,sys\n'
                    'assert sys.argv[1] == "--"\n'
                    'path=pathlib.Path(os.environ["STARTUP_ARGV"]); staged=path.with_suffix(".new")\n'
                    'staged.write_text(json.dumps(sys.argv[2:])); staged.replace(path)\n'
                    'os.execv(sys.argv[2],sys.argv[2:])\n')
                # Adapt only the guest path/interpreter to the macOS fixture filesystem.
                derived.write_text(derived.read_text().replace('/usr/share/loopy/omarchy-bridge/loopy-app-launch',
                                                             '/bin/bash ' + shlex.quote(str(transport)))
                    .replace(BROWSER_TRANSPORT, shlex.quote(sys.executable) + ' -B '
                             + shlex.quote(str(observer)) + ' --'))
                url = 'https://example.invalid/a?literal=$(exit 99)&value=a b'
                arguments = base / 'browser-argv.json'
                handed = base / 'handoff-argv.json'
                focus = base / 'focus-arg'
                env = dict(os.environ, HOME=str(base / 'home'), PATH=str(binary) + ':' + os.environ['PATH'],
                           LOOPY_SESSION='browser-caller-test', BROWSER_ARGV=str(arguments), FOCUS_ARG=str(focus),
                           HANDOFF_ARGV=str(handed), STARTUP_ARGV=str(observed),
                           HYPRLAND_INSTANCE_SIGNATURE='owned-fixture')
                launched = subprocess.run(['/bin/bash', str(derived), '--private', url], env=env,
                                          capture_output=True, text=True, timeout=10)
                self.assertEqual(launched.returncode, 0, launched.stderr)
                self.assertEqual(json.loads(handed.read_text()), [str(binary / family), private, url])
                if handoff:
                    self.assertFalse(arguments.exists(), 'Successful handoff also launches a duplicate browser')
                    self.assertFalse(observed.exists(), 'Successful handoff is incorrectly treated as a new owned launch')
                else:
                    end = time.monotonic() + 3
                    while time.monotonic() < end and (not arguments.is_file() or not observed.is_file()):
                        time.sleep(.02)
                    self.assertTrue(arguments.is_file(), 'Original browser remains behind unavailable systemd scope: ' + launched.stderr)
                    self.assertEqual(json.loads(arguments.read_text()), [private, url])
                    self.assertTrue(observed.is_file(), 'Fresh browser bypasses observed startup transport')
                    self.assertEqual(json.loads(observed.read_text()), [str(binary / family), private, url])
                self.assertEqual(focus.read_text(), f'^{family}.*$')

    def test_new_browser_transport_is_derived_without_rewriting_original(self):
        with tempfile.TemporaryDirectory(dir=self.base) as directory:
            base = Path(directory); original = self.image(base)
            before = original.read_bytes(); self.derive(base)
            self.assertIn(BROWSER_TRANSPORT, (base / 'derived-browser').read_text())
            self.assertEqual(original.read_bytes(), before)

    def test_original_caller_returns_and_focuses_while_new_browser_is_alive(self):
        with tempfile.TemporaryDirectory(dir=self.base) as directory:
            base = Path(directory); self.image(base); self.derive(base)
            binary = base / 'commands'; binary.mkdir()
            release = base / 'release-owned-browser'; marker = base / 'owned-browser.json'; focus = base / 'focus'
            code = ('import json,os,pathlib,sys,time; '
                    'marker=pathlib.Path(os.environ["BROWSER_MARKER"]); staged=marker.with_suffix(".new"); '
                    'staged.write_text(json.dumps([os.getpid(),sys.argv[1:]])); staged.replace(marker); '
                    'release=pathlib.Path(os.environ["BROWSER_RELEASE"]); end=time.monotonic()+15\n'
                    'while not release.exists() and time.monotonic()<end: time.sleep(.02)\n')
            browser = self.command(binary, 'chromium', 'if [[ ${1:-} == --help ]]; then echo help; exit 0; fi\n'
                                   + shlex.quote(sys.executable) + ' -c ' + shlex.quote(code) + ' "$@"\n')
            self.command(binary, 'omarchy-cmd-default-browser', 'echo fixture.desktop\n')
            self.command(binary, 'omarchy-cmd-browser-handoff', 'exit 1\n')
            self.command(binary, 'systemd-run', 'exit 88\n')
            self.command(binary, 'omarchy-hyprland-focus-app', 'printf "%s" "$1" > "$FOCUS_ARG"\n')
            apps = base / 'home/.local/share/applications'; apps.mkdir(parents=True)
            (apps / 'fixture.desktop').write_text(f'[Desktop Entry]\nExec={browser} %U\n')
            observer = base / 'owned-startup-transport.py'
            observer.write_text('import os,sys\nassert sys.argv[1] == "--"\nos.execv(sys.argv[2],sys.argv[2:])\n')
            derived = base / 'derived-browser'
            derived.write_text(derived.read_text().replace(BROWSER_TRANSPORT,
                shlex.quote(sys.executable) + ' -B ' + shlex.quote(str(observer)) + ' --'))
            url = 'https://example.invalid/?literal=$(exit 99)&value=a b'
            env = dict(os.environ, HOME=str(base / 'home'), PATH=str(binary) + ':' + os.environ['PATH'],
                       LOOPY_SESSION='public-focus-regression', HYPRLAND_INSTANCE_SIGNATURE='public-signature',
                       BROWSER_MARKER=str(marker), BROWSER_RELEASE=str(release), FOCUS_ARG=str(focus))
            caller = subprocess.Popen(['/bin/bash', str(derived), '--private', url], env=env,
                                      stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
            try:
                end = time.monotonic() + 2
                while time.monotonic() < end and (not marker.exists() or caller.poll() is None or not focus.exists()):
                    time.sleep(.02)
                self.assertTrue(marker.exists(), 'Owned long-lived browser never started')
                pid, arguments = json.loads(marker.read_text())
                os.kill(pid, 0)
                self.assertIsNotNone(caller.poll(), 'Original caller still waits for the browser to exit')
                self.assertEqual(caller.returncode, 0)
                self.assertTrue(focus.exists(), 'URL focus is delayed until browser exit')
                self.assertEqual(focus.read_text(), '^chromium.*$')
                self.assertEqual(arguments, ['--incognito', url])
                try:
                    caller.communicate(timeout=.5)
                except subprocess.TimeoutExpired:
                    self.fail('Background browser still holds caller output pipes open')
                os.kill(pid, 0)
                self.assertFalse(release.exists())
            finally:
                release.touch()
                try:
                    caller.communicate(timeout=5)
                except subprocess.TimeoutExpired:
                    caller.kill(); caller.communicate(timeout=3)
                end = time.monotonic() + 3
                if marker.exists():
                    pid = json.loads(marker.read_text())[0]
                    while time.monotonic() < end:
                        try: os.kill(pid, 0)
                        except ProcessLookupError: break
                        time.sleep(.02)

    def test_changed_original_browser_preimage_is_rejected(self):
        with tempfile.TemporaryDirectory(dir=self.base) as directory:
            base = Path(directory)
            self.image(base, ORIGINAL_BROWSER.read_bytes() + b'\n# changed\n')
            self.assertIn('preimage differs', self.derive(base, reject=True).stdout)

    def test_missing_scope_stanza_cannot_silently_derive_the_wrong_transport(self):
        with tempfile.TemporaryDirectory(dir=self.base) as directory:
            base = Path(directory)
            changed = ORIGINAL_BROWSER.read_bytes().replace(b'systemd-run --user', b'other-run --user')
            self.image(base, changed)
            (base / 'assets/omarchy-bridge/app-launch-sources.sha256').write_text(
                hashlib.sha256(changed).hexdigest() + '  bin/omarchy-launch-browser\n')
            self.assertIn('browser scope transport', self.derive(base, reject=True).stdout)
