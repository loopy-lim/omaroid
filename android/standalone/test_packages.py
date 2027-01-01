import importlib.machinery
import importlib.util
import os
from pathlib import Path, PurePath
import shutil
import subprocess
import struct
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).with_name('guest')/'omaroid-packages'


def load():
    spec = importlib.util.spec_from_loader('omaroid_packages', importlib.machinery.SourceFileLoader('omaroid_packages', str(SCRIPT)))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def elf(machine, needed=(), runpath=None):
    """A minimal ELF64 executable header with a dynamic section for the given libraries."""
    names = list(needed)+([runpath] if runpath else [])
    strings = b''.join(name.encode()+b'\0' for name in names)
    dynamic_offset = 64+2*56
    entries = [(1, strings.index(name.encode())) for name in needed]
    if runpath:
        entries.append((29, strings.index(runpath.encode())))
    entries += [(5, dynamic_offset+16*(len(entries)+3)), (10, len(strings)), (0, 0)]
    dynamic = b''.join(struct.pack('<qQ', *entry) for entry in entries)
    total = dynamic_offset+len(dynamic)+len(strings)
    load = struct.pack('<IIQQQQQQ', 1, 0, 0, 0, 0, total, total, 4096)
    section = struct.pack('<IIQQQQQQ', 2, 6, dynamic_offset, dynamic_offset, dynamic_offset, len(dynamic), len(dynamic), 8)
    head = struct.pack('<4sBBBBB7xHHIQQQIHHHHHH', b'\x7fELF', 2, 1, 1, 0, 0, 2, machine, 1, 0, 64, 0, 0, 64, 56, 2, 64, 0, 0)
    return head+load+section+dynamic+strings


class PackageTests(unittest.TestCase):
    def setUp(self):
        self.module = load()
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root, ignore_errors=True)
        self.store = self.root/'store'
        (self.store/'current/root/usr').mkdir(parents=True)
        self.base = self.root/'base'
        for directory in ('usr/lib', 'usr/share/applications', 'etc'):
            (self.base/directory).mkdir(parents=True)
        self.view = self.base/'.omaroid-view.list'
        for name, value in (('STORE', self.store), ('ROOT', self.store/'root'), ('VIEW', self.view)):
            setter = patch.dict(self.module.__dict__, {name: value})
            setter.start()
            self.addCleanup(setter.stop)
        def system_path(*parts):
            # Absolute paths of the base system are redirected into a scratch tree.
            if isinstance(parts[0], PurePath):
                return parts[0]
            if parts and str(parts[0]).startswith('/'):
                return self.base.joinpath(str(parts[0]).lstrip('/'), *parts[1:])
            return Path(*parts)
        self.system_path = system_path
        setter = patch.dict(self.module.__dict__, {'Path': system_path})
        setter.start()
        self.addCleanup(setter.stop)

    def test_elf_reads_machine_needed_and_runpath(self):
        elf = self.module.elf
        machine, needed, runpath = elf('/bin/ls')
        self.assertEqual(machine, 62 if os.uname().machine == 'x86_64' else 183)
        self.assertIn('libc.so.6', needed)
        if Path('/usr/lib/libasan.so').is_file():
            self.assertEqual(elf('/usr/lib/libasan.so')[2], ['/usr/lib/../lib'])
        self.assertIsNone(elf(SCRIPT))
        self.assertIsNone(elf('/usr/bin'))
        self.assertEqual(elf('/proc/self/exe')[0], machine)

    def test_parse_accepts_supported_operations(self):
        parse = self.module.parse
        self.assertEqual(parse(['-S', '--needed', 'tmux', 'neovim']), ('-S', ['--needed'], ['tmux', 'neovim']))
        self.assertEqual(parse(['-Syu']), ('-Syu', [], []))
        self.assertEqual(parse(['-Rns', 'fd']), ('-Rns', [], ['fd']))
        self.assertEqual(parse(['-Ql', 'bash']), ('-Ql', [], ['bash']))
        self.assertEqual(parse(['-Ss', 'vim']), ('-Ss', [], ['vim']))
        self.assertEqual(parse(['-Si', 'gcc>=14']), ('-Si', [], ['gcc>=14']))
        self.assertIsNone(parse(['--help']))
        archive = self.root/'a.pkg.tar.zst'
        archive.write_bytes(b'x')
        home = self.base/'home'
        home.mkdir()
        archive.rename(home/'a.pkg.tar.zst')
        self.system_path.cwd = lambda: home
        self.system_path.home = lambda: home
        try:
            self.assertEqual(parse(['-U', 'a.pkg.tar.zst'])[2], [str(home/'a.pkg.tar.zst')])
            with self.assertRaises(SystemExit):
                parse(['-U', '/etc/a.pkg.tar.zst'])
        finally:
            del self.system_path.cwd, self.system_path.home
        for args in (['-S', '-y'], ['-Sw', 'x'], ['-Sy', '--needed'], ['-R', '--needed', 'x'], ['-Syu', 'bash'], ['-Q', '--needed'], ['-r', 'x'], []):
            with self.subTest(args=args), self.assertRaises(SystemExit):
                parse(args)

    def test_view_links_only_missing_paths_and_prunes_dangling(self):
        current = self.store/'root'
        for directory in ('usr/lib', 'usr/bin', 'etc', 'usr/share/nvim/runtime'):
            (current/directory).mkdir(parents=True)
        (current/'usr/share/nvim/runtime/help.txt').write_text('help')
        (current/'usr/lib/libnew.so.1').write_bytes(b'lib')
        (current/'usr/bin/nvim').write_bytes(b'#!/bin/sh')
        (current/'etc/newapp.conf').write_text('x')
        (current/'usr/lib/python3.14/site-packages/numpy').mkdir(parents=True)
        (self.base/'usr/lib/python3.14/site-packages').mkdir(parents=True)
        (self.base/'usr/lib/libnew.so.1').write_bytes(b'base')
        (current/'etc/ssl/private/key.pem').mkdir(parents=True)
        files = ['usr/', 'usr/share/', 'usr/share/nvim/', 'usr/share/nvim/runtime/', 'usr/share/nvim/runtime/help.txt',
                 'usr/lib/libnew.so.1', 'usr/bin/nvim', 'etc/newapp.conf', 'etc/ssl/private/key.pem',
                 'usr/lib/../etc/escape', 'usr/lib/python3.14/site-packages/numpy/', 'var/lib/data']
        self.module.view(files)
        self.assertEqual(os.readlink(self.base/'usr/share/nvim'), str(current/'usr/share/nvim'))
        self.assertTrue((self.base/'usr/share/nvim/runtime/help.txt').is_file())
        self.assertEqual((self.base/'usr/lib/libnew.so.1').read_bytes(), b'base')
        self.assertEqual(os.readlink(self.base/'etc/newapp.conf'), str(current/'etc/newapp.conf'))
        self.assertEqual(os.readlink(self.base/'usr/lib/python3.14/site-packages/numpy'), str(current/'usr/lib/python3.14/site-packages/numpy'))
        self.assertFalse((self.base/'usr/bin/nvim').exists())
        self.assertFalse((self.base/'etc/ssl/private').exists())
        self.assertFalse((self.base/'etc/escape').exists())
        self.assertEqual(set(self.view.read_text().split()),
                         {'etc/newapp.conf', 'usr/lib/python3.14/site-packages/numpy', 'usr/share/nvim'})
        shutil.rmtree(current/'usr/share/nvim')
        self.module.prune()
        self.assertFalse(os.path.lexists(self.base/'usr/share/nvim'))
        self.assertTrue((self.base/'etc/newapp.conf').is_symlink())
        self.assertNotIn('usr/share/nvim', self.view.read_text().split())

    def test_launch_wraps_x11_x86_and_chromium_binaries(self):
        current = self.store
        (current/'root/usr/lib/app').mkdir(parents=True)
        (current/'root/usr/bin').mkdir(parents=True)
        (current/'root/usr/lib/app/app').write_bytes(elf(183))
        (current/'root/usr/lib/app/chrome-sandbox').write_bytes(b'')
        (current/'root/usr/bin/app').symlink_to('../lib/app/app')
        for name, machine in (('old', 62), ('plain', 183), ('x11', 183)):
            (current/f'root/usr/bin/{name}').write_bytes(elf(machine, ('libX11.so.6', 'libc.so.6') if name == 'x11' else ()))
        (current/'root/usr/bin/script').write_text('#!/bin/sh\n')
        (current/'root/usr/bin/base').symlink_to('/bin/sh')
        self.module.launch()
        entries = {p.name: p.read_text() for p in (self.store/'launch').iterdir()}
        self.assertEqual(set(entries), {'app', 'old', 'x11'})
        self.assertIn('--no-sandbox --disable-dev-shm-usage --disable-gpu "$@"', entries['app'])
        self.assertIn(f'exec qemu-x86_64 {self.store}/root/usr/bin/old', entries['old'])
        self.assertIn(f'x11.sh {self.store}/root/usr/bin/x11', entries['x11'])
        self.assertEqual(oct(os.stat(self.store/'launch/app').st_mode & 0o777), '0o700')
        with patch.dict(os.environ, {'OMAROID_GPU': '1'}):
            self.module.launch()
        self.assertIn('--no-sandbox --disable-dev-shm-usage "$@"', (self.store/'launch/app').read_text())

    def test_soname_file(self):
        self.assertEqual(self.module.soname_file('libcrypto.so=3-64'), 'libcrypto.so.3')
        self.assertEqual(self.module.soname_file('libfoo.so=1-32'), 'libfoo.so.1')

    @unittest.skipUnless(Path('/tmp/sim/pacman.conf').is_file() and shutil.which('pacman'), 'requires the simulated store')
    def test_plan_assumes_base_libraries_and_moves_split_packages_together(self):
        def system_path(*parts):
            # Base libraries of the simulation.
            if parts and str(parts[0]) == '/usr/lib':
                return Path('/tmp/sim/usr/lib')
            return Path(*parts)
        with patch.dict(self.module.__dict__, {'Path': system_path}):
            cmd = ['pacman', '--config', '/tmp/sim/pacman.conf']
            touched, assume = self.module.plan(cmd, ['-S'], [], ['curl'], False)
            self.assertEqual([name for name, version in touched], ['openssl', 'curl'])
            self.assertEqual(assume, ['libcrypto.so=3-64', 'libssl.so=3-64'])
            touched, assume = self.module.plan(cmd, ['-S'], [], ['poppler'], False)
            self.assertEqual([name for name, version in touched], ['poppler', 'poppler-glib'])
            self.assertEqual(assume, [])
            with self.assertRaises(subprocess.CalledProcessError):
                self.module.plan(cmd, ['-S'], [], ['not-a-package'], False)

    def test_missing_libraries_accepts_available_and_reports_missing_libraries(self):
        root = self.store/'root'
        (root/'usr/lib').mkdir(parents=True)
        (root/'usr/lib/libpresent.so.1').write_bytes(b'')
        (self.base/'usr/lib/libbase.so.1').write_bytes(b'')
        tool = root/'usr/bin/tool'
        tool.parent.mkdir()
        tool.write_bytes(elf(183, ('libpresent.so.1', 'libbase.so.1', 'ld-linux-aarch64.so.1')))
        plugin = root/'usr/lib/tool/plugin.so'
        plugin.parent.mkdir()
        plugin.write_bytes(elf(183, ('libprivate.so.1',), runpath='$ORIGIN'))
        (plugin.parent/'libprivate.so.1').write_bytes(b'')
        self.assertEqual(self.module.missing_libraries([tool, plugin, root/'usr/lib', self.store]), {})
        broken = root/'usr/bin/broken'
        broken.write_bytes(elf(183, ('libmissing.so.1', 'libbase.so.1')))
        self.assertEqual(self.module.missing_libraries([tool, broken]), {'libmissing.so.1': broken})


if __name__ == '__main__':
    unittest.main()
