"""Recover only inode-pinned resources of a provably earlier kernel boot.

This is not a process reaper. Same-boot supervisor loss remains refused; a
different authenticated kernel boot proves old kernel processes cannot survive.
No signal, service configuration, guest command, or container removal is used.
Unrecorded leftovers from guest apps are moved to an owned quarantine directory
before cleanup — recorded-but-replaced inodes still refuse (user-data preserve).
"""
import errno
import json
import os
from pathlib import Path
import stat
import uuid

from processes import identity, same_identity
from omarchy_resources import (MAX_RUNTIME_BYTES, ResourceFailure, control_entry, inventory, location,
                               parents, row, same_runtime_entry, scan_inventory)

BOOT_ID = Path('/proc/sys/kernel/random/boot_id')


class BootFailure(ResourceFailure):
    pass


def owned_relatives(value):
    """Relative paths and their ancestors that the previous session recorded."""
    owned = {'.', 'owner.json'}
    for key in ('directories', 'regularResources', 'fifoResources'):
        ledger = value.get(key) or {}
        if not isinstance(ledger, dict):
            raise BootFailure('boot-regular-ledger')
        for relative in ledger:
            if not isinstance(relative, str) or relative in ('', '.', 'owner.json'):
                if relative in ('.', 'owner.json'):
                    continue
                raise BootFailure('boot-regular-ledger')
            owned.add(relative)
            parent = Path(relative).parent
            while str(parent) not in ('.', ''):
                owned.add(str(parent))
                parent = parent.parent
    resources = value.get('resources') or {}
    if not isinstance(resources, dict):
        raise BootFailure('boot-regular-ledger')
    for name in resources:
        if isinstance(name, str) and name.startswith('runtime:'):
            relative = name[len('runtime:'):]
            owned.add(relative)
            parent = Path(relative).parent
            while str(parent) not in ('.', ''):
                owned.add(str(parent))
                parent = parent.parent
    return owned


def quarantine_unrecorded(runtime, value, *, retired=False):
    short = Path(runtime.short)
    owned = owned_relatives(value)
    found, size = scan_inventory(short, value['runtime'], isolate_apps=value.get('appStorage') == 'session')
    regulars = value.get('regularResources', {})
    fifos = value.get('fifoResources', {})
    movers = []
    for relative, entry in found.items():
        if relative == 'owner.json':
            continue
        expected = value.get('resources', {}).get('runtime:' + relative)
        parent = value.get('directories', {}).get(relative)
        if expected is not None and not same_runtime_entry(expected, entry):
            raise ResourceFailure('resource-replaced')
        if parent is not None and (parent != entry[:3] or not stat.S_ISDIR(entry[3])):
            raise ResourceFailure('runtime-parent-changed')
        saved = regulars.get(relative) or fifos.get(relative)
        if relative not in owned or size > MAX_RUNTIME_BYTES and regulars.get(relative) == entry:
            movers.append(relative)
        elif retired and saved and saved != entry and not control_entry(relative) \
                and (stat.S_ISREG(entry[3]) or stat.S_ISFIFO(entry[3])):
            movers.append(relative)
    if 'app-tmp' in movers and found['app-tmp'][:3] == value.get('appTemp') and stat.S_ISDIR(found['app-tmp'][3]):
        path = short / 'app-tmp'
        if row(short)[:3] != value['runtime'] or row(path) != found['app-tmp']:
            raise BootFailure('boot-witness-changed')
        try:
            path.rmdir()
            movers.remove('app-tmp')
        except OSError as error:
            if error.errno not in (errno.ENOTEMPTY, errno.EEXIST):
                raise
    if not movers:
        return None
    # Shallowest first: moving an unrecorded top-level tree takes its children with it.
    movers.sort(key=lambda relative: (relative.count('/'), relative))
    prefix = '.exit-quarantine-' if retired else '.boot-quarantine-'
    quarantine = Path(runtime.root) / (prefix + uuid.uuid4().hex)
    quarantine.mkdir(mode=0o700)
    moved = []
    for relative in movers:
        source = short / relative
        if not os.path.lexists(source):
            continue
        if any(relative == prefix or relative.startswith(prefix + '/') for prefix in moved):
            continue
        destination = quarantine / relative
        destination.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
        if os.path.lexists(destination):
            raise BootFailure('boot-quarantine-collision')
        if source.parent != short:
            parents(short, runtime.prefix, value, source)
        if row(short)[:3] != value['runtime'] or row(source) != found[relative]:
            raise BootFailure('boot-witness-changed')
        source.rename(destination)
        moved.append(relative)
    if not moved:
        quarantine.rmdir()
        return None
    if retired or len(json.dumps(moved)) > 8192:
        return {'directory': quarantine.name, 'movedCount': len(moved)}
    return {'directory': quarantine.name, 'moved': moved}


def canonical(value):
    try:
        if not isinstance(value, str) or len(value) != 36 or str(uuid.UUID(value)) != value:
            raise ValueError()
    except (ValueError, AttributeError, TypeError):
        raise BootFailure('boot-id-invalid') from None
    return value


def current_boot_id(path=BOOT_ID):
    descriptor = None
    try:
        before = Path(path).lstat()
        if not stat.S_ISREG(before.st_mode):
            raise BootFailure('boot-id-invalid')
        descriptor = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC)
        opened = os.fstat(descriptor)
        if (before.st_dev, before.st_ino, before.st_mode) != \
                (opened.st_dev, opened.st_ino, opened.st_mode):
            raise BootFailure('boot-id-changed')
        raw = os.read(descriptor, 65)
        text = raw.decode('ascii')
        value = canonical(text[:-1] if text.endswith('\n') else text)
        after = Path(path).lstat()
        if (before.st_dev, before.st_ino, before.st_mode) != \
                (after.st_dev, after.st_ino, after.st_mode):
            raise BootFailure('boot-id-changed')
        return value
    except BootFailure:
        raise
    except (OSError, UnicodeError):
        raise BootFailure('boot-id-unavailable') from None
    finally:
        if descriptor is not None:
            os.close(descriptor)


def remounted_state(value, root):
    previous = value.get('root')
    if not isinstance(previous, list) or len(previous) != 3 or previous[1:] != root[1:] \
            or previous[0] == root[0] or 'bootId' not in value:
        return value
    if canonical(value['bootId']) == current_boot_id():
        return value

    def mapped(entry, length):
        if not isinstance(entry, list) or len(entry) != length or entry[0] != previous[0] \
                or entry[2] != os.getuid() or any(type(n) is not int or n < 0 for n in entry):
            raise BootFailure('boot-device-witness')
        return [root[0], *entry[1:]]

    result = dict(value, markerDevice=value.get('markerDevice', previous[0]))
    for key in ('root', 'runtime', 'session', 'appTemp'):
        if key in value:
            result[key] = mapped(value[key], 3)
    for key in ('directories', 'x_directories', 'resources', 'regularResources', 'fifoResources'):
        if key in value:
            length = 3 if key in ('directories', 'x_directories') else 4
            result[key] = {k: mapped(v, length) for k, v in value[key].items()}
    return result


def process_collision(value):
    records = [*value.get('processes', [])]
    if value.get('hyprland') is not None:
        records.append(value['hyprland'])
    for record in records:
        if not isinstance(record, dict) or type(record.get('pid')) is not int or record['pid'] < 2 \
                or record.get('uid') != os.getuid():
            raise BootFailure('boot-process-invalid')
        try:
            current = identity(record['pid'], strict=True)
        except (OSError, ValueError):
            raise BootFailure('boot-process-unverified') from None
        if current is not None and same_identity(record, current):
            raise BootFailure('boot-process-collision')


def regular_witness(runtime, value):
    ledger = value.get('regularResources', {})
    if not isinstance(ledger, dict) or len(ledger) > 256:
        raise BootFailure('boot-regular-ledger')
    for relative, expected in ledger.items():
        if relative == 'owner.json' or not isinstance(relative, str) \
                or not isinstance(expected, list) or len(expected) != 4 \
                or any(type(item) is not int or item < 0 for item in expected) \
                or expected[1] == 0 or expected[2] != os.getuid() or not stat.S_ISREG(expected[3]):
            raise BootFailure('boot-regular-ledger')
        location(runtime.short, runtime.prefix, value['display'], 'runtime:' + relative)
    found = inventory(runtime.short)
    for relative, current in found.items():
        if stat.S_ISREG(current[3]) and relative != 'owner.json' and ledger.get(relative) != current:
            raise BootFailure('boot-regular-unrecorded')


def prepare_start(runtime, boot_path=BOOT_ID):
    current = current_boot_id(boot_path)
    previous = runtime.state()  # Exact root/session/runtime inode and owner marker, never adoption.
    if previous is None:
        return current
    legacy = 'bootId' not in previous
    if legacy:
        if previous.get('phase') != 'stopped' or previous.get('terminationConfirmed') is not True:
            raise BootFailure('boot-legacy-cleanup-unconfirmed')
    else:
        old = canonical(previous['bootId'])
        if old == current:
            return current  # Existing start/stop code retains same-boot lost-anchor refusal.
    runtime.installed()
    process_collision(previous)
    quarantine = quarantine_unrecorded(runtime, previous)
    if runtime.state() != previous or current_boot_id(boot_path) != current:
        raise BootFailure('boot-witness-changed')
    regular_witness(runtime, previous)
    if runtime.state() != previous or current_boot_id(boot_path) != current:
        raise BootFailure('boot-witness-changed')
    # The existing cleanup validates the complete socket/link/parent removal set
    # before mutation. Different boot substitutes only for old-process ECHILD;
    # regular files have the additional exact ledger preflight above.
    runtime.clear_runtime(dict(previous, _bootRegularWitness=True))
    if runtime.state() != previous or current_boot_id(boot_path) != current:
        raise BootFailure('boot-witness-changed')
    # Match supervise cleanup: empty processes with leftover peer stamps make
    # Runtime.state() refuse android/audio identity and block every later start.
    published = dict(previous, phase='stopped', terminationConfirmed=True,
                     processes=[], hyprland=None, audioProcess=None, androidProcess=None,
                     bootId=current,
                     terminationEvidence='legacy-clean-stop' if legacy else 'previous-boot')
    if quarantine is not None:
        published['bootQuarantine'] = quarantine
    runtime.publish(published)
    return current
