import contextlib
import fcntl
import json
import os
from pathlib import Path
import secrets
import stat
import subprocess
import time


MODES = {
    'balanced': (1920, 1280, 120), 'eco': (1920, 1280, 60), 'game': (1920, 1280, 144),
    'quality': (2560, 1600, 120), 'uhd': (3840, 2160, 60), 'native': (3840, 2560, 60),
}
MOTION = ('full', 'partial', 'input', 'mouse', 'free', 'pad')
CHECKS = ('ime', 'game', 'game-shm', 'extend', 'mirror', 'switch', 'refresh', 'audio', 'desktop', 'shortcut')
CYCLES = {'soak': 20, 'endurance': 88}


@contextlib.contextmanager
def private_home(home):
    path = home / '.omaroid-surface-home'
    path.mkdir(mode=0o700, exist_ok=True)
    fd = os.open(path, os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC)
    try:
        info = os.fstat(fd)
        if info.st_uid != os.getuid() or stat.S_IMODE(info.st_mode) != 0o700:
            raise PermissionError('unsafe Surface home')
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield path
    finally:
        os.close(fd)


@contextlib.contextmanager
def audio(prefix, rt):
    path = rt / 'pulse'
    path.mkdir(mode=0o700)
    (path / 'state').mkdir(mode=0o700)
    with (path / 'cookie').open('xb') as f:
        os.fchmod(f.fileno(), 0o600)
        f.write(secrets.token_bytes(256))
    env = dict(os.environ, PULSE_RUNTIME_PATH=str(path), PULSE_STATE_PATH=str(path / 'state'),
               PULSE_SERVER='unix:' + str(path / 'native'), PULSE_COOKIE=str(path / 'cookie'))
    args = [str(prefix / 'bin/pulseaudio'), '-n', '--daemonize=no', '--use-pid-file=no',
            '--exit-idle-time=-1', '--disable-shm=yes', '--disallow-exit=yes', '--disallow-module-loading=yes',
            '-L', 'module-sles-sink sink_name=surface_output rate=48000 channels=2',
            '-L', 'module-suspend-on-idle timeout=30',
            '-L', f'module-native-protocol-unix socket={path}/native auth-cookie={path}/cookie auth-cookie-enabled=true']
    with subprocess.Popen(args, env=env) as server:
        try:
            for _ in range(80):
                if server.poll() is not None:
                    raise RuntimeError('audio exited early')
                if (path / 'native').is_socket():
                    break
                time.sleep(.05)
            sinks = subprocess.check_output([str(prefix / 'bin/pactl'), '-f', 'json', 'list', 'sinks'], env=env, timeout=4)
            sink, = json.loads(sinks)
            if sink['name'] != 'surface_output' or sink['driver'] != 'module-sles-sink.c':
                raise RuntimeError('wrong audio server')
            yield
            if server.poll() is not None:
                raise RuntimeError('audio lost')
        finally:
            server.terminate()
            try:
                server.wait(4)
            except subprocess.TimeoutExpired:
                server.kill()
                raise


def verify(check, rt, result):
    report = (rt / 'probe.log').read_text()
    if check in ('game', 'game-shm'):
        import re
        match = re.search(r'GAME path=(\w+) size=(\d+)x(\d+) frames=(\d+) elapsed_ns=(\d+) verified=(\d+) changes=(\d+)', report)
        if (not match or not re.search(r'(?i)adreno|turnip|FD830', report) or min(map(int, match.groups()[1:])) <= 0
                or match[1] != ('shm' if check == 'game-shm' else 'wsi') or match[4] != match[6]
                or int(match[5]) < 6_000_000_000 or int(match[7]) < 4):
            raise RuntimeError('Vulkan rendering not confirmed: ' + report[-400:])
    elif check == 'desktop':
        clients = json.loads((rt / 'editor.json').read_text())
        mapped = [c['class'].lower() for c in clients if c['mapped'] and not c['xwayland'] and min(c['size']) > 0]
        if 'surface-terminal' not in mapped or not any(c.startswith('code') for c in mapped):
            raise RuntimeError('terminal or editor unavailable')
        print('Desktop clients', mapped)
    elif check == 'shortcut':
        client = json.loads((rt/'active.json').read_text())
        if not client['mapped'] or client['xwayland'] or client['class'].lower() != 'firefox' or 'Shortcut OK' not in client['title']:
            raise RuntimeError('Super+B did not open native Firefox')
        print('Browser:', client['class'], client['size'], client['title'])
    elif check == 'ime' and 'PASS ime-check' not in report:
        raise RuntimeError('guest text input failed')
    elif check == 'audio' and 'SLES PCM ok' not in report:
        raise RuntimeError('guest audio failed')
    elif check in ('extend', 'mirror'):
        screens = json.loads((rt / 'dual.json').read_text())
        if {s['name'] for s in screens} != {'ANDROID-1', 'ANDROID-2'}:
            raise RuntimeError('expected both outputs')
        external, = [s for s in screens if s['name'] == 'ANDROID-2']
        primary, = [s for s in screens if s['name'] == 'ANDROID-1']
        if external['mirrorOf'] != (str(primary['id']) if check == 'mirror' else 'none'):
            raise RuntimeError('external layout mismatch')
    if check in ('switch', 'refresh', 'extend', 'mirror'):
        monitor, = json.loads((rt / 'after.json').read_text())
        target = {'switch': 'quality', 'refresh': 'game'}.get(check, 'balanced')
        if monitor['name'] != 'ANDROID-1' or (monitor['width'], monitor['height'], round(monitor['refreshRate'])) != MODES[target]:
            raise RuntimeError('unexpected mode after change')
        before, = json.loads((rt / 'clients.json').read_text())
        after, = json.loads((rt / 'restored.json').read_text())
        if (before['pid'] != after['pid'] or before['address'] != after['address'] or not after['mapped']
                or after['monitor'] != monitor['id'] or before['monitor'] != (external['id'] if check == 'extend' else monitor['id'])
                or 'frame.done=123 callback-only=120' not in report):
            raise RuntimeError('running window not preserved')
        print('RESTORED', target, monitor['width'], monitor['height'], monitor['refreshRate'], 'same client')
    if f'PASS LAB {check}' not in result:
        raise RuntimeError('missing Surface proof')
    print(report, end='')
