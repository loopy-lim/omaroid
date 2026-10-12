#!/usr/bin/env python3
"""Add native Remmina from both already pinned Alpine indexes, preserving the lock."""
import hashlib
import io
import json
import os
from pathlib import Path
import sys
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
from tools import prepare_desktop as desktop, prepare_guest as guest
from tools.fetch_runtime import RejectRedirects


def plan_extension(workspace=ROOT, requested=('remmina',)):
    lock = desktop.load_desktop_lock(workspace / 'third_party/desktop.lock.json')
    records, repositories = [], {}
    for repository in ('main', 'community'):
        pinned = next(item for item in lock['indexes'] if '/' + repository + '/' in item['url'])
        path = workspace / f'build/guest/indexes/{repository}-APKINDEX.tar.gz'
        if path.is_symlink():
            raise guest.GuestError('Pinned index cannot be a symlink')
        data = path.read_bytes()
        if len(data) != pinned['size_bytes'] or hashlib.sha256(data).hexdigest() != pinned['sha256']:
            raise guest.GuestError('Cached index differs from the existing fixed index: ' + repository)
        with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
            entry = archive.getmember('APKINDEX')
            if not entry.isfile() or entry.size > 16 * 1024 * 1024:
                raise guest.GuestError('Pinned index payload is invalid')
            items = guest.parse_records(archive.extractfile(entry).read().decode())
        for item in items:
            repositories[item['P']] = repository
        records.extend(items)
    installed = [guest.package_record(p) for p in lock['packages']]
    installed += [{'P': p['name'], 'V': p['version'], 'p': ' '.join(p['provides'])} for p in lock['base_packages']]
    return lock, desktop.resolve_desktop(records, installed, requested), repositories


def extend(workspace=ROOT, requested=('remmina',)):
    path = workspace / 'third_party/desktop.lock.json'
    original = path.read_bytes()
    lock, added, repositories = plan_extension(workspace, requested)
    cache = workspace / 'build/desktop/packages'
    cache.mkdir(parents=True, exist_ok=True)
    if cache.is_symlink():
        raise guest.GuestError('Package cache cannot be a symlink')
    packages = []
    for item in added:
        repository = repositories[item['P']]
        package = {'name': item['P'], 'version': item['V'], 'repository': repository,
                   'architecture': item['A'], 'index_architecture': 'aarch64',
                   'size_bytes': int(item['S']), 'installed_size_bytes': int(item['I']),
                   'apk_checksum': item['C'], 'license': item['L'], 'origin': item['o'],
                   'source_commit': item['c'], 'upstream': item['U'],
                   'dependencies': item.get('D', '').split(), 'provides': item.get('p', '').split()}
        package['url'] = f"{guest.APK_BASE}{repository}/aarch64/{item['P']}-{item['V']}.apk"
        package['source'] = f"https://gitlab.alpinelinux.org/alpine/aports/-/blob/{item['c']}/{repository}/{item['o']}/APKBUILD"
        destination = cache / f"{item['P']}-{item['V']}.apk"
        if destination.is_symlink():
            raise guest.GuestError('Cached package cannot be a symlink')
        if destination.exists():
            data = destination.read_bytes()
        else:
            with urllib.request.build_opener(RejectRedirects()).open(package['url'], timeout=30) as response:
                if response.geturl() != package['url']:
                    raise guest.GuestError('Download escaped the fixed HTTPS URL')
                data = response.read(package['size_bytes'] + 1)
        package['sha256'] = hashlib.sha256(data).hexdigest()
        try:
            guest.verify_apk(data, package, max_compressed=desktop.MAX_COMPRESSED, max_tar=desktop.MAX_ARCHIVE)
        except guest.GuestError as failure:
            # A noarch APK can appear as aarch64 in the repository index. The
            # same pinned Q1 control member must still authenticate its identity.
            if str(failure) != 'APK arch mismatch: ' + package['name'] or package['architecture'] != 'aarch64':
                raise
            package['index_package_architecture'] = package['architecture']
            package['architecture'] = 'noarch'
            guest.verify_apk(data, package, max_compressed=desktop.MAX_COMPRESSED, max_tar=desktop.MAX_ARCHIVE)
        if not destination.exists():
            with destination.open('xb') as output:
                output.write(data)
        packages.append(package)
    candidate = dict(lock, packages=sorted(lock['packages'] + packages, key=lambda p: p['name']),
                     requested=list(dict.fromkeys(lock['requested'] + list(requested))))
    base = [{'P': p['name'], 'V': p['version'], 'p': ' '.join(p['provides'])} for p in lock['base_packages']]
    resolved = desktop.resolve_desktop([guest.package_record(p) for p in candidate['packages']], base, candidate['requested'])
    if {p['P'] for p in resolved} != {p['name'] for p in candidate['packages']}:
        raise guest.GuestError('Extended lock differs from the complete dependency closure')
    updated = (json.dumps(candidate, indent=2, sort_keys=True) + '\n').encode()
    desktop.load_desktop_lock(content=updated)
    if path.read_bytes() != original:
        raise guest.GuestError('Desktop lock changed during preparation')
    temporary = None
    try:
        if updated != original:
            with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as output:
                temporary = Path(output.name)
                output.write(updated)
                output.flush()
                os.fsync(output.fileno())
            os.replace(temporary, path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    return {'schema_version': 1, 'previous_lock_sha256': hashlib.sha256(original).hexdigest(),
            'desktop_lock_sha256': hashlib.sha256(updated).hexdigest(), 'indexes': lock['indexes'],
            'added_packages': packages, 'package_count': len(candidate['packages']),
            'package_scripts_executed': False, 'integrity': 'pinned index SHA/size, APK Q1 and datahash; RSA not independently verified'}


if __name__ == '__main__':
    result = extend()
    destination = ROOT / 'build/diagnostics/remote-desktop-lock/receipt.json'
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open('x') as output:
        json.dump(result, output, indent=2)
        output.write('\n')
    print(json.dumps({k: v for k, v in result.items() if k != 'added_packages'}, indent=2))
