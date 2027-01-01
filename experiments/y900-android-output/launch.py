"""Run from a private Termux directory containing the Surface Lab bundle."""
import argparse
import contextlib
import time
import fcntl
import json
import os
from pathlib import Path
import secrets
import select
import socket
import struct
import subprocess
import tempfile


BUNDLE = Path(__file__).resolve().parent
import runpy
LAB = runpy.run_path(str(BUNDLE / 'lab.py'))
LIVE = runpy.run_path(str(BUNDLE / 'integration.py'))
PREFIX = Path('/data/data/com.termux/files/usr')
MESA = '/opt/omarchy-android/mesa'
HYPR = '/opt/omarchy-android/hyprland'
GUEST = dict(
    XDG_RUNTIME_DIR='/run/user/1000', TMPDIR='/tmp', HOME='/home/omarchy',
    XDG_SESSION_TYPE='wayland', XDG_CURRENT_DESKTOP='Hyprland', LANG='C.UTF-8',
    OMARCHY_PROOT='1', OMARCHY_GPU_MODE='kgsl', OMARCHY_PATH='/usr/share/omarchy',
    GSETTINGS_BACKEND='memory', AQ_ANDROID_EXIT_ON_DISCONNECT='1',
    MESA_LOADER_DRIVER_OVERRIDE='kgsl', LIBGL_DRIVERS_PATH=f'{MESA}/root/usr/lib/dri',
    VK_ICD_FILENAMES=f'{MESA}/freedreno_icd.json', FD_KGSL_ENABLE_DMABUF='1',
    LD_LIBRARY_PATH=f'/run/ao:{MESA}/root/usr/lib:/opt/omarchy-android/aquamarine/lib',
    AQ_NO_KMS_REQUIREMENT='1', HYPRLAND_ANDROID_DMABUF='1', AQ_NO_MODIFIERS='1',
    HYPRLAND_EGL_NO_MODIFIERS='1', HYPRLAND_EGL_SURFACELESS='1', HYPRLAND_NO_SD_NOTIFY='1',
    HYPRLAND_NO_SD_VARS='1', HYPRLAND_NO_RT='1', QT_QPA_PLATFORM='wayland', GDK_BACKEND='wayland',
    PATH=f'{HYPR}/bin:/usr/local/bin:/usr/bin:/bin', XDG_DATA_DIRS=f'{HYPR}/share:/usr/local/share:/usr/share',
)


def connect(uid, instance, pid):
    with (LIVE['bridge'](uid, instance) if pid is None else socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET)) as channel:
        channel.settimeout(5)
        if pid is not None:
            channel.connect(f'\0omaroid.surface.{uid}.{instance}')
        if channel.family != socket.AF_UNIX or channel.type != socket.SOCK_SEQPACKET:
            raise PermissionError('unexpected Surface socket type')
        peer, owner, _ = struct.unpack('3i', channel.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
        if owner != uid or (pid is not None and peer != pid):
            raise PermissionError('unexpected Android Surface endpoint')
        if not select.select([channel], [], [], 5)[0]:
            raise TimeoutError('Surface pool not ready')
        if pid is None and LIVE['installed_uid']() != uid:
            raise PermissionError('Surface package identity changed')
        channel.setblocking(True)
        return fcntl.fcntl(channel, fcntl.F_DUPFD_CLOEXEC, 10)


def verify(rt, benchmark, profile, result):
    monitors = json.loads((rt / 'monitors.json').read_text())
    primary = [m for m in monitors if m['name'] == 'ANDROID-1']
    if len(primary) != 1 or (len(monitors) != 1 and benchmark != 'extend'):
        raise RuntimeError('unexpected output topology')
    monitors = primary
    if (monitors[0]['width'], monitors[0]['height'], round(monitors[0]['refreshRate'])) != LAB['MODES'][profile]:
        raise RuntimeError('expected one Android monitor')
    layers = json.loads((rt / 'layers.json').read_text())['ANDROID-1']['levels']
    visible = {item['namespace'] for level in layers.values() for item in level if item['w'] > 0 and item['h'] > 0}
    if not {'omarchy-bar', 'omarchy-background'} <= visible:
        raise RuntimeError(f'Omarchy shell not ready: {visible}')
    devices = (rt / 'gpu-fds').read_text().splitlines()
    if '/dev/kgsl-3d0' not in devices or devices.count('/dmabuf:') < 3:
        raise RuntimeError(f'guest KGSL and DMA-BUF descriptors not confirmed: {devices}')
    print('Hyprland: KGSL, surface backend, DMA-BUF descriptors:', devices.count('/dmabuf:'))
    if benchmark in ('browser','player'):
        if not (rt / 'chromium-ok').is_file():
            raise RuntimeError('Chromium did not confirm the canvas frames')
        return
    print('OUTPUT', profile, monitors[0]['width'], monitors[0]['height'], monitors[0]['refreshRate'], monitors[0]['scale'])
    if benchmark in LAB['CHECKS']:
        return LAB['verify'](benchmark, rt, result)
    report = (rt / 'probe.log').read_text()
    if benchmark in ('soak', 'endurance'):
        counts = [[int(v) for v in row.split()] for row in (rt / 'soak.log').read_text().splitlines()]
        print('SOAK', json.dumps(counts))
        cycles = LAB['CYCLES'][benchmark]
        if [r[0] for r in counts] != list(range(1, cycles + 1)) or any(len(r) != 3 or min(r[1:]) < 4 for r in counts):
            raise RuntimeError('invalid soak observations')
        if benchmark == 'endurance':
            for n in range(8, cycles + 1, 8):
                sink, = json.loads((rt / f'idle-{n}.json').read_text())
                if sink['state'] != 'SUSPENDED' or sink['name'] != 'surface_output':
                    raise RuntimeError('sink did not suspend')
            print('SLES suspend and PCM cycles', cycles // 8)
    elif benchmark:
        runpy.run_path(str(BUNDLE / 'motion.py'))['summarize'](report, (rt.parent / 'sink.log').read_text(), 'mouse' if benchmark == 'free' else benchmark)
        return
    print(report, end='')
    if 'frame.done=123 callback-only=120' not in report or not (rt / 'test-key').is_file():
        raise RuntimeError('Wayland probe or synthetic F8 failed')
    cursor = json.loads((rt / 'cursor.json').read_text())
    scale = monitors[0]['scale']
    if abs(cursor['x'] * scale - 480) > 4 or abs(cursor['y'] * scale - 320) > 4:
        raise RuntimeError(f'unexpected pointer location: {cursor}')
    print('ANDROID-1, Omarchy bar/background, F8 and pointer verified', cursor, scale)


@contextlib.contextmanager
def presenter(cmd, env):
    with subprocess.Popen(cmd, env=env, stdout=subprocess.PIPE, text=True) as host:
        try:
            if not select.select([host.stdout], [], [], 8)[0] or host.stdout.readline().strip() != 'LISTENING':
                raise RuntimeError('Surface host failed to start')
            yield host
        finally:
            if host.poll() is None:
                host.terminate()
                try:
                    host.wait(3)
                except subprocess.TimeoutExpired:
                    host.kill()


def supervise(process, control, uid, instance, host, replacement, stack, extension):
    restored = connected = False
    while process.poll() is None:
        if extension and not connected:
            try:
                fd = connect(uid, instance + 1, host.pid if host else None)
            except (ConnectionRefusedError, FileNotFoundError, PermissionError, TimeoutError):
                pass
            else:
                try:
                    socket.send_fds(extension, [b'E'], [fd])
                    connected = True
                finally:
                    os.close(fd)
        ready = select.select([s for s in (control, extension) if s], [], [], 1)[0]
        if extension in ready:
            if extension.recv(1) != b'D':
                extension = None
            connected = False
        if not control:
            if not extension:
                break
            continue
        if control not in ready:
            continue
        if control.recv(1) != b'L':
            break
        if host and host.pid is not None:
            if restored:
                raise RuntimeError('replacement presenter disconnected')
            old = host.communicate(timeout=4)[0]
            if host.returncode or 'SIMULATED HOST LOSS while green' not in old:
                raise RuntimeError('unexpected original presenter exit')
            print(old, end='')
            host = stack.enter_context(presenter(*replacement))
        else:
            print('Surface disconnected. Reopen the same Surface Lab app to resume.', flush=True)
        while process.poll() is None:
            try:
                fd = connect(uid, instance, host.pid if host else None)
            except (ConnectionRefusedError, FileNotFoundError, PermissionError, TimeoutError):
                if host and host.pid is not None:
                    raise
                time.sleep(1)
                continue
            try:
                socket.send_fds(control, [b'R'], [fd])
            finally:
                os.close(fd)
            restored = True
            break
    process.wait()
    if replacement and not restored:
        raise RuntimeError('presenter never reconnected')
    return host


def abort_session(proc, control, extension):
    for channel in (control, extension):
        if channel is not None:
            channel.close()
    try:
        proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=3)


def run(work, uid, instance, host, disconnect=False, benchmark=False, replacement=None, profile='balanced', layout='single', sound=False,
        *, movie=None, devkit=None):
    with contextlib.ExitStack() as stack:
        session(stack, work, uid, instance, host, disconnect, benchmark, replacement, profile, layout, sound, movie, devkit)


def session(stack, work, uid, instance, host, disconnect, benchmark, replacement, profile, layout, sound, movie, devkit):
    rt = work / 'rt'
    for directory in (rt, work / 'tmp', work / 'home'):
        directory.mkdir(mode=0o700)
    if host and benchmark != 'desktop':
        guest_home = work / 'home'
    else:
        guest_home = stack.enter_context(LAB['private_home'](work if host else PREFIX.parent / 'home'))
    if sound:
        stack.enter_context(LAB['audio'](PREFIX, rt))
    browser = benchmark in ('browser','player')
    player = benchmark == 'player' or movie is not None
    if player:
        server, url = stack.enter_context(LIVE['clip'](PREFIX, benchmark=='player', movie))
        with os.fdopen(os.open(rt/'player-url', os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o400), 'w') as handle:
            print(url, file=handle)
    elif browser:
        server = stack.enter_context(subprocess.Popen([str(PREFIX / 'bin/python3'), '-I', '-B', str(BUNDLE / 'browser02.py')],
                                                      stdout=subprocess.PIPE, text=True))
        stack.callback(server.terminate)
        url = server.stdout.readline().strip()
        if not url.startswith('http://127.0.0.1:'):
            raise RuntimeError('video fixture server did not start')
    elif benchmark:
        (rt / 'host.pid').write_text(str(host.pid) + '\n')
    (work / 'pci').touch()
    command = [str(PREFIX / 'bin/proot-distro'), 'login', '--isolated', '--user', 'omarchy']
    for source, target in [(BUNDLE, '/run/ao'), (rt, '/run/user/1000'), (guest_home, '/home/omarchy'),
                           (work / 'tmp', '/tmp'), (work / 'pci', '/proc/bus/pci/devices')]:
        command.extend(['--bind', f'{source}:{target}'])
    if devkit is not None:
        command.extend(['--bind', f'{devkit}:/opt/omaroid-devkit'])
    if browser or player:
        flags = PREFIX / 'var/lib/proot-distro/containers/omaroid/rootfs/home/omarchy/.config/chromium-flags.conf'
        if flags.is_file() and not flags.is_symlink() and '--no-sandbox' in flags.read_text().splitlines():
            config = rt/'player-config' if player else work/'home/.config'
            config.mkdir(mode=0o700)
            (config/'chromium-flags.conf').write_text('--no-sandbox\n')
    fd = connect(uid, instance, host.pid) if host else LIVE['wait_for_host'](connect, uid, instance)
    inherited = [fd]
    try:
        guest = dict(GUEST, AQ_ANDROID_FD=str(fd), OMAROID_SURFACE_TEST=str(int(bool(host))),
                     OMAROID_TEST_DISCONNECT=str(int(disconnect)), OMAROID_MOTION=str(int(benchmark in LAB['MOTION'])),
                     OMAROID_INPUT=str(int(benchmark in ('input', 'mouse', 'free', 'pad'))), OMAROID_LAB=benchmark or '',
                     OMAROID_LAYOUT=layout, OMAROID_MODE=profile, AQ_ANDROID_DYNAMIC='1',
                     OMAROID_CLIP=url if benchmark == 'browser' else '', OMAROID_PLAYER=str(int(player)),
                     OMAROID_SOAK=str(LAB['CYCLES'].get(benchmark, 0)),
                     OMAROID_PARTIAL=str(int(benchmark == 'partial')))
        if devkit is not None:
            guest['PATH'] += ':/run/ao'
            guest['OMAROID_DEVKIT'] = '1'
        if sound:
            guest.update(PULSE_SERVER='unix:/run/user/1000/pulse/native', PULSE_COOKIE='/run/user/1000/pulse/cookie')
        def link(name):
            parent, child = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
            stack.enter_context(parent)
            with child:
                inherited.append(fcntl.fcntl(child, fcntl.F_DUPFD_CLOEXEC, 10))
            guest[name] = str(inherited[-1])
            return parent
        control = link('AQ_ANDROID_RESCUE_FD') if not host or replacement else None
        extension = link('AQ_ANDROID_EXT_FD') if layout != 'single' else None
        for key, value in guest.items():
            command.extend(['-e', f'{key}={value}'])
        command.extend(['omaroid', '--', '/bin/bash', '-c', '''
set -eu
unset DISPLAY WAYLAND_DISPLAY WAYLAND_SOCKET DBUS_SESSION_BUS_ADDRESS
exec 3> >(if [[ -n ${AQ_ANDROID_EXT_FD:-} ]]; then exec {AQ_ANDROID_EXT_FD}>&-; fi; exec {AQ_ANDROID_FD}>&-; if [[ -n ${AQ_ANDROID_RESCUE_FD:-} ]]; then exec {AQ_ANDROID_RESCUE_FD}>&-; fi; while IFS= read -r _; do :; done)
status=0
dbus-run-session --config-file=/run/ao/bus.conf -- /bin/bash -c '
    /run/ao/Hyprland --watchdog-fd 3 --config /run/ao/desktop.lua
    status=$?
    printf "%d\\n" "$status" > "$XDG_RUNTIME_DIR/compositor.status"
    exit "$status"
' || status=$?
printf "%d\\n" "$status" > "$XDG_RUNTIME_DIR/dbus.status"
exit "$status"
'''])
        if host:
            command = [str(PREFIX / 'bin/timeout'), '-k', '3', str(120 + 11 * LAB['CYCLES'][benchmark]) if benchmark in LAB['CYCLES'] else '35', *command]
        proc = subprocess.Popen(command, pass_fds=inherited)
    finally:
        for descriptor in inherited:
            os.close(descriptor)
    try:
        if control or extension:
            host = supervise(proc, control, uid, instance, host, replacement, stack, extension)
        else:
            proc.wait()
    except BaseException:
        abort_session(proc, control, extension)
        raise
    inner = [(rt / name).read_text().strip() if (rt / name).is_file() else 'missing' for name in ('compositor.status', 'dbus.status')]
    print('Session exit (Hyprland, D-Bus, PRoot):', *inner, proc.returncode, flush=True)
    if inner != ['0', '0'] or proc.returncode:
        if host:
            print(host.communicate(timeout=8)[0], flush=True)
            print('Display check:', (rt / 'failed-line').read_text().strip() if (rt / 'failed-line').is_file() else 'no failure marker',
                  'browser confirmed:', (rt / 'chromium-ok').is_file(), 'probe log:', (rt / 'probe.log').is_file(), flush=True)
        raise RuntimeError('guest session exit failed')
    if host:
        result = host.communicate(timeout=8)[0]
        print(result, end='')
        if (rt / 'failed-line').exists():
            raise RuntimeError('check-display.sh failed at line ' + (rt / 'failed-line').read_text().strip())
        if benchmark == 'player':
            LIVE['verify_player'](server, result)
        elif browser:
            playback = server.communicate(timeout=5)[0]
            if server.returncode or 'BROWSER02 PASS' not in playback or 'BROWSER SURFACE first=0 last=49 distinct=50' not in result:
                raise RuntimeError('browser playback failed')
            print(playback, end='')
        if host.returncode or (not benchmark and 'PASS green -> restored green -> orange' not in result):
            raise RuntimeError('Android pixel check failed')
        if disconnect and 'DISCONNECT after client exit' not in result:
            raise RuntimeError('host loss was not exercised')
        if devkit is not None and benchmark == 'desktop':
            evidence = (rt/'devkit.log').read_text()
            if 'frame-stats: 4 fixtures passed' not in evidence or not evidence.endswith('DEVKIT08_OK\n'):
                raise RuntimeError('development kit workload missing')
            print(evidence, end='')
        verify(rt, benchmark, profile, result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--self-test', action='store_true')
    mode.add_argument('--disconnect-test', action='store_true')
    mode.add_argument('--benchmark', action='store_const', const='full')
    mode.add_argument('--input-test', dest='benchmark', action='store_const', const='input')
    mode.add_argument('--partial', dest='benchmark', action='store_const', const='partial')
    mode.add_argument('--reconnect-test', action='store_true')
    mode.add_argument('--soak', dest='benchmark', action='store_const', const='soak')
    mode.add_argument('--endurance', dest='benchmark', action='store_const', const='endurance')
    mode.add_argument('--browser-test', dest='benchmark', action='store_const', const='browser')
    mode.add_argument('--player-test', dest='benchmark', action='store_const', const='player')
    mode.add_argument('--desktop', action='store_true', help='Verify and open the companion APK')
    mode.add_argument('--host-uid', type=int, help='UID displayed by the trusted Surface Lab APK')
    parser.add_argument('--play', type=Path, help='Open a trusted local H.264 MP4 in the video-only player')
    parser.add_argument('--devkit', action='store_true', help='Bind the optional private Arch development kit')
    mode.add_argument('--mouse-test', dest='benchmark', action='store_const', const='mouse')
    mode.add_argument('--free-mouse-test', dest='benchmark', action='store_const', const='free')
    mode.add_argument('--pad-test', dest='benchmark', action='store_const', const='pad')
    mode.add_argument('--lab', dest='benchmark', choices=LAB['CHECKS'])
    parser.add_argument('--profile', choices=LAB['MODES'], default='balanced')
    parser.add_argument('--layout', choices=['single', 'extend', 'mirror'], default='single')
    parser.add_argument('--audio', action='store_true')
    args = parser.parse_args()
    if args.profile != 'balanced' and args.benchmark not in LAB['MOTION']:
        parser.error('benchmark profile only; use F9 to cycle APK modes')
    if not args.desktop and args.host_uid is None and (args.layout != 'single' or args.play is not None):
        parser.error('layout and local playback require --desktop or --host-uid')
    home = PREFIX.parent / 'home'
    devkit = runpy.run_path(str(BUNDLE/'setup-devkit.py'))['devkit'](home) if args.devkit else None
    if args.desktop:
        args.host_uid = LIVE['open_desktop']()
    if args.host_uid is not None:
        if not args.desktop and args.host_uid != LIVE['installed_uid']():
            parser.error('expected the UID of the matching companion APK')
        with tempfile.TemporaryDirectory(dir=home, prefix='.surface-lab-') as temp:
            print('Private home retained at', home / '.omaroid-surface-home', flush=True)
            run(Path(temp), args.host_uid, 0, None, layout=args.layout, sound=args.audio, movie=args.play, devkit=devkit)
        return
    with tempfile.TemporaryDirectory(dir=home, prefix='.surface-test-') as temp:
        instance = secrets.randbits(30)
        env = dict(os.environ, CLASSPATH=str(BUNDLE / 'probe.jar'))
        for key in ('LD_PRELOAD', 'LD_LIBRARY_PATH'):
            env.pop(key, None)
        cmd = ['/system/bin/app_process', '/system/bin', 'org.omaroid.surface.Probe', str(BUNDLE / 'libsurface.so'), str(instance)]
        if args.benchmark in ('browser','player'):
            cmd[2] = 'org.omaroid.surface.BrowserProbe'
            if args.benchmark == 'player':
                cmd.append('player')
        elif args.benchmark in LAB['CYCLES']:
            cmd.append(str(LAB['CYCLES'][args.benchmark]))
        elif args.benchmark in LAB['CHECKS']:
            cmd[2] = 'org.omaroid.surface.LabProbe'
            cmd.extend([temp, args.benchmark])
        elif args.benchmark:
            cmd[2] = 'org.omaroid.surface.Motion'
            cmd.extend([temp, 'mouse' if args.benchmark == 'free' else args.benchmark, args.profile.upper()])
        if args.disconnect_test:
            cmd.append(str(Path(temp) / 'rt' / 'disconnect'))
        replacement = (cmd.copy(), env) if args.reconnect_test or args.benchmark in ('switch', 'refresh') else None
        if args.reconnect_test:
            cmd.append('restart')
        if args.benchmark in ('switch', 'refresh'):
            cmd[-1] = 'before-switch'
        with presenter(cmd, env) as host:
            layout = args.benchmark if args.benchmark in ('extend', 'mirror') else 'single'
            run(Path(temp), os.getuid(), instance, host, args.disconnect_test, args.benchmark, replacement,
                args.profile, layout, args.audio or args.benchmark in ('audio', 'endurance', 'desktop'), devkit=devkit)


if __name__ == '__main__':
    main()
