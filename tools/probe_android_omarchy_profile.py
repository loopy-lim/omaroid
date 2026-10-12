#!/usr/bin/env python3
"""Small instrumentation for the existing owned full-image app; never updates its base APK."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import time
import uuid

import build_android
import probe_android_omarchy_full as scope
import probe_android_omarchy_graphics as graphics
from cache_files_inputs import checked_inputs as cache_publication_inputs

ROOT, BASE, PACKAGE = scope.ROOT, scope.BASE, graphics.PACKAGE


def build(destination, origin, compile_profile, compile_completion, instrument_phases, fresh_cache):
    scope.guard()
    if destination.exists() or destination.parent != BASE or not re.fullmatch(r'profile-[0-9]{2}', destination.name):
        raise RuntimeError('Fresh owned profile-NN diagnostic required')
    if origin.parent != BASE or not re.fullmatch(r'graphics-[0-9]{2}', origin.name):
        raise RuntimeError('Exact owned graphics fixture required')
    target = graphics.verify(origin)
    execution = json.loads((origin / 'execution-receipt.json').read_text())
    portable = execution['portable_zsh_startup']
    if portable['exit_code'] != 0 or portable['timed_out']:
        raise RuntimeError('Real completed public zsh cache required; no user profile fallback')
    case = Path(execution['case_directory']).name
    if not re.fullmatch(r'g[0-9a-f]{8}', case):
        raise RuntimeError('Owned public case name required')
    destination.mkdir()
    package = scope.PREFIX + '.' + destination.name.replace('-', '')
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
    <application android:label="Owned portable profile timing" android:debuggable="true" android:allowBackup="false"/>
    <instrumentation android:name="dev.loopy.desktop.OmarchyProfileProbe" android:targetPackage="{PACKAGE}"/>
    </manifest>''')
    java = sorted((ROOT / 'android/src').rglob('*.java'))
    java.append(ROOT / 'tests/android/omarchy-full/OmarchyProfileProbe.java')
    java.append(ROOT / 'tests/android/omarchy-full/OmarchyCacheCollisionFixture.java')
    cache_files, cache_inputs = cache_publication_inputs(ROOT)
    if cache_files is None: raise RuntimeError('Current native no-replace publisher required')
    config = build_android.discover_tools()
    key = build_android.create_keystore((ROOT / target['keystore']).parent, config)
    apk = destination / 'profile.apk'
    build_android.compile_apk(config, manifest, java, destination / 'compile', apk, key, native=[cache_files])
    inputs = [*java, *cache_inputs, cache_files, manifest, Path(__file__), ROOT / 'tools/build_android.py']
    record = {'package': package, 'target_package': PACKAGE, 'target_apk_sha256': target['apk_sha256'],
              'target_build': str(origin.relative_to(ROOT)), 'serial': scope.SERIAL, 'public_case': case,
              'compile_profile': compile_profile,
              'compile_completion': compile_completion, 'instrument_phases': instrument_phases,
              'fresh_cache': fresh_cache,
              'apk': str(apk.relative_to(ROOT)), 'apk_sha256': graphics.digest(apk),
              'sources': {str(p.relative_to(ROOT)): graphics.digest(p) for p in inputs},
              'updates_target_base_apk': False, 'imports_user_home': False}
    (destination / 'build-receipt.json').write_text(json.dumps(record, indent=2) + '\n')
    for path in inputs:
        saved = destination / 'frozen-inputs' / path.relative_to(ROOT)
        saved.parent.mkdir(parents=True, exist_ok=True); saved.write_bytes(path.read_bytes())
    print(json.dumps({'status': 'built-small-profile-instrumentation', 'apk_bytes': apk.stat().st_size}), flush=True)


def execute(destination):
    scope.guard()
    record = json.loads((destination / 'build-receipt.json').read_text())
    if record['target_package'] != PACKAGE or record['serial'] != scope.SERIAL:
        raise RuntimeError('Owned target identity required')
    if (destination / 'worker.json').exists():
        raise RuntimeError('Preserve and observe the same worker handle')
    for name, sha in record['sources'].items():
        if graphics.digest(ROOT / name) != sha:
            raise RuntimeError('Profile input changed: ' + name)
    apk = ROOT / record['apk']
    if graphics.digest(apk) != record['apk_sha256']:
        raise RuntimeError('Instrumentation APK identity changed')
    installed = scope.adb('shell', 'pm', 'path', PACKAGE).decode().strip()
    if not installed.startswith('package:/data/app/') or '\n' in installed:
        raise RuntimeError('Single exact target APK required')
    target_hash = scope.adb('shell', 'sha256sum', installed[8:]).decode().split()[0]
    if target_hash != record['target_apk_sha256']:
        raise RuntimeError('Target APK differs from measured cold profile')
    before = graphics.state()
    if scope.adb('shell', 'pm', 'path', record['package'], optional=True).strip():
        raise RuntimeError('Fresh instrumentation identity required; existing app preserved')
    (destination / 'install.log').write_bytes(scope.adb('install', str(apk), timeout=60))
    probe_id = str(uuid.uuid4())
    command = [str(build_android.discover_tools()['sdk'] / 'platform-tools/adb'), '-s', scope.SERIAL,
               'shell', 'am', 'instrument', '-w', '-e', 'probe_id', probe_id, '-e', 'public_case', record['public_case'],
               '-e', 'compile_profile', str(record['compile_profile']).lower(),
               '-e', 'compile_completion', str(record['compile_completion']).lower(),
               '-e', 'instrument_phases', str(record['instrument_phases']).lower(),
               '-e', 'fresh_cache', str(record['fresh_cache']).lower(),
               record['package'] + '/dev.loopy.desktop.OmarchyProfileProbe']
    with (destination / 'instrumentation.log').open('wb') as output:
        worker = subprocess.Popen(command, stdout=output, stderr=subprocess.STDOUT)
        (destination / 'worker.json').write_text(json.dumps({'host_pid': worker.pid, 'probe_id': probe_id,
            'command': command, 'started_at': datetime.now(timezone.utc).isoformat()}, indent=2) + '\n')
        previous = None
        while worker.poll() is None:
            time.sleep(3)
            raw = scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/profile-probe-progress.json', optional=True)
            if raw:
                try:
                    progress = json.loads(raw)
                    if progress.get('probe_id') == probe_id and progress != previous:
                        print(json.dumps(progress), flush=True); previous = progress
                except json.JSONDecodeError:
                    pass
        if worker.returncode:
            raise RuntimeError('Native instrumentation transport failed; exact log preserved')
    report = json.loads(scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/profile-probe-report.json'))
    if report.get('probe_id') != probe_id:
        raise RuntimeError('Actual report belongs to another worker')
    after = graphics.state()
    report.update({'apk_sha256': record['apk_sha256'], 'target_apk_sha256': target_hash,
                   'before': before, 'after': after, 'sources': record['sources'],
                   'observed_at': datetime.now(timezone.utc).isoformat()})
    (destination / 'execution-receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    if before != after:
        raise RuntimeError('Public HOME, complete image or Android UID changed')
    print(json.dumps({k: report[k] for k in ('status', 'runs', 'error') if k in report}), flush=True)
    if report['status'] != 'passed':
        raise RuntimeError('Actual profile startup failed or exceeded diagnostic budget; receipt preserved')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('build', 'execute'))
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--origin', type=Path, default=BASE / 'graphics-20')
    parser.add_argument('--compile-profile', action='store_true')
    parser.add_argument('--compile-completion', action='store_true')
    parser.add_argument('--plain-profile', action='store_true')
    parser.add_argument('--fresh-cache', action='store_true')
    args = parser.parse_args(); destination = args.build_dir.resolve()
    if destination.parent != BASE or not re.fullmatch(r'profile-[0-9]{2}', destination.name):
        parser.error('Owned profile-NN scope required')
    if args.action == 'build': build(destination, args.origin.resolve(), args.compile_profile,
                                   args.compile_completion, not args.plain_profile, args.fresh_cache)
    else: execute(destination)


if __name__ == '__main__':
    main()
