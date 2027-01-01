"""Native PRoot temporary storage stays separate from the guest's short socket path."""
import hashlib
import os
from pathlib import Path
import sys
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'termux'))
import omarchy_commands as commands


class ProotTempTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        folder = Path(self.temporary.name)
        self.home, self.prefix, self.root, self.host = [folder / name for name in ('home', 'prefix', 'root', 'host')]
        for path in (self.home, self.prefix, self.root, self.host): path.mkdir(mode=0o700)

    def test_native_environment_overrides_absent_empty_and_foreign_proot_tmp(self):
        for injected in (None, '', '/foreign/unwritable/tmp', '/run/user/1000'):
            with self.subTest(injected=injected):
                external = {'KEEP_PUBLIC_FIXTURE': 'unchanged'}
                if injected is not None: external['PROOT_TMP_DIR'] = injected
                with mock.patch.dict(os.environ, external, clear=True):
                    before = dict(os.environ)
                    result = commands.environment(self.home, self.prefix, self.host)
                    self.assertEqual(result.get('PROOT_TMP_DIR'), str(self.prefix / 'tmp'))
                    self.assertEqual(result['TMPDIR'], str(self.prefix / 'tmp'))
                    self.assertEqual(dict(os.environ), before)
                    self.assertEqual(result['KEEP_PUBLIC_FIXTURE'], 'unchanged')

    def test_idle_graphics_uses_the_verified_pair_and_leaves_stock_config_untouched(self):
        runtime = SimpleNamespace(env={}, prefix=self.prefix, root=self.root, host=self.host,
                                  short=self.home / 'short')
        runtime.short.mkdir(mode=0o700)
        folder = self.root / 'graphics-y900'
        folder.mkdir(mode=0o700)
        lua = (Path(__file__).resolve().parents[1] / 'native/omarchy/y900/hyprland.lua').read_bytes()
        self.assertEqual(hashlib.sha256(lua).hexdigest(), commands.Y900_FILES['hyprland.lua'])
        self.assertLess(lua.index(b'dofile("/home/omarchy/.config/hypr/hyprland.lua")'), lua.index(b'vfr = true'))
        pins = {}
        for name in commands.Y900_FILES:
            data = lua if name == 'hyprland.lua' else name.encode()
            (folder / name).write_bytes(data)
            (folder / name).chmod(0o700 if name == 'Hyprland' else 0o600)
            pins[name] = hashlib.sha256(data).hexdigest()
        value = dict(display=':20', token='test', graphicsProfile='y900-idle')
        with mock.patch.dict(commands.Y900_FILES, pins):
            args = commands.commands(runtime, value)[2][0]
            self.assertIn(f'{folder}:/run/omaroid-y900', args)
            self.assertEqual(args[-2:], ['--config', '/run/omaroid-y900/hyprland.lua'])
            self.assertTrue(any(s.startswith('LD_LIBRARY_PATH=/run/omaroid-y900:') for s in args))
            wrapper = runtime.short / 'omaroid-hyprland'
            self.assertIn('exec /run/omaroid-y900/Hyprland --watchdog-fd 3', wrapper.read_text())
            extra = folder / 'extra.so'
            extra.touch()
            with self.assertRaisesRegex(ValueError, 'graphics-y900-integrity'):
                commands.commands(runtime, value)
            extra.unlink()
            library = next(folder.glob('libaquamarine*'))
            library.rename(extra)
            extra.rename(self.home / 'lib')
            library.symlink_to(self.home / 'lib')
            with self.assertRaisesRegex(ValueError, 'graphics-y900-integrity'):
                commands.commands(runtime, value)
            args = commands.commands(runtime, dict(value, graphicsProfile='stock'))[2][0]
            self.assertNotIn('/run/omaroid-y900', ' '.join(args))
            self.assertEqual(args[-1], '/home/omarchy/.config/hypr/hyprland.lua')
            self.assertEqual(wrapper.read_text(), commands.HYPRLAND_WRAPPER)

    def test_no_named_watchdog_and_webapp_url_is_one_argument(self):
        commands.prepare_apps(self.root, self.home)
        folder = self.root / 'bin'
        fake = folder / 'chromium'
        fake.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
        fake.chmod(0o700)
        env = dict(os.environ, PATH=str(folder) + ':' + os.environ['PATH'])
        url = 'https://example.org/abc?foo=1&test=two words'
        result = subprocess.run(['omaroid-launch-webapp', url], env=env, capture_output=True, text=True, check=True)
        self.assertEqual(result.stdout.splitlines(), ['--ozone-platform=wayland', '--ozone-platform-hint=wayland',
                                                     '--disable-dev-shm-usage', '--app=' + url])
        self.assertEqual(subprocess.run(['omaroid-launch-webapp', '--bad'], env=env, capture_output=True).returncode, 2)
        self.assertIn('Exec=omaroid-launch-webapp https://', (folder / 'applications/Notion.desktop').read_text())
        for name in commands.APP_COMMANDS:
            subprocess.run(['/bin/sh', '-n', folder / name], check=True)
        subprocess.run(['/bin/bash', '-c', commands.WATCHDOG + 'echo ok >&3; exec 3>&-; wait'],
                       env=dict(env, XDG_RUNTIME_DIR=str(self.host)), check=True, timeout=3)
        self.assertEqual(list(self.host.iterdir()), [])

    def test_editor_honors_existing_guest_profile_without_sourcing_it(self):
        profile = self.root / 'electron.sh'
        code = self.root / 'code'
        code.write_text('#!/bin/sh\necho "${ELECTRON_DISABLE_SANDBOX-unset}"\n')
        code.chmod(0o700)
        script = commands.APP_COMMANDS['omaroid-vscode'].replace('/etc/profile.d/electron.sh', str(profile))
        def launch(**env):
            return subprocess.check_output(['/bin/sh', '-c', script.replace('/usr/local/bin/code', str(code))],
                                           env=env, text=True).strip()
        self.assertEqual(launch(), 'unset')
        profile.write_text('exit 42\nexport ELECTRON_DISABLE_SANDBOX=1\n')
        self.assertEqual(launch(), '1')
        self.assertEqual(launch(ELECTRON_DISABLE_SANDBOX='0'), '0')

    def test_generated_native_proot_keeps_corrected_path_while_guest_uses_short_bind(self):
        with mock.patch.dict(os.environ, {'PROOT_TMP_DIR': '/foreign/unwritable/tmp'}, clear=True):
            env = commands.environment(self.home, self.prefix, self.host)
        runtime = SimpleNamespace(env=env, prefix=self.prefix, root=self.root, host=self.host,
                                  short=self.home / 'short')
        runtime.short.mkdir(mode=0o700)
        result = commands.commands(runtime, {'display': ':11', 'token': 'public-session'})
        wrapper = runtime.short / 'omaroid-hyprland'
        self.assertEqual(wrapper.read_text(), commands.HYPRLAND_WRAPPER)
        self.assertEqual(wrapper.stat().st_mode & 0o777, 0o700)
        self.assertIn('/run/user/1000/omaroid-hyprland', result[2][0])
        args, native = result[2]
        guest = dict(args[index + 1].split('=', 1) for index, value in enumerate(args) if value == '-e')
        self.assertEqual(native.get('PROOT_TMP_DIR'), str(self.prefix / 'tmp'))
        self.assertEqual(native['TMPDIR'], str(self.prefix / 'tmp'))
        self.assertEqual(guest['TMPDIR'], '/run/omaroid-tmp')
        self.assertEqual(guest['TMUX_TMPDIR'], guest['TMPDIR'])
        self.assertIn(f'{runtime.short}/app-tmp:/run/omaroid-tmp', args)
        self.assertIn('/run/omaroid-bin', guest['PATH'].split(':'))
        self.assertEqual(guest['XDG_RUNTIME_DIR'], '/run/user/1000')
        # proot-distro reconstructs the environment passed to native PRoot from -e.
        self.assertEqual(guest.get('PROOT_TMP_DIR'), str(self.prefix / 'tmp'))
        self.assertEqual(args.count('PROOT_TMP_DIR=' + str(self.prefix / 'tmp')), 1)
        self.assertEqual(args[args.index('PROOT_TMP_DIR=' + str(self.prefix / 'tmp')) - 1], '-e')
        self.assertIn(str(runtime.short) + ':/run/user/1000', args)
        self.assertEqual(env['PROOT_TMP_DIR'], str(self.prefix / 'tmp'))


if __name__ == '__main__': unittest.main()
