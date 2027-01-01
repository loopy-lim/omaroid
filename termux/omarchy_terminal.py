#!/data/data/com.termux/files/usr/bin/python3 -I
"""Short Termux command for the existing pinned native Omarchy launcher."""
from contextlib import contextmanager
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import uuid

HOME = Path('/data/data/com.termux/files/home')
PREFIX = Path('/data/data/com.termux/files/usr')
PROC_STATUS = Path('/proc/self/status')
BUNDLE_SHA = '7e9f1cd67533bc0d3988b5cb3831aef52f1527dd90391d9d868ed9345021cdb2'
RUNTIME_SHA = {
    'omarchy_proot.py': '76283e13c38a70a53a43f82a2b17dcaa385beda7e56c0a5f4f85c887c1fc00b6',
    'omarchy_commands.py': '4c67afa4d52ab2a0f3e77ff9376a6fe6289127ecec8e4ba316e0fff5fed8e1c4',
    'omarchy.py': '9016e4b01f8ded099c6465a051c954cd9238aec8feed5c29f74598f0831c3d1e',
    'processes.py': '2f0c16fc456f7dbcc2a81729909a65a84dfada1b80fb66bac93e443b06a1118b',
    'omarchy_runtime.py': '9b6adbc6917fa265b056bca31c42dbe89e5dfa977038cf2252038467809ae52e',
    'omarchy_resources.py': '2cf9901b13d426a52e934f142655440ce9084eb13bc37798b6b005c36dc74e1f',
    'omarchy_boot.py': 'fcdcf8d728f4048099e564103326c0578f60ec468bdd4a7c8f3ac79b8e85473d',
    'omarchy_input.py': '9f05c692f2c387809d854bc3da0036b2c4c85e661e410be996b0a58328fb5fca',
    'omarchy_audio.py': '445eb4279e9781771dd0034d10f5b3872eb3bf1c76519bbc8c45565378b1420c',
    'omarchy_audio_guest.py': 'cba63c1b7cf1975c179a94ff4037fb8507016553e3a312c15383f8566bc0d5c4',
    'omarchy_android.py': '1038f3456e6cb01611e46567105a6c6eae67e48e0cf14d98342ff324ff3e85d4',
    'omarchy_android_client.py': 'e0daa3e8cb5114403641ee6e23087b41655c6ecf9365247f21d84313a0d17cd0',
}
NOFOLLOW = os.O_NOFOLLOW | os.O_CLOEXEC


def require(value, reason='terminal-command-boundary'):
    if not value: raise ValueError(reason)


def identity(row):
    return [row.st_dev, row.st_ino, row.st_uid]


def fingerprint(row):
    return identity(row) + [row.st_mode, row.st_size, row.st_mtime_ns, row.st_ctime_ns, row.st_nlink]


def native_uid():
    with PROC_STATUS.open('r') as source: text = source.read(65537)
    fields = re.findall(r'^Uid:\s*(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*$', text, re.MULTILINE)
    uid = os.getuid()
    require(len(text) <= 65536 and len(fields) == 1 and uid > 0 and os.geteuid() == uid
            and all(int(value) == uid for value in fields[0]), 'terminal-native-uid')
    return uid


def directory(path, dir_fd=None):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY | NOFOLLOW, dir_fd=dir_fd)
    try:
        row = os.fstat(fd)
        require(row.st_uid == os.getuid() and not row.st_mode & 0o022, 'terminal-directory')
        return fd
    except BaseException:
        os.close(fd); raise


def walk(root, relative):
    fd = directory(root)
    try:
        for part in relative.split('/'):
            child = directory(part, fd)
            os.close(fd); fd = child
        result, fd = fd, None
        return result
    finally:
        if fd is not None: os.close(fd)


def read(path, maximum, dir_fd=None):
    fd = os.open(path, os.O_RDONLY | os.O_NONBLOCK | NOFOLLOW, dir_fd=dir_fd)
    with os.fdopen(fd, 'rb') as stream:
        before = fingerprint(os.fstat(stream.fileno()))
        require(stat.S_ISREG(before[3]) and before[2] == os.getuid() and before[-1] == 1
                and not before[3] & 0o022 and before[4] <= maximum, 'terminal-file')
        data = stream.read(maximum + 1)
        require(len(data) <= maximum and fingerprint(os.fstat(stream.fileno())) == before
                and fingerprint(os.stat(path, dir_fd=dir_fd, follow_symlinks=False)) == before,
                'terminal-file-changed')
        return data


def context(home, prefix):
    uid = native_uid()
    home, prefix = Path(home).resolve(strict=True), Path(prefix).resolve(strict=True)
    root = home / '.local/share/omaroid'
    fd = walk(home, '.local/share/omaroid')
    try:
        require(stat.S_IMODE(os.fstat(fd).st_mode) == 0o700, 'terminal-root-mode')
        raw = read('install.json', 32768, fd)
        row = json.loads(raw)
        expected = dict(schema=1, phase='INSTALLED', uid=uid, root=identity(os.fstat(fd)),
                        home=str(home), prefix=str(prefix), container='omaroid',
                        bundle_sha256=BUNDLE_SHA, runtime_files=RUNTIME_SHA)
        require(isinstance(row, dict) and all(row.get(key) == value for key, value in expected.items() if key != 'root')
                and isinstance(row.get('root'), list) and row['root'][1:] == expected['root'][1:],
                'terminal-install-identity')
        require(identity(root.lstat()) == expected['root'], 'terminal-root-changed')
        for name, expected_sha in RUNTIME_SHA.items():
            data = read(name, 131072, fd)
            require(hashlib.sha256(data).hexdigest() == expected_sha, 'terminal-runtime-sha')
            if name == 'omarchy_proot.py':
                guard = data
        if row['root'] != expected['root']:
            namespace = {}
            exec(compile(guard, 'omarchy_proot.py', 'exec'), namespace)
            current = str(uuid.UUID(Path('/proc/sys/kernel/random/boot_id').read_text().strip()))
            row = namespace['installation_view'](row, expected['root'], current)
            require(row['root'] == expected['root'], 'terminal-install-identity')
    finally: os.close(fd)
    for relative, field in [('var/lib/proot-distro/containers/omaroid', 'container_identity'),
                            ('var/lib/proot-distro/containers/omaroid/rootfs', 'rootfs_identity')]:
        fd = walk(prefix, relative)
        try: require(identity(os.fstat(fd)) == row.get(field), 'terminal-rootfs-identity')
        finally: os.close(fd)
    fd = walk(prefix, 'bin')
    os.close(fd)
    interpreter = (prefix / 'bin/python3').resolve(strict=True)
    require(interpreter.is_relative_to(prefix), 'terminal-interpreter')
    read(interpreter, 32 * 1024 * 1024)
    require(interpreter.lstat().st_mode & 0o100, 'terminal-interpreter')
    return dict(uid=uid, home=str(home), prefix=str(prefix), root=str(root),
                rootIdentity=expected['root'], interpreter=str(interpreter),
                installSHA256=hashlib.sha256(raw).hexdigest())


@contextmanager
def control_lock(runtime):
    path = runtime.root / 'runtime-control.lock'
    with os.fdopen(os.open(path, os.O_RDWR | NOFOLLOW | os.O_NONBLOCK), 'r+b') as lock:
        info = os.fstat(lock.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_uid == os.getuid() and info.st_nlink == 1
                and stat.S_IMODE(info.st_mode) == 0o600, 'terminal-recovery-lock')
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError('control-busy') from None
        require(fingerprint(info) == fingerprint(path.lstat()), 'terminal-recovery-lock')
        yield


def retry_retirement(runtime, boot_id):
    with control_lock(runtime):
        state = runtime.state()
        if state is None or state.get('bootId') != boot_id or state.get('phase') == 'ready':
            return
        if state.get('phase') == 'stopped' and state.get('terminationConfirmed') is True:
            return
        evidence = state.get('cleanupEvidence')
        require(state.get('phase') == 'failed' and state.get('terminationConfirmed') is False
                and isinstance(evidence, dict) and evidence.get('stage') in ('logs', 'resources')
                and state.get('processes'), 'recovery-not-safe')
        result = runtime.stop(str(uuid.uuid4()))
        require(result.get('token') == state['token'] and result.get('status') == 'stopped'
                and result.get('terminationConfirmed') is True, 'cleanup-unconfirmed')


def dma_buf_count(record, processes):
    if not isinstance(record, dict) or type(record.get('pid')) is not int or record['pid'] < 2:
        return None
    try:
        if not processes.same_identity(record, processes.identity(record['pid'], strict=True)):
            return None
        count = 0
        for fd in (Path('/proc') / str(record['pid']) / 'fd').iterdir():
            try:
                count += os.readlink(fd).startswith(('/dmabuf:', 'anon_inode:[dmabuf]', 'anon_inode:dmabuf'))
            except FileNotFoundError:
                continue
        return count if processes.same_identity(record, processes.identity(record['pid'], strict=True)) else None
    except (OSError, ValueError):
        return None


def graphics(runtime, processes, requested=None):
    from omarchy_commands import graphics_profile, verified_y900
    hashes = {}
    for name in ('hyprland/bin/Hyprland', 'aquamarine/lib/libaquamarine.so.0.14.0'):
        try:
            parent, filename = name.rsplit('/', 1)
            fd = walk(runtime.rootfs, 'opt/omarchy-android/' + parent)
            try:
                hashes[name] = hashlib.sha256(read(filename, 32 * 1024 * 1024, fd)).hexdigest()
            finally:
                os.close(fd)
        except FileNotFoundError:
            hashes[name] = None
    with control_lock(runtime):
        state = runtime.state() or {}
        previous = graphics_profile(runtime.root)
        if requested == 'y900-idle':
            verified_y900(runtime.root)
        changed = requested is not None and requested != previous
        if changed:
            processes.atomic_json(runtime.root / 'graphics-profile.json', dict(schema=1, profile=requested))
            require(graphics_profile(runtime.root) == requested, 'graphics-profile-unconfirmed')
    children = state.get('processes', [])
    weston = children[2] if len(children) == 4 else None
    return dict(schema=1, action='graphics', recordedPhase=state.get('phase', 'stopped'),
                recordedProfile=state.get('graphicsProfile'), nextStartProfile=requested or previous, changed=changed,
                requestedRefreshMhz=state.get('requestedRefreshMhz'), binarySHA256=hashes,
                westonDmaBufFds=dma_buf_count(weston, processes),
                hyprlandDmaBufFds=dma_buf_count(state.get('hyprland'), processes))


def refresh(runtime, requested):
    from omarchy_runtime import atomic_json, display_refresh
    path = runtime.root / 'display-refresh.json'
    with control_lock(runtime):
        state = runtime.state() or {}
        if os.path.lexists(path):
            config = json.loads(read(path, 4096))
            require(isinstance(config, dict) and set(config) == {'schema', 'refreshMhz'}
                    and type(config['schema']) is int, 'display-refresh-value')
        previous = int(display_refresh(runtime.root))
        changed = requested is not None and requested != previous
        if changed:
            atomic_json(path, dict(schema=1, refreshMhz=requested))
            require(int(display_refresh(runtime.root)) == requested, 'display-refresh-unconfirmed')
        return dict(schema=1, action='refresh', changed=changed, recordedPhase=state.get('phase', 'stopped'),
                    requestedRefreshMhz=state.get('requestedRefreshMhz'), nextStartRefreshMhz=requested or previous)


def scale(runtime, processes, requested):
    from omarchy_commands import SCALES, display_scale
    require(requested is None or requested in SCALES, 'display-scale-invalid')
    with control_lock(runtime):
        state = runtime.state() or {}
        previous = display_scale(runtime.root)
        changed = requested is not None and requested != previous
        if changed:
            processes.atomic_json(runtime.root / 'display-scale.json', dict(schema=1, scale=requested))
            require(display_scale(runtime.root) == requested, 'display-scale-unconfirmed')
        return dict(schema=1, action='scale', recordedPhase=state.get('phase', 'stopped'), changed=changed,
                    requestedScale=state.get('requestedScale'), desktopScale=state.get('desktopScale'),
                    nextStartScale=requested or previous)


def main(argv=None):
    args = list(sys.argv[1:] if argv is None else argv)
    if args in (['--help'], ['-h']):
        print('Usage: omaroid [start|stop|status|doctor|graphics [stock|y900-idle]|recover|refresh [60|90|120|144]|scale [1|1.25|1.5|1.67|1.75|2|2.5]] (default: start)')
        return 0
    action = args[0] if args else 'start'
    if action == 'refresh':
        require(len(args) == 1 or len(args) == 2 and args[1] in ('60', '90', '120', '144'), 'terminal-action')
    elif action == 'scale':
        require(len(args) in (1, 2), 'terminal-action')
    elif action == 'graphics':
        require(len(args) == 1 or len(args) == 2 and args[1] in ('stock', 'y900-idle'), 'terminal-action')
    else:
        require(len(args) <= 1 and action in ('start', 'stop', 'status', 'doctor', 'recover'),
                'terminal-action')
    checked = context(HOME, PREFIX)
    env = os.environ.copy()
    for name in ('PYTHONPATH', 'PYTHONHOME'): env.pop(name, None)
    env.update(HOME=checked['home'], PREFIX=checked['prefix'], TERMUX__HOME=checked['home'],
               TERMUX__PREFIX=checked['prefix'])
    interpreter = checked['interpreter']
    if action in ('recover', 'graphics', 'refresh', 'scale'):
        sys.path.append(checked['root'])
        try:
            import omarchy_runtime
            import omarchy_boot
            import processes
        finally:
            sys.path.pop()
        runtime = omarchy_runtime.Runtime(HOME, PREFIX)
        if action == 'scale':
            print(json.dumps(scale(runtime, processes, args[1] if len(args) == 2 else None), sort_keys=True))
            return 0
        if action == 'refresh':
            requested = int(args[1]) * 1000 if len(args) == 2 else None
            print(json.dumps(refresh(runtime, requested), sort_keys=True))
            return 0
        if action == 'graphics':
            print(json.dumps(graphics(runtime, processes, args[1] if len(args) == 2 else None), sort_keys=True))
            return 0
        if (runtime.root / 'runtime-state.json').exists():
            retry_retirement(runtime, omarchy_boot.current_boot_id())
        action = 'start'
    os.execve(interpreter, [interpreter, str(Path(checked['root']) / 'omarchy.py'), action], env)


if __name__ == '__main__':
    try: sys.exit(main())
    except (ValueError, OSError) as error:
        reason = str(error) if isinstance(error, ValueError) and re.fullmatch('[a-z0-9-]{1,64}', str(error)) else 'terminal-unavailable'
        print(json.dumps(dict(schema=1, status='failed', reason=reason), sort_keys=True))
        sys.exit(1)
