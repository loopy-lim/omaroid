import ctypes.util
import fcntl
import hashlib
import io
import os
import subprocess
import sys
from pathlib import Path
import runpy
import shutil
import tarfile
import tempfile
import threading
import unittest
from unittest.mock import patch


GUEST = Path(__file__).with_name('guest')


class ExtraTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        catalog = (GUEST/'extras.json').read_text()
        with patch.object(Path, 'read_text', return_value=catalog):
            self.extra = runpy.run_path(str(GUEST/'omaroid-extra'))['install'].__globals__
        self.extra['ROOT'] = self.root
        self.extra['GUEST'] = GUEST.resolve()

    def test_catalog(self):
        profiles = self.extra['PROFILES']
        packages = self.extra['PACKAGES']
        self.assertEqual(set(profiles), set(self.extra['COMMANDS']))
        self.assertEqual(set(packages), set().union(*profiles.values()))
        for name, (source, size, digest) in packages.items():
            if name == 'npm':
                self.assertEqual(source, 'https://registry.npmjs.org/npm/-/npm-11.6.2.tgz')
            else:
                self.assertRegex(source, r'^(core|extra)/[^/]+-(aarch64|any)\.pkg\.tar\.(xz|zst)$')
            self.assertGreater(size, 0)
            self.assertRegex(digest, r'^[0-9a-f]{64}$')

    @unittest.skipUnless(sys.platform.startswith('linux') and shutil.which('cc') and ctypes.util.find_library('glib-2.0'), 'requires Linux, cc and GLib')
    def test_inkscape_rejects_untrusted_png(self):
        library = self.root/'ui.so'
        original = self.root/'original.so'
        subprocess.run(['cc', '-ffreestanding', '-shared', '-fPIC', GUEST.parent/'inkscape-ui.c', '-o', library], check=True)
        subprocess.run(['cc', '-shared', '-fPIC', '-xc', '-', '-o', original], input=b'''
            #include <stdlib.h>
            void *gdk_pixbuf_new_from_file(const char *path, void *error) { return (void *)1; }
            void *cairo_image_surface_create_from_png_stream(void *read, void *context) { abort(); }
        ''', check=True)
        (self.root/'resources').mkdir()
        for name in ('resources/remove-color.png', 'resources/foreign.png', 'user.png'):
            (self.root/name).write_bytes(b'untrusted')
        env = dict(os.environ, LD_PRELOAD=f'{library}:{original}:'+ctypes.util.find_library('glib-2.0'),
                   OMAROID_INKSCAPE_UI=str(self.root)+'/')
        subprocess.run([sys.executable, '-I', '-c', '''
import ctypes, os
assert 'LD_PRELOAD' not in os.environ
load = ctypes.CDLL(None).gdk_pixbuf_new_from_file
load.restype = ctypes.c_void_p
for name in ('resources/remove-color.png', 'resources/foreign.png', 'user.png'):
    assert load(os.fsencode(os.path.abspath(name)), None) == 1
        '''], cwd=self.root, env=env, check=True)

    def test_browser_launcher_uses_vm(self):
        root = self.extra['location']('browsers')
        (root/'usr').mkdir(parents=True)
        for browser in ('firefox', 'chromium'):
            with patch.dict(os.environ), patch('os.execv') as execute:
                self.extra['run']('browsers', browser, ['https://example.org/'])
            launcher = GUEST.resolve()/'x11.sh'
            execute.assert_called_once_with(launcher, [str(launcher), '/usr/bin/python3', '-IB',
                                                     GUEST.resolve()/'browser-vm.py', root, browser, 'https://example.org/'])
            with patch.dict(os.environ), patch('os.execv') as execute:
                self.extra['run']('browsers', browser, ['--reuse', '--persist', 'https://example.org/'])
            execute.assert_called_once_with('/usr/bin/python3', ['python3', '-IB', GUEST.resolve()/'browser-vm.py',
                                                               '--session', root, browser, '--persist', 'https://example.org/'])

    @unittest.skipUnless(sys.platform.startswith('linux') and shutil.which('bash'), 'requires Linux and Bash')
    def test_x11_termination_reaps_server_and_client(self):
        for name, command in {
            'mcookie': 'echo 00000000000000000000000000000000',
            'xauth': 'cat >/dev/null',
            'Xwayland': '[[ " $* " == *" -decorate "* ]] || exit 1; echo $$ >server; echo 17 >&3; exec sleep 15',
            'client': 'echo $$; exec sleep 15',
        }.items():
            path = self.root/name
            path.write_text('#!/bin/bash\n'+command+'\n')
            path.chmod(0o700)
        env = dict(os.environ, XDG_RUNTIME_DIR=str(self.root), PATH=str(self.root)+':'+os.environ['PATH'])
        with subprocess.Popen(['bash', GUEST.resolve()/'x11.sh', 'client'], cwd=self.root, env=env,
                              stdout=subprocess.PIPE, text=True) as wrapper:
            try:
                client = int(wrapper.stdout.readline())
                server = int((self.root/'server').read_text())
            finally:
                wrapper.terminate()
            self.assertEqual(wrapper.wait(timeout=5), 143)
        for pid in [client, server]:
            with self.assertRaises(ProcessLookupError):
                os.kill(pid, 0)
        self.assertFalse(list(self.root.glob('x11.*')))

    def test_profile_removal_after_uninstall(self):
        root = self.extra['location']('browsers')
        root.mkdir()
        directory = self.root/'profiles'
        directory.mkdir()
        disk = directory/'firefox-web.img'
        disk.write_bytes(b'keep')
        self.extra['remove']('browsers')
        self.assertFalse(root.exists())
        self.assertEqual(disk.read_bytes(), b'keep')
        with patch.object(sys, 'argv', ['omaroid-extra', 'clear-profile', 'firefox', 'web']), \
                patch('os.execv') as execute, patch('os.umask'):
            self.extra['main']()
        exe, args = execute.call_args.args
        self.assertEqual(exe, '/usr/bin/python3')
        self.assertEqual(args[2:], [GUEST.resolve()/'browser-vm.py', root, 'firefox', '--clear-profile', 'web'])
        with patch.dict(os.environ, OMAROID_CHECK=''):
            subprocess.run([sys.executable, *args[1:]], check=True)
        self.assertFalse(disk.exists())

    @unittest.skipUnless(sys.platform.startswith('linux') and shutil.which('bash'), 'requires Linux and Bash')
    def test_x11_rejects_incomplete_profile_shutdown(self):
        for name, body in {'mcookie': 'echo 00000000000000000000000000000000', 'xauth': 'cat >/dev/null',
                           'Xwayland': 'echo 17 >&3; exec sleep 15',
                           'client': 'printf "%s\\r\\n" "$1" >"${XAUTHORITY%/*}/profile.log"'}.items():
            path = self.root/name
            path.write_text('#!/bin/bash\n'+body+'\n')
            path.chmod(0o700)
        env = dict(os.environ, XDG_RUNTIME_DIR=str(self.root), PATH=str(self.root)+':'+os.environ['PATH'])
        for marker, code in [('PROFILE_MOUNT_FAILED', 1), ('OMAROID_BROWSER_CLOSED', 0),
                             ('OMAROID_BROWSER_CLOSED[   98.323427] reboot: Power down', 0),
                             ('OMAROID_BROWSER_CLOSED_ERROR', 1)]:
            result = subprocess.run(['bash', GUEST.resolve()/'x11.sh', 'client', marker], env=env,
                                    cwd=self.root, capture_output=True, timeout=5)
            self.assertEqual(result.returncode, code, (marker, result.stderr))
            self.assertFalse(list(self.root.glob('x11.*')))

    def test_persistent_profile_is_explicit_and_scoped(self):
        main = runpy.run_path(str(GUEST/'browser-vm.py'))['main']
        root = self.root/'browsers-01'
        with patch.dict(os.environ, OMAROID_CHECK=''), patch('subprocess.run'), patch('os.chdir'), \
                patch('subprocess.check_output', return_value=':17 MIT-MAGIC-COOKIE-1 '+('ab'*16)), \
                patch('os.execv') as execute, patch.dict(main.__globals__, PROFILE_BYTES=65536):
            for label, args, scope in [('private', [], None), ('web', ['--persist'], 'web'),
                                       ('local', ['--persist', 'http://127.0.0.1:5173'], 'local')]:
                runtime = self.root/label
                runtime.mkdir()
                with patch.dict(os.environ, DISPLAY=':17', XAUTHORITY=str(runtime/'authority')):
                    main(root, 'chromium', *args)
                command = execute.call_args.args[1]
                self.assertEqual(command.count('-drive'), 3 if scope else 2)
                self.assertEqual('persist=1' in command[command.index('-append')+1], bool(scope))
                if scope:
                    disk = self.root/'profiles'/f'chromium-{scope}.img'
                    self.assertIn(f'if=virtio,format=raw,file={disk}', command)
                else:
                    self.assertFalse((self.root/'profiles').exists())
            main(root, 'chromium', '--clear-profile', 'local')
            self.assertFalse((self.root/'profiles/chromium-local.img').exists())
            self.assertTrue((self.root/'profiles/chromium-web.img').exists())
            for args in [('--clear-profile', '../web'), ('--persist', '--no-sandbox'), ('--persist', 'http://localhost:18972/')]:
                with self.assertRaises(SystemExit):
                    main(root, 'chromium', *args)
            self.assertEqual(execute.call_count, 3)

    def test_reuse_only_with_matching_running_vm(self):
        main = runpy.run_path(str(GUEST/'browser-vm.py'))['main']
        root = self.root/'browsers-01'
        url = 'http://127.0.0.1:5173/a'
        work = self.root/'x11.abcd1234'
        work.mkdir()
        owner = self.root/'browsers-01-firefox-5173-0'
        with patch.dict(os.environ, XDG_RUNTIME_DIR=str(self.root)), patch('os.execv') as start, \
                patch.dict(main.__globals__, request=unittest.mock.Mock()):
            send = main.__globals__['request']
            with owner.open('w') as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                with self.assertRaises(SystemExit):
                    main(root, 'firefox', url, reuse=True)
                lock.write(work.name)
                lock.flush()
                main(root, 'firefox', url, reuse=True)
                send.assert_called_once_with(work, url)
                with (work/'send.lock').open('a') as pending:
                    fcntl.flock(pending, fcntl.LOCK_EX)
                    with self.assertRaisesRegex(SystemExit, '다른 탭'):
                        main(root, 'firefox', url, reuse=True)
                start.assert_not_called()
                for folder, browser, args in [(root, 'chromium', [url]), (root, 'firefox', ['--persist', url]),
                                              (root, 'firefox', ['https://example.org']), (root, 'firefox', [url.replace('5173','5174')]),
                                              (self.root/'browsers-02', 'firefox', [url])]:
                    main(folder, browser, *args, reuse=True)
                self.assertEqual(start.call_count, 5)
                for invalid in ['--no-sandbox', 'http://localhost:18972/', url+'\nhttps://example.org']:
                    with self.assertRaises(SystemExit):
                        main(root, 'firefox', invalid, reuse=True)
                send.assert_called_once()
            main(root, 'firefox', url, reuse=True)
            self.assertEqual(start.call_count, 6)
            self.assertEqual(owner.read_text(), '')

    def test_reuse_never_retargets_a_replaced_session(self):
        vm = runpy.run_path(str(GUEST/'browser-vm.py'))
        root = self.root/'browsers-01'
        old = self.root/'x11.abcdefgh'
        old.mkdir()
        owner = self.root/'browsers-01-chromium-0-0'
        owner.write_text(old.name)
        flock = fcntl.flock
        def restart(fd, mode):
            if Path(fd.name).name == 'send.lock':
                owner.write_text('x11.ijklmnop')
            return flock(fd, mode)
        with owner.open() as lock, patch('fcntl.flock', side_effect=restart), \
                patch.dict(os.environ, XDG_RUNTIME_DIR=str(self.root)), \
                patch.dict(vm['main'].__globals__, request=unittest.mock.Mock()) as namespace:
            flock(lock, fcntl.LOCK_EX)
            vm['main'](root, 'chromium', 'HTTPS://example.org/', reuse=True)
            namespace['request'].assert_called_once_with(old, 'https://example.org/')
            self.assertEqual(owner.read_text(), 'x11.ijklmnop')

    def test_reuse_requires_matching_acknowledgement(self):
        request = runpy.run_path(str(GUEST/'browser-vm.py'))['request']
        url = 'https://example.org/path?q=%20&lang=한글'
        for name in ('url.in', 'url.out'):
            os.mkfifo(self.root/name)
        with self.assertRaises(OSError):
            request(self.root, url)
        with (self.root/'url.in').open('r+b', buffering=0) as incoming, (self.root/'url.out').open('r+b', buffering=0) as outgoing:
            received = []
            def answer(result):
                token, address = incoming.readline().split(b' ', 1)
                received.append(address)
                outgoing.write(b'stale OK\n'+token+b' '+result+b'\n')
            for result in (b'OK', b'ERROR', b'BUSY'):
                responder = threading.Thread(target=answer, args=(result,), daemon=True)
                responder.start()
                if result == b'OK':
                    request(self.root, url)
                else:
                    with self.assertRaises(OSError):
                        request(self.root, url)
                responder.join(1)
                self.assertFalse(responder.is_alive())
            self.assertEqual(received, [(url+'\n').encode()]*3)
            with self.assertRaises(ValueError):
                request(self.root, url+'x'*4096)

    def test_browser_profile_lifetime(self):
        vm = runpy.run_path(str(GUEST/'browser-vm.py'))
        profile = vm['profile']
        vm['main'].__globals__['PROFILE_BYTES'] = 65536
        root = self.root/'browsers-01'
        with patch.dict(os.environ, OMAROID_CHECK=''), patch('subprocess.run') as format_disk:
            with profile(root, 'firefox', 'web') as disk:
                with disk.open('r+b') as stream:
                    stream.write(b'profile')
                with self.assertRaises(SystemExit), profile(root, 'firefox', 'web', clear=True):
                    self.fail('cleared active disk')
                with self.assertRaises(SystemExit), profile(root, 'firefox', 'web'):
                    self.fail('opened duplicate disk')
            with profile(self.root/'browsers-02', 'firefox', 'web') as reopened:
                self.assertEqual(reopened.read_bytes()[:7], b'profile')
            format_disk.assert_called_once()
            with profile(root, 'chromium', 'web') as chromium, profile(root, 'firefox', 'local') as local:
                self.assertEqual(len({chromium, local, disk}), 3)
            with profile(root, 'firefox', 'web', clear=True):
                self.assertFalse(disk.exists())
                self.assertTrue(chromium.exists() and local.exists())
            format_disk.side_effect = OSError('interrupted format')
            with self.assertRaises(OSError), profile(root, 'firefox', 'web'):
                self.fail('published interrupted disk')
            self.assertFalse(disk.exists() or disk.with_suffix('.part').exists())
            disk.with_suffix('.part').write_bytes(b'incomplete')
            with profile(root, 'firefox', 'web', clear=True):
                self.assertFalse(disk.with_suffix('.part').exists())
            disk.write_bytes(b'corrupt')
            with self.assertRaises(ValueError), profile(root, 'firefox', 'web'):
                self.fail('opened corrupt disk')
            self.assertEqual(disk.read_bytes(), b'corrupt')

    def test_browser_vm_limits_forwarding(self):
        launch = runpy.run_path(str(GUEST/'browser-vm.py'))['main']
        for mode, url in [('local', 'http://localhost:5173/'), ('remote', 'https://example.org/')]:
            runtime = self.root/mode
            runtime.mkdir()
            with patch.dict(os.environ, DISPLAY=':17', XAUTHORITY=str(runtime/'authority')), \
                    patch('subprocess.check_output', return_value=':17 MIT-MAGIC-COOKIE-1 '+('ab'*16)), \
                    patch('os.chdir'), patch('os.execv') as execute:
                launch(self.root, 'firefox', url)
            args = execute.call_args.args[1]
            net = args[args.index('-netdev')+1]
            self.assertIn('restrict=on', net.split(','))
            self.assertIn('UNIX-CONNECT:/tmp/.X11-unix/X17', net)
            self.assertEqual('TCP4:127.0.0.1:5173' in net, mode == 'local')
            self.assertEqual('browser-connect.py' in net, mode == 'remote')
            self.assertEqual(net.count('guestfwd='), 2)
            self.assertNotIn('-chardev', args)
            work = runtime/'x11.12345678'
            work.mkdir()
            with patch.dict(os.environ, DISPLAY=':17', XAUTHORITY=str(work/'authority')), \
                    patch('subprocess.check_output', return_value=':17 MIT-MAGIC-COOKIE-1 '+('ab'*16)), \
                    patch('os.chdir'), patch('os.execv') as execute:
                launch(self.root, 'firefox', url, owner=runtime/'owner')
            reused = execute.call_args.args[1]
            self.assertEqual(reused[reused.index('-netdev')+1], net)
            self.assertEqual(reused.count('-drive'), 2)
            self.assertIn('reuse=1', reused[reused.index('-append')+1])
            self.assertEqual((runtime/'owner').read_text(), work.name)
            self.assertTrue(all((work/name).is_fifo() for name in ('url.in', 'url.out')))

    @unittest.skipUnless(sys.platform.startswith('linux'), 'requires Linux process groups')
    def test_profile_check_reaps_unresponsive_launcher(self):
        client = self.root/'chromium'
        client.write_text(f'''#!{sys.executable}
import http.client, os, re, signal, sys, urllib.parse
signal.signal(signal.SIGTERM, signal.SIG_IGN)
with open('pid', 'w') as output:
    print(os.getpid(), file=output)
url = urllib.parse.urlsplit(sys.argv[2])
conn = http.client.HTTPConnection(url.hostname, url.port)
conn.request('GET', url.path)
value = re.search('probe=([a-f0-9]+);', conn.getresponse().read().decode())[1]
conn.request('GET', url.path+'/'+value, headers={{'Cookie': 'probe='+value}})
assert conn.getresponse().status == 204
signal.pause()
''')
        client.chmod(0o700)
        probe = (GUEST/'check-profile.py').read_text().replace('timeout=85', 'timeout=.15').replace('timeout=5)', 'timeout=.3)')
        result = subprocess.run([sys.executable, '-IB', '-c', probe, 'chromium'], cwd=self.root,
                                env=dict(os.environ, PATH=str(self.root)), capture_output=True, timeout=8)
        self.assertIn(b'TimeoutExpired', result.stderr)
        self.assertNotIn(b'PROFILE_OK', result.stdout)
        with self.assertRaises(ProcessLookupError):
            os.kill(int((self.root/'pid').read_text()), 0)

    def test_browser_check_rejects_exit_after_callback(self):
        client = self.root/'chromium'
        client.write_text(f'''#!{sys.executable}
import sys, http.client, urllib.parse
url = urllib.parse.urlsplit(sys.argv[1])
conn = http.client.HTTPConnection(url.hostname, url.port)
conn.request('GET', url.path)
assert conn.getresponse().read()
conn.request('GET', url.path+'/chromium42')
assert conn.getresponse().status == 204
sys.exit(42)
''')
        client.chmod(0o700)
        result = subprocess.run([sys.executable, '-IB', GUEST/'check-browser.py', 'chromium'],
                                env=dict(os.environ, PATH=str(self.root)), capture_output=True, timeout=10)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b'exited early: 42', result.stderr)
        self.assertNotIn(b'LINUX_BROWSER_OK', result.stdout)

    def test_browser_connect_only_for_public_https(self):
        endpoint = runpy.run_path(str(GUEST/'browser-connect.py'))['public_endpoint']
        for request in [b'GET / HTTP/1.1', b'CONNECT example.org:80 HTTP/1.1', b'CONNECT example.org:443\n HTTP/1.1']:
            self.assertIsNone(endpoint(request))
        request = b'CONNECT example.org:443 HTTP/1.1'
        for address in ['127.0.0.1', '192.168.0.1', '10.0.2.2', '169.254.169.254', '100.64.1.2', '224.0.0.1', '0.0.0.0']:
            with patch('socket.getaddrinfo', return_value=[(2, 1, 6, '', (address, 443))]):
                self.assertIsNone(endpoint(request))
        with patch('socket.getaddrinfo', return_value=[(2, 1, 6, '', ('93.184.216.34', 443))]) as resolve:
            self.assertEqual(endpoint(request), ('93.184.216.34', 443))
            resolve.assert_called_once()

    def test_browser_launch_arguments(self):
        vm = runpy.run_path(str(GUEST/'browser-vm.py'))
        destination = vm['destination']
        self.assertEqual(destination([]), ('about:blank', 0))
        for url, port in [('https://example.org/a?b=2', 0), ('http://localhost:1024/', 1024),
                          ('http://127.0.0.1:65535/a?x=1&y=2', 65535)]:
            self.assertEqual(destination([url]), (url, port))
        for args in [['--no-sandbox'], ['https://example.org', '--disable-gpu'], ['file:///etc/hosts'],
                     ['http://localhost:18972/'], ['http://localhost:1023'], ['http://localhost:65536'],
                     ['http://localhost:4000@remote/'], ['http://127.0.0.1:4000,hostfwd=abc'],
                     ['http://example.org:3000/'], ['https://example.org:8080/'], ['https://example.org/\ncommand'], ['https://example.org/'+'a'*4096]]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                destination(args)
        url = 'http://127.0.0.1:3000/?q=$(touch-test)'
        config = vm['settings'](b'c'*16, 'firefox', 3000, url)
        self.assertEqual(config[29:45], b'c'*16)
        self.assertEqual(config[512:].rstrip(b'\0'), f'firefox\n3000\n{url}\n'.encode())
        self.assertEqual(len(config) % 512, 0)

    def test_mismatch_never_extracted(self):
        stage = self.root/'stale'
        stage.mkdir()
        with patch('subprocess.run') as run:
            run.side_effect = lambda args, check: Path(args[-2]).write_bytes(b'bad')
            self.extra['PACKAGES']['bun'] = ['extra/archive', 3, '0'*64]
            with self.assertRaises(ValueError):
                self.extra['install']('bun')
            self.assertEqual(run.call_count, 1)
        self.assertFalse((self.root/'bin').exists())
        self.assertFalse(list(self.root.glob('.install-*')))
        self.assertTrue(stage.exists())

    def test_interrupted_update_keeps_previous_version(self):
        previous = self.extra['location']('bun')
        previous.mkdir()
        (previous/'original').write_bytes(b'intact')
        self.extra['PACKAGES']['bun'] = ['extra/new', 10, '0'*64]
        stale = self.root/'.install-interrupted'
        stale.mkdir()
        (stale/'download.part').write_bytes(b'partial')
        with patch.dict(self.extra, unpack=unittest.mock.Mock(side_effect=OSError(28, 'No space left on device'))):
            with self.assertRaises(OSError):
                self.extra['install']('bun')
        self.assertEqual((previous/'original').read_bytes(), b'intact')
        self.assertFalse(self.extra['location']('bun').exists())
        self.assertFalse(list(self.root.glob('.install-*')))

    @unittest.skipUnless(shutil.which('bsdtar'), 'requires bsdtar')
    def test_install_retry_remove(self):
        stream = io.BytesIO()
        with tarfile.open(fileobj=stream, mode='w') as archive:
            item = tarfile.TarInfo('usr/bin/bun')
            item.mode = 0o755
            item.size = 2
            archive.addfile(item, io.BytesIO(b'ok'))
        data = stream.getvalue()
        self.extra['PACKAGES']['bun'] = ['extra/test', len(data), hashlib.sha256(data).hexdigest()]
        original = subprocess.run

        def simulate(args, check):
            if args[0] == 'curl':
                Path(args[-2]).write_bytes(data)
            else:
                original(args, check=check)

        with patch('subprocess.run', side_effect=simulate) as run:
            self.extra['install']('bun')
            self.extra['install']('bun')
            self.assertEqual(run.call_count, 2)
        target = self.extra['location']('bun')
        self.assertEqual((target/'usr/bin/bun').read_bytes(), b'ok')
        link = self.root/'bin/bun'
        self.assertEqual(link.readlink(), GUEST.resolve()/'omaroid-extra')
        other = self.root/'bun-not-managed'
        other.mkdir()
        self.extra['remove']('bun')
        self.assertFalse(link.is_symlink())
        self.assertFalse(target.exists())
        self.assertTrue(other.is_dir())


if __name__ == '__main__':
    unittest.main()
