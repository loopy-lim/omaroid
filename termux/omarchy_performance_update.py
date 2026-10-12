#!/data/data/com.termux/files/usr/bin/python3
"""Stopped-session reaper and YouTube codec update, with exact predecessor backups."""
import argparse
import ast
import fcntl
import hashlib
import json
import os
from pathlib import Path
import stat

OLD_PROCESS = 'fd9b51ebb267782ab4a5151298202b589f19f5bde2ebae6c515e16d484df7e5a'
OLD_LAUNCHER = '972e95ca4f14615ae8963e329f1ac0cec07116d4f4a65830ef42885f1a2b37fb'
SOURCE_PINS = {'processes.py': 'cda6028651ccb08a55bacf91c68186e4e9189bf9456cfd79ca587f354d3c946e', 'omarchy_terminal.py': '4d055ff81fc6fe182a3be3ac2d49048fdc9f3c78f801877fbe25464970423e43', 'browser-performance/manifest.json': '4504d5e61c021b51fedc0361e9002f92246e114c4433e266cb850ab7c1ca0e84', 'browser-performance/prefer-h264.js': 'ffc68658e9dc5d2fa5ee526ca8ee00f484515f1055905e4eb31d9f1d48025684'}
SOURCE_PINS.update({'omarchy_commands.py': '6ba23b6dd3159057d77ca8c02f4f43c2f12aee4546170d369bcf51089e48bba3', 'omarchy_runtime.py': '4682039c9bfa790c6be37080cf9868f371a260160ae7aea91609d556dbfc8e9a'})
JOURNAL = 'performance-update-20261012.json'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def read(path, maximum=131072):
    for parent in (path, *path.parents):
        if parent.is_symlink():
            raise ValueError('symlink-in-update-path')
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), 'rb') as f:
        info = os.fstat(f.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_nlink != 1 \
                or info.st_mode & 0o022 or info.st_size > maximum:
            raise ValueError('update-file-boundary')
        data = f.read(maximum + 1)
    if len(data) > maximum:
        raise ValueError('update-file-bounds')
    return data, stat.S_IMODE(info.st_mode)


def atomic(path, data, mode):
    temporary = path.with_name(path.name + '.performance-new')
    with os.fdopen(os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, mode), 'wb') as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    os.replace(temporary, path)


def update(home, prefix, sources):
    root = home / '.local/share/loopy-omarchy'
    rootfs = prefix / 'var/lib/proot-distro/containers/loopy-omarchy/rootfs'
    guest = rootfs / 'home/omarchy'
    for directory in (home, prefix, root, guest):
        if directory.is_symlink() or not directory.is_dir() or directory.stat().st_uid != os.getuid():
            raise ValueError('update-directory-boundary')
    if not SOURCE_PINS:
        raise ValueError('source-pins-required')
    payload = {}
    for name, expected in SOURCE_PINS.items():
        payload[name] = read(sources / name)[0]
        if digest(payload[name]) != expected:
            raise ValueError('update-source-sha')
    locks = []
    try:
        for name in ('install.lock', 'runtime-control.lock'):
            fd = os.open(root / name, os.O_RDWR | os.O_NOFOLLOW)
            locks.append(fd)
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_nlink != 1:
                raise ValueError('update-lock-boundary')
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        journal = root / JOURNAL
        if journal.exists():
            existing = json.loads(read(journal)[0])
            if existing.get('phase') != 'INSTALLED':
                raise ValueError('incomplete-update-preserved-for-recovery')
            for target, sha in existing['after'].items():
                if digest(read(Path(target))[0]) != sha:
                    raise ValueError('installed-update-changed')
            return {'status': 'ALREADY_INSTALLED'}
        state = json.loads(read(root / 'runtime-state.json')[0])
        if state.get('phase') != 'stopped' or state.get('terminationConfirmed') is not True:
            raise ValueError('save-work-and-stop-desktop-first')
        process, process_mode = read(root / 'processes.py')
        launcher, launcher_mode = read(prefix / 'bin/loopy-omarchy')
        if digest(process) != OLD_PROCESS or digest(launcher) != OLD_LAUNCHER:
            raise ValueError('unknown-runtime-predecessor')
        old_pins = next(ast.literal_eval(n.value) for n in ast.parse(launcher).body
                        if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'RUNTIME_SHA' for t in n.targets))
        for name, sha in old_pins.items():
            if digest(read(root / name)[0]) != sha:
                raise ValueError('predecessor-runtime-changed')
        install, install_mode = read(root / 'install.json')
        installed = json.loads(install)
        if installed.get('runtime_files') != old_pins or installed.get('uid') != os.getuid():
            raise ValueError('predecessor-installation-mismatch')
        for name in ('processes.py', 'omarchy_commands.py', 'omarchy_runtime.py'):
            installed['runtime_files'][name] = digest(payload[name])
        flags_path = guest / '.config/chromium-flags.conf'
        flags, flags_mode = read(flags_path)
        lines = flags.decode().splitlines()
        indexes = [i for i, line in enumerate(lines) if line.startswith('--load-extension=')]
        if len(indexes) != 1:
            raise ValueError('chromium-extension-list-ambiguous')
        extension = guest / '.local/share/loopy-browser-performance'
        if extension.exists() or extension.is_symlink():
            raise ValueError('extension-path-already-exists')
        lines[indexes[0]] += ',/home/omarchy/.local/share/loopy-browser-performance'
        changed = {
            root / 'processes.py': (process, payload['processes.py'], process_mode),
            root / 'install.json': (install, json.dumps(installed, separators=(',', ':')).encode(), install_mode),
            prefix / 'bin/loopy-omarchy': (launcher, payload['omarchy_terminal.py'], launcher_mode),
            flags_path: (flags, ('\n'.join(lines) + '\n').encode(), flags_mode),
        }
        for name in ('omarchy_commands.py', 'omarchy_runtime.py'):
            before, mode = read(root / name)
            changed[root / name] = (before, payload[name], mode)
        backup = root / 'performance-predecessor-20261012'
        backup.mkdir(mode=0o700)
        row = {'schema': 1, 'phase': 'BACKUP', 'before': {}, 'after': {}, 'backups': {}}
        for index, (path, (before, after, mode)) in enumerate(changed.items()):
            name = f'{index}-{path.name}'
            with (backup / name).open('xb') as stream:
                stream.write(before)
            (backup / name).chmod(0o600)
            row['before'][str(path)] = digest(before)
            row['after'][str(path)] = digest(after)
            row['backups'][str(path)] = {'path': str(backup / name), 'mode': mode}
        atomic(journal, json.dumps(row, indent=2).encode(), 0o600)
        for path, (before, _, _) in changed.items():
            if read(path)[0] != before:
                raise ValueError('update-concurrent-change')
        extension.mkdir(mode=0o700)
        for name in ('manifest.json', 'prefer-h264.js'):
            atomic(extension / name, payload['browser-performance/' + name], 0o600)
            row['after'][str(extension / name)] = digest(payload['browser-performance/' + name])
        row['phase'] = 'UPDATING'
        atomic(journal, json.dumps(row, indent=2).encode(), 0o600)
        for path, (_, after, mode) in changed.items():
            atomic(path, after, mode)
        for target, sha in row['after'].items():
            if digest(read(Path(target))[0]) != sha:
                raise ValueError('update-verification-failed')
        row['phase'] = 'INSTALLED'
        atomic(journal, json.dumps(row, indent=2).encode(), 0o600)
        return {'status': 'INSTALLED', 'backup': str(backup), 'after': row['after']}
    finally:
        for fd in reversed(locks):
            os.close(fd)


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--sources', required=True, type=Path)
    a = p.parse_args()
    print(json.dumps(update(Path('/data/data/com.termux/files/home'),
                            Path('/data/data/com.termux/files/usr'), a.sources), indent=2))
