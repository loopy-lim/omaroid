#!/usr/bin/env python3
"""Real installed Hyprland and Android Surface proof in the exact owned full-image VM."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import uuid

import build_android
import build_native
from omarchy_catalog import checked_catalog
from proot_inputs import select_proot
from zstd_inputs import checked_inputs
from arch_profile_inputs import checked_inputs as profile_inputs
from cache_files_inputs import checked_inputs as cache_publication_inputs
from omarchy_input_inputs import checked_inputs as native_input_inputs
from omarchy_native_inputs import checked_inputs as native_component_inputs
import probe_android_omarchy_full as scope
from probe_android_omarchy_setup import SOURCES

ROOT, BASE, SERIAL = scope.ROOT, scope.BASE, scope.SERIAL
ORIGIN = BASE / 'full-06'
PACKAGE = scope.PREFIX + '.full04'


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def build(destination, original_session=False, semantic_actions=False, editing_actions=False, native_candidate=False):
    if destination.parent != BASE or not re.fullmatch(r'graphics-[0-9]{2}', destination.name):
        raise RuntimeError('Fresh graphics-NN in owned full-image scope required')
    if editing_actions and not (original_session and semantic_actions):
        raise RuntimeError('Original session and its semantic worker are required for editing')
    if native_candidate and not (original_session and semantic_actions and editing_actions):
        raise RuntimeError('Candidate compositor comparison requires the original editing path')
    destination.mkdir(); config = build_android.discover_tools()
    original = json.loads((ORIGIN / 'build-receipt.json').read_text())
    if original['package'] != PACKAGE:
        raise RuntimeError('Original full-image fixture identity mismatch')
    key = build_android.create_keystore((ROOT / original['keystore']).parent, config)
    decoder, decoder_sources = checked_inputs(ROOT)
    catalog = checked_catalog(ROOT, decoder)
    profile_provenance = profile_inputs(ROOT)
    input_provenance = native_input_inputs(ROOT)
    component_provenance = native_component_inputs(ROOT)
    cache_files, cache_file_sources = cache_publication_inputs(ROOT)
    if cache_files is None: raise RuntimeError('Actual same-UID no-replace publisher required')
    proot, proot_sources = select_proot(ROOT, ROOT / 'build/runtime/arm64-v8a/libproot.so')
    wayland = ROOT / 'build/native/arm64-v8a/libloopy_wayland.so'
    wayland_receipt = wayland.with_suffix('.receipt.json')
    receipt = json.loads(wayland_receipt.read_text())
    if receipt['sources_sha256'] != build_native.source_hashes() or receipt['sha256'] != digest(wayland):
        raise RuntimeError('Current actual Android native host source identity required')
    native = [decoder, proot, proot.with_name('libproot_loader.so'),
              ROOT / 'build/native/arm64-v8a/libloopy_runtime.so', wayland, cache_files]
    assets = destination / 'assets'; assets.mkdir()
    (assets / 'omarchy-runtime.properties').write_bytes((ROOT / 'android/assets/omarchy-runtime.properties').read_bytes())
    import shutil
    profile_bundle = ROOT / 'android/assets/arch-profile.tar.gz'
    shutil.copyfile(profile_bundle, assets / profile_bundle.name)
    bridge_assets = ROOT / 'android/assets/omarchy-bridge'
    shutil.copytree(bridge_assets, assets / bridge_assets.name)
    shutil.copytree(ROOT / 'android/assets/native-shell', assets / 'native-shell')
    shutil.copytree(ROOT / 'android/assets/omarchy-native', assets / 'omarchy-native')
    control_worker = ROOT / 'tests/android/omarchy-full/control-worker.py'
    (assets / control_worker.name).write_bytes(control_worker.read_bytes())
    editing_fixture = ROOT / 'tests/android/omarchy-full/editing.qml'
    (assets / editing_fixture.name).write_bytes(editing_fixture.read_bytes())
    candidate_inputs = []
    if native_candidate:
        reference = ROOT / 'build/deliverables/Omarchy-2026-10-07-arm64-output-orientation-reference'
        candidate = reference / 'Hyprland'
        if candidate.is_symlink() or digest(candidate) != '4491b2dbc8c6e15596ec05c4fbcefbaa2d97814e616dc619dd24be8be9662b92':
            raise RuntimeError('Exact separately preserved orientation compositor required')
        shutil.copyfile(candidate, assets / 'Hyprland-output-orientation')
        orientation = ROOT / 'native/omarchy/tests/orientation.qml'
        (assets / 'orientation.qml').write_text(orientation.read_text().replace('ShellRoot {',
            'ShellRoot {\n    Timer { interval: 30000; running: true; onTriggered: Qt.quit() }', 1))
        candidate_inputs = [candidate, reference / 'receipt.json', orientation]
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PACKAGE}">
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <application android:label="Owned actual Omarchy Surface proof" android:debuggable="true" android:allowBackup="false"
        android:theme="@android:style/Theme.Material.NoActionBar" android:extractNativeLibs="true">
        <activity android:name="dev.loopy.desktop.OmarchySurfaceFixture" android:exported="false" android:resizeableActivity="true"/>
    </application>
    <instrumentation android:name="dev.loopy.desktop.OmarchyHyprlandProbe" android:targetPackage="{PACKAGE}"/>
    </manifest>''')
    java_names = [*SOURCES, 'RuntimeSession.java', 'RuntimeKernelInfo.java', 'OmarchyNativeUpdate.java', 'OmarchyDesktopLaunch.java', 'OmarchyHome.java', 'TextFiles.java', 'HomeFilePublisher.java', 'OmarchySessionBridge.java', 'OmarchyAppLaunchFiles.java', 'OmarchyShellStartup.java', 'OmarchyFirstRun.java', 'RuntimeIdentity.java', 'RuntimeProfile.java', 'NativeShellProfile.java', 'HomeCompletionCache.java', 'CacheFilePublisher.java', 'RuntimeBackend.java', 'RuntimeResult.java', 'ProcessOutput.java',
                  'RootfsInstaller.java', 'TarArchive.java', 'HomeDirectory.java', 'RuntimeDns.java',
                  'SharedFilesProvider.java', 'NativeBridge.java']
    java_names += ['PointerRouter.java', 'KeyboardRouter.java', 'GestureRecognizer.java', 'InputSettings.java', 'EvdevKeys.java']
    java_names += ['DesktopCommands.java', 'GuestCommandErrors.java', 'ImeInputPolicy.java']
    java = [ROOT / 'android/src/dev/loopy/desktop' / name for name in java_names]
    java += [ROOT / 'tests/android/omarchy-full' / name for name in
             ('OmarchyHyprlandProbe.java', 'OmarchySurfaceFixture.java', 'OmarchySurfaceWitness.java',
              'OmarchyControlFixture.java', 'OmarchyShellFixture.java', 'OmarchyPointerFixture.java',
              'OmarchyOriginalConfigFixture.java', 'OmarchyPortableProfileFixture.java', 'OmarchySemanticFixture.java', 'OmarchyEditingFixture.java')]
    java.append(ROOT / 'tests/android/omarchy-full/OmarchyOrientationFixture.java')
    apk = destination / 'graphics.apk'
    build_android.compile_apk(config, manifest, java, destination / 'compile', apk, key, assets=assets, native=native)
    paths = set([*java, *native, *candidate_inputs, *decoder_sources, *proot_sources, *catalog, *profile_provenance, *input_provenance, *component_provenance, *cache_file_sources, manifest, wayland_receipt, control_worker, profile_bundle, editing_fixture,
                 Path(__file__), ROOT / 'tools/build_android.py', ROOT / 'tools/probe_android_omarchy_full.py',
                 *[ROOT / name for name in receipt['sources_sha256']], *[p for p in assets.rglob('*') if p.is_file()],
                 *[p for p in bridge_assets.rglob('*') if p.is_file()]])
    record = {'package': PACKAGE, 'serial': SERIAL, 'apk': str(apk.relative_to(ROOT)), 'apk_sha256': digest(apk),
              'sources': {str(path.relative_to(ROOT)): digest(path) for path in sorted(paths)},
              'physical_device': False, 'hardware_gpu': False, 'whole_omarchy_runtime': False,
              'full_image': True, 'original_session': original_session, 'keystore': original['keystore']}
    record['semantic_actions'] = semantic_actions
    record['editing_actions'] = editing_actions
    record['native_candidate'] = native_candidate
    (destination / 'build-receipt.json').write_text(json.dumps(record, indent=2) + '\n')
    frozen = destination / 'frozen-inputs'
    for path in paths:
        if path.stat().st_size <= 16 * 1024**2:
            copy = frozen / path.relative_to(ROOT); copy.parent.mkdir(parents=True, exist_ok=True); copy.write_bytes(path.read_bytes())
    print(json.dumps({'status': 'built-real-Android-Hyprland-probe', 'apk_sha256': record['apk_sha256']}), flush=True)


def verify(destination):
    record = json.loads((destination / 'build-receipt.json').read_text())
    if record['package'] != PACKAGE or record['serial'] != SERIAL or digest(ROOT / record['apk']) != record['apk_sha256']:
        raise RuntimeError('Owned graphics APK identity mismatch')
    for name, sha in record['sources'].items():
        if digest(ROOT / name) != sha:
            raise RuntimeError('Graphics execution input changed: ' + name)
    return record


def state():
    ready = 'files/omarchy-rootfs-1c4bcab5564c613a3dcc40b564d76183431c70b0c76af2ecad6a8bc5ae2ad66e/.loopy-ready'
    return {'app_uid': scope.adb('exec-out', 'run-as', PACKAGE, 'id', '-u').decode().strip(),
            'ready_marker': scope.adb('exec-out', 'run-as', PACKAGE, 'cat', ready).decode(),
            'home': scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/linux-home/keep-user-profile').decode()}


def installed_hash():
    paths = scope.adb('shell', 'pm', 'path', PACKAGE).decode().splitlines()
    if len(paths) != 1 or not paths[0].startswith('package:/data/app/'):
        raise RuntimeError('Exact owned installed base APK required')
    return hashlib.sha256(scope.adb('exec-out', 'cat', paths[0][8:])).hexdigest()


def install(destination, previous):
    scope.guard(); record = verify(destination)
    if (destination / 'installed.json').exists():
        raise RuntimeError('Earlier installation evidence preserved')
    previous = previous.resolve()
    if previous.parent != BASE:
        raise RuntimeError('Previous exact owned fixture required')
    old = json.loads((previous / 'build-receipt.json').read_text())
    expected = old.get('apk_sha256', old.get('apks', {}).get('probe.apk'))
    if old['package'] != PACKAGE or installed_hash() != expected:
        raise RuntimeError('Current installed fixture differs from prior authoritative proof')
    before = state()
    (destination / 'update.log').write_bytes(scope.adb('install', '-r', record['apk'], timeout=60))
    after = state()
    if before != after or installed_hash() != record['apk_sha256']:
        raise RuntimeError('Owned update did not preserve full image, UID or HOME')
    (destination / 'installed.json').write_text(json.dumps({'package': PACKAGE, 'serial': SERIAL,
        'apk_sha256': record['apk_sha256'], 'previous_apk_sha256': expected, 'before': before, 'after': after}, indent=2) + '\n')
    print(json.dumps({'status': 'updated-owned-graphics-fixture', 'app_uid': after['app_uid']}), flush=True)


def execute(destination):
    scope.guard(); record = verify(destination)
    installed = json.loads((destination / 'installed.json').read_text())
    if installed['apk_sha256'] != record['apk_sha256'] or installed_hash() != record['apk_sha256']:
        raise RuntimeError('Exact installed graphics APK required')
    if (destination / 'worker.json').exists():
        raise RuntimeError('Existing worker observation preserved; inspect the same live handle')
    probe_id = str(uuid.uuid4())
    command = [str(build_android.discover_tools()['sdk'] / 'platform-tools/adb'), '-s', SERIAL,
               'shell', 'am', 'instrument', '-w', '-e', 'probe_id', probe_id,
               '-e', 'original_session', str(record.get('original_session', False)).lower(),
               '-e', 'semantic_actions', str(record.get('semantic_actions', False)).lower(),
               '-e', 'editing_actions', str(record.get('editing_actions', False)).lower(),
               '-e', 'native_candidate', str(record.get('native_candidate', False)).lower(),
               PACKAGE + '/dev.loopy.desktop.OmarchyHyprlandProbe']
    with (destination / 'instrumentation.log').open('wb') as output:
        worker = subprocess.Popen(command, stdout=output, stderr=subprocess.STDOUT)
        (destination / 'worker.json').write_text(json.dumps({'host_pid': worker.pid, 'probe_id': probe_id, 'command': command,
            'started_at': datetime.now(timezone.utc).isoformat()}, indent=2) + '\n')
        prior = None
        while worker.poll() is None:
            time.sleep(3)
            raw = scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/hyprland-graphics-progress.json', optional=True)
            if raw:
                try:
                    progress = json.loads(raw)
                    if progress.get('probe_id') == probe_id and progress != prior:
                        print(json.dumps(progress), flush=True); prior = progress
                except json.JSONDecodeError: pass
        if worker.returncode:
            raise RuntimeError('Actual graphics instrumentation transport failed; exact log retained')
    report = json.loads(scope.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/hyprland-graphics-report.json'))
    if report.get('probe_id') != probe_id:
        raise RuntimeError('Actual report belongs to a different probe; prior evidence preserved')
    report.update({'serial': SERIAL, 'apk_sha256': record['apk_sha256'], 'sources': record['sources'],
                   'observed_at': datetime.now(timezone.utc).isoformat()})
    (destination / 'execution-receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({name: report[name] for name in ('status', 'app_uid', 'error', 'native_frames') if name in report}), flush=True)
    if report['status'] != 'passed':
        raise RuntimeError('Actual Android Hyprland/Surface path failed; source-bound failure retained')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['build', 'install', 'execute'])
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--previous-build', type=Path, default=ORIGIN)
    parser.add_argument('--original-session', action='store_true')
    parser.add_argument('--semantic-actions', action='store_true')
    parser.add_argument('--editing-actions', action='store_true')
    parser.add_argument('--native-candidate', action='store_true')
    args = parser.parse_args(); destination = args.build_dir.resolve()
    if destination.parent != BASE or not re.fullmatch(r'graphics-[0-9]{2}', destination.name):
        raise RuntimeError('Owned graphics-NN diagnostic directory required')
    if args.action == 'build': build(destination, args.original_session, args.semantic_actions, args.editing_actions, args.native_candidate)
    elif args.action == 'install': install(destination, args.previous_build)
    else: execute(destination)


if __name__ == '__main__':
    main()
