#!/usr/bin/env python3
"""Complete original HOME migration in the existing owned full-image app, preserving its data."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import uuid

import build_android
from arch_profile_inputs import checked_inputs as profile_inputs
from cache_files_inputs import checked_inputs as publication_inputs
from omarchy_catalog import checked_catalog
from proot_inputs import select_proot
from zstd_inputs import checked_inputs as decoder_inputs
import probe_android_omarchy_full as scope
import probe_android_omarchy_graphics as graphics

ROOT, BASE, PACKAGE = scope.ROOT, scope.BASE, graphics.PACKAGE


def build(destination):
    scope.guard(); destination.mkdir()
    config = build_android.discover_tools()
    original = json.loads((BASE / 'full-06/build-receipt.json').read_text())
    key = build_android.create_keystore((ROOT / original['keystore']).parent, config)
    decoder, decoder_sources = decoder_inputs(ROOT)
    catalog = checked_catalog(ROOT, decoder)
    publication, publication_sources = publication_inputs(ROOT)
    if publication is None: raise RuntimeError('Current HOME no-replace JNI required')
    proot, proot_sources = select_proot(ROOT, ROOT / 'build/runtime/arm64-v8a/libproot.so')
    native = [decoder, proot, proot.with_name('libproot_loader.so'),
              ROOT / 'build/native/arm64-v8a/libloopy_runtime.so', publication]
    assets = destination / 'assets'; assets.mkdir()
    profile = ROOT / 'android/assets/arch-profile.tar.gz'
    shutil.copyfile(profile, assets / profile.name)
    shutil.copyfile(ROOT / 'android/assets/omarchy-runtime.properties', assets / 'omarchy-runtime.properties')
    bridge_assets = ROOT / 'android/assets/omarchy-bridge'
    shutil.copytree(bridge_assets, assets / bridge_assets.name)
    shutil.copytree(ROOT / 'android/assets/native-shell', assets / 'native-shell')
    manifest_image = scope.BUNDLE / 'manifest.json'
    files = json.loads(manifest_image.read_text())['files']; inventory = {}
    for prefix, target in [('etc/skel/', ''), ('usr/share/omarchy/config/', '.config/')]:
        for name, item in files.items():
            if name.startswith(prefix):
                inventory.setdefault(target + name[len(prefix):], {k: v for k, v in item.items()
                    if k in ('kind', 'sha256', 'mode', 'size', 'link')})
    (assets / 'home-template.json').write_text(json.dumps(inventory, sort_keys=True))
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PACKAGE}">
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <application android:label="Owned complete original HOME proof" android:debuggable="true"
        android:allowBackup="false" android:extractNativeLibs="true"/>
    <instrumentation android:name="dev.loopy.desktop.OmarchyHomeProbe" android:targetPackage="{PACKAGE}"/>
    </manifest>''')
    java = sorted((ROOT / 'android/src').rglob('*.java'))
    java.append(ROOT / 'tests/android/omarchy-full/OmarchyHomeProbe.java')
    apk = destination / 'home.apk'
    build_android.compile_apk(config, manifest, java, destination / 'compile', apk, key, assets=assets, native=native)
    inputs = set([*java, *native, *decoder_sources, *catalog, *publication_sources, *proot_sources,
                  *profile_inputs(ROOT), manifest_image, manifest, profile,
                  *[p for p in assets.rglob('*') if p.is_file()], *[p for p in bridge_assets.rglob('*') if p.is_file()], Path(__file__),
                  ROOT / 'tools/build_android.py', ROOT / 'tools/probe_android_omarchy_full.py',
                  ROOT / 'tools/probe_android_omarchy_graphics.py'])
    record = {'package': PACKAGE, 'serial': scope.SERIAL, 'apk': str(apk.relative_to(ROOT)),
              'apk_sha256': graphics.digest(apk), 'apk_bytes': apk.stat().st_size,
              'original_home_template_entries': len(inventory),
              'keystore': original['keystore'], 'sources': {str(p.relative_to(ROOT)): graphics.digest(p) for p in sorted(inputs)},
              'physical_device': False, 'whole_omarchy_runtime': False, 'production_ui_activation': False}
    (destination / 'build-receipt.json').write_text(json.dumps(record, indent=2) + '\n')
    for path in inputs:
        if path.stat().st_size <= 16 * 1024**2:
            saved = destination / 'frozen-inputs' / path.relative_to(ROOT)
            saved.parent.mkdir(parents=True, exist_ok=True); saved.write_bytes(path.read_bytes())
    print(json.dumps({'status': 'built-complete-home-probe', 'apk_bytes': record['apk_bytes']}), flush=True)


def verify(destination):
    record = json.loads((destination / 'build-receipt.json').read_text())
    if record['package'] != PACKAGE or record['serial'] != scope.SERIAL or graphics.digest(ROOT / record['apk']) != record['apk_sha256']:
        raise RuntimeError('Exact owned HOME APK required')
    for name, sha in record['sources'].items():
        if graphics.digest(ROOT / name) != sha: raise RuntimeError('HOME probe input changed: ' + name)
    return record


def install(destination, previous):
    scope.guard(); record = verify(destination)
    if (destination / 'installed.json').exists(): raise RuntimeError('Earlier installation preserved')
    if previous.parent != BASE or not re.fullmatch(r'(graphics|home)-[0-9]{2}', previous.name):
        raise RuntimeError('Exact previous owned fixture required')
    old = json.loads((previous / 'build-receipt.json').read_text())
    if old['package'] != PACKAGE or graphics.installed_hash() != old['apk_sha256']:
        raise RuntimeError('Installed base differs from the exact previous receipt')
    before = graphics.state()
    (destination / 'update.log').write_bytes(scope.adb('install', '-r', record['apk'], timeout=60))
    after = graphics.state()
    if before != after or graphics.installed_hash() != record['apk_sha256']:
        raise RuntimeError('Owned update did not preserve complete image, HOME or UID')
    (destination / 'installed.json').write_text(json.dumps({'package': PACKAGE, 'serial': scope.SERIAL,
        'apk_sha256': record['apk_sha256'], 'previous_apk_sha256': old['apk_sha256'],
        'before': before, 'after': after}, indent=2) + '\n')
    print(json.dumps({'status': 'updated-owned-home-fixture', 'app_uid': after['app_uid']}), flush=True)


def execute(destination, continuation=None):
    scope.guard(); record = verify(destination)
    installed = json.loads((destination / 'installed.json').read_text())
    if installed['apk_sha256'] != record['apk_sha256'] or graphics.installed_hash() != record['apk_sha256']:
        raise RuntimeError('Exact installed HOME probe required')
    if (destination / 'worker.json').exists(): raise RuntimeError('Existing worker retained; inspect its same handle')
    before = graphics.state(); probe_id = str(uuid.uuid4())
    command = [str(build_android.discover_tools()['sdk'] / 'platform-tools/adb'), '-s', scope.SERIAL,
        'shell', 'am', 'instrument', '-w', '-e', 'probe_id', probe_id]
    if continuation is not None:
        if continuation.parent != BASE or not re.fullmatch(r'home-[0-9]{2}', continuation.name):
            raise RuntimeError('Exact earlier owned HOME receipt required')
        prior = json.loads((continuation / 'execution-receipt.json').read_text())
        prior_build = json.loads((continuation / 'build-receipt.json').read_text())
        if prior_build['package'] != PACKAGE or prior['app_uid'] != 10228 or prior['status'] != 'failed' \
                or prior['error'] != 'java.lang.AssertionError: original HOME directory differs: .config' \
                or prior['first_run']['stdout'] != 'LOOPY_SEPARATE_HOME_READY\n' \
                or prior['apk_sha256'] != prior_build['apk_sha256'] or prior['before'] != prior['after']:
            raise RuntimeError('Only the retained template-type assertion can continue without resetting HOME')
        command += ['-e', 'created_home_probe_id', prior['probe_id']]
    command.append(PACKAGE + '/dev.loopy.desktop.OmarchyHomeProbe')
    with (destination / 'instrumentation.log').open('wb') as output:
        worker = subprocess.Popen(command, stdout=output, stderr=subprocess.STDOUT)
        (destination / 'worker.json').write_text(json.dumps({'host_pid': worker.pid, 'probe_id': probe_id,
            'command': command, 'started_at': datetime.now(timezone.utc).isoformat()}, indent=2) + '\n')
        prior = None
        while worker.poll() is None:
            time.sleep(3)
            raw = scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/home-probe-progress.json', optional=True)
            if raw:
                try:
                    progress = json.loads(raw)
                    if progress.get('probe_id') == probe_id and progress != prior:
                        print(json.dumps(progress), flush=True); prior = progress
                except json.JSONDecodeError: pass
        if worker.returncode: raise RuntimeError('Instrumentation transport failed; exact log retained')
    report = json.loads(scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/home-probe-report.json'))
    if report.get('probe_id') != probe_id: raise RuntimeError('Actual report belongs to another worker')
    after = graphics.state()
    report.update({'apk_sha256': record['apk_sha256'], 'sources': record['sources'], 'before': before, 'after': after,
                   'observed_at': datetime.now(timezone.utc).isoformat()})
    (destination / 'execution-receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    if before != after: raise RuntimeError('Previous HOME, full image or UID changed; receipt retained')
    print(json.dumps({k: report[k] for k in ('status', 'error', 'original_template', 'first_run', 'shell_runs') if k in report}), flush=True)
    if report['status'] != 'passed': raise RuntimeError('Actual selected HOME failed; source-bound result retained')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('build', 'install', 'execute'))
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--previous', type=Path, default=BASE / 'graphics-24')
    parser.add_argument('--continue-home-from', type=Path)
    args = parser.parse_args(); destination = args.build_dir.resolve()
    if destination.parent != BASE or not re.fullmatch(r'home-[0-9]{2}', destination.name):
        parser.error('Owned home-NN directory required')
    if args.action == 'build': build(destination)
    elif args.action == 'install': install(destination, args.previous.resolve())
    else: execute(destination, args.continue_home_from.resolve() if args.continue_home_from else None)


if __name__ == '__main__': main()
