import contextlib
import hashlib
import os
from pathlib import Path
import re
import socket
import stat
import subprocess
import time


PACKAGE = 'org.omaroid.surface'
ROOT = Path(__file__).resolve().parent


def android(*args):
    return subprocess.check_output(['/system/bin/cmd', *args], text=True, timeout=6).splitlines()


def installed_uid():
    user = str(os.getuid() // 100000)
    rows = android('package', 'list', 'packages', '--user', user, '-U', PACKAGE)
    pattern = re.compile(r'package:' + re.escape(PACKAGE) + r' uid:([0-9]+)')
    matches = [int(m[1]) for row in rows if (m := pattern.fullmatch(row))]
    if len(matches) != 1 or matches[0] // 100000 != int(user) or matches[0] % 100000 < 10000 or matches[0] == os.getuid():
        raise PermissionError('Install the matching Surface APK for this Android user first')
    paths = android('package', 'path', '--user', user, PACKAGE)
    if len(paths) != 1 or not paths[0].startswith('package:/data/app/') or not paths[0].endswith('/base.apk'):
        raise PermissionError('Unexpected Surface package path')
    expected = (ROOT / 'host.sha256').read_text().strip()
    with open(paths[0].removeprefix('package:'), 'rb') as f:
        if not stat.S_ISREG(os.fstat(f.fileno()).st_mode) or hashlib.file_digest(f, 'sha256').hexdigest() != expected:
            raise PermissionError('Installed Surface APK does not match this bundle')
    return matches[0]


def bridge(uid, instance):
    local, remote = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
    env = dict(os.environ, CLASSPATH=str(ROOT/'probe.jar'))
    for key in ('LD_PRELOAD', 'LD_LIBRARY_PATH'):
        env.pop(key, None)
    with local, remote:
        fd = remote.fileno()
        command = ['/system/bin/app_process', '/system/bin', 'org.omaroid.surface.BridgeClient', str(uid), str(instance), str(fd)]
        try:
            status = subprocess.run(command, pass_fds=(fd,), env=env, timeout=4).returncode
        except subprocess.TimeoutExpired as exc:
            raise ConnectionRefusedError('Surface Binder request timed out') from exc
        if status:
            raise ConnectionRefusedError('Surface not listening' if status == 2 else 'Android Binder handoff failed')
        remote.close()
        local.settimeout(1)
        message, descriptors, flags, _ = socket.recv_fds(local, 1, 1)
        if message != b'\x01' or len(descriptors) != 1 or flags & (socket.MSG_CTRUNC | socket.MSG_TRUNC):
            for received in descriptors:
                os.close(received)
            raise RuntimeError('invalid Binder descriptor')
        try:
            return socket.socket(fileno=descriptors[0])
        except OSError:
            os.close(descriptors[0])
            raise


def open_desktop():
    uid = installed_uid()
    command = ['/data/data/com.termux/files/usr/bin/am', 'start', '--user', str(uid//100000), '-n', PACKAGE+'/.MainActivity']
    try:
        start = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=6)
        opened = not start.returncode and 'Error:' not in start.stdout and 'Exception' not in start.stdout
    except (FileNotFoundError, subprocess.TimeoutExpired):
        opened = False
    if not opened:
        print('Open Omaroid Surface Lab now. Waiting for the verified app.', flush=True)
    return uid


def wait_for_host(connect, uid, instance, seconds=15):
    deadline = time.monotonic() + seconds
    while True:
        try:
            return connect(uid, instance, None)
        except (FileNotFoundError, ConnectionRefusedError):
            if time.monotonic() >= deadline:
                raise TimeoutError('Open the matching Surface app and keep it in the foreground')
            time.sleep(.2)


@contextlib.contextmanager
def clip(prefix, trial, movie):
    if movie is not None:
        movie = movie.resolve(strict=True)
        if not movie.is_file() or movie.suffix.lower() != '.mp4':
            raise ValueError('expected a trusted local .mp4 file')
    command = [str(prefix/'bin/python3'), '-I', '-B', str(ROOT/'player08.py'), '--trial' if trial else str(movie)]
    with subprocess.Popen(command, stdout=subprocess.PIPE, text=True) as proc:
        try:
            import select
            if not select.select([proc.stdout], [], [], 8)[0]:
                raise TimeoutError('player failed to start')
            url = proc.stdout.readline().strip()
            if not re.fullmatch(r'http://127\.0\.0\.1:[0-9]{1,5}/[0-9a-f]{48}/', url):
                raise RuntimeError('invalid player endpoint')
            yield proc, url
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(5)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()


def verify_player(server, result):
    report = server.communicate(timeout=6)[0]
    if server.returncode or not re.fullmatch(r'PLAYER08 PASS hardware=true decoder=c2\.qti\.avc\.decoder size=1280x720 decoded=60 displayed=60', report.strip()):
        raise RuntimeError('MediaCodec trial did not complete')
    if 'BROWSER SURFACE first=0 last=59 distinct=60\n' not in result:
        raise RuntimeError('incomplete player frame sequence')
    if not re.search(r'PLAYER SURFACE elapsed_ns=[1-9][0-9]*', result):
        raise RuntimeError('no player presentation interval')
    print(report, end='')
