#!/usr/bin/env python3
"""Drive an owned real DocumentsUI picker with a separate public provider APK."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time

import build_android
import probe_android_omarchy_setup as setup
from omarchy_catalog import encode_catalog
from zstd_inputs import checked_inputs

ROOT, BASE, SERIAL = setup.ROOT, setup.BASE, setup.SERIAL
SCOPE = 'dev.loopy.desktop.omarchyvalidation'


def build(destination, mode):
    if not re.fullmatch(r'picker-[0-9]{2}', destination.name):
        raise RuntimeError('Use a fresh owned picker-NN directory')
    destination.mkdir()
    suffix = destination.name.replace('-', '')
    package, provider = SCOPE + '.' + suffix, SCOPE + '.documents.' + suffix
    authority = provider + '.fixture'
    config = build_android.discover_tools(); key = build_android.create_keystore(destination, config)
    assets = destination / 'assets'; assets.mkdir()
    image, path = setup.fixture(); sha = hashlib.sha256(image).hexdigest()
    (assets / 'fixture.tar.zst').write_bytes(image)
    (assets / 'provider-authority.txt').write_text(authority + '\n')
    (assets / 'grant-mode.txt').write_text(mode + '\n')
    (assets / 'omarchy-runtime.properties').write_bytes(encode_catalog({
        'schema': '1', 'id': 'omarchy-' + sha[:16], 'name': 'External public document fixture ONLY',
        'release': 'fixture', 'architecture': 'arm64-v8a', 'format': 'zstd-pax',
        'omarchy_commit': '0' * 40, 'archive_sha256': sha, 'archive_bytes': len(image),
        'materialized_bytes': 22, 'entries': 3, 'packages': 921, 'original_requests': 158}))
    header = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="'
    source = ROOT / 'tests/android/omarchy-documents'
    provider_manifest = destination / 'ProviderManifest.xml'
    provider_manifest.write_text(header + provider + f'''">
    <application android:label="Owned public Documents fixture" android:allowBackup="false" android:debuggable="true">
        <provider android:name="dev.loopy.desktop.OmarchyDocumentsFixture" android:authorities="{authority}"
            android:exported="true" android:grantUriPermissions="true" android:permission="android.permission.MANAGE_DOCUMENTS">
            <intent-filter><action android:name="android.content.action.DOCUMENTS_PROVIDER"/></intent-filter>
        </provider>
    </application></manifest>''')
    provider_apk = destination / 'provider.apk'
    provider_sources = [source / 'OmarchyDocumentsFixture.java']
    build_android.compile_apk(config, provider_manifest, provider_sources, destination / 'provider-compile',
                              provider_apk, key, assets=assets)
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(header + package + f'''">
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
    <application android:label="Owned native picker fixture" android:debuggable="true" android:allowBackup="false"
        android:theme="@android:style/Theme.Material.NoActionBar" android:extractNativeLibs="true">
        <activity android:name="dev.loopy.desktop.OmarchySetupActivity" android:exported="false" android:resizeableActivity="true"/>
        <activity android:name="dev.loopy.desktop.OmarchyExistingGrantFixture" android:exported="false"/>
        <service android:name="dev.loopy.desktop.OmarchyInstallService" android:exported="false" android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Owned public external document test"/>
        </service>
    </application>
    <instrumentation android:name="dev.loopy.desktop.OmarchyDocumentPickerProbe" android:targetPackage="{package}"/>
    </manifest>''')
    library, provenance = checked_inputs(ROOT)
    if library is None:
        raise RuntimeError('Source-matched actual ARM64 decoder is required')
    java = [ROOT / 'android/src/dev/loopy/desktop' / name for name in setup.SOURCES]
    java += [source / 'OmarchyDocumentPickerProbe.java']
    java += [source / 'OmarchyExistingGrantFixture.java']
    apk = destination / 'picker.apk'
    build_android.compile_apk(config, manifest, java, destination / 'compile', apk, key, assets=assets, native=[library])
    inputs = [*java, *provider_sources, *provenance, library, manifest, provider_manifest, Path(__file__),
              ROOT / 'tools/probe_android_omarchy_setup.py']
    report = {'package': package, 'provider_package': provider, 'serial': SERIAL,
              'sources': {str(p.relative_to(ROOT)): setup.digest(p) for p in inputs},
              'apks': {p.name: setup.digest(p) for p in (apk, provider_apk)},
              'fixture_archive_sha256': sha, 'full_image': False, 'physical_device': False,
              'synthetic_catalog_counts': True, 'user_home_imported': False}
    report['mode'] = mode
    (destination / 'build-receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    frozen = destination / 'frozen-inputs'
    for name, digest in report['sources'].items():
        data = (ROOT / name).read_bytes()
        if hashlib.sha256(data).hexdigest() != digest:
            raise RuntimeError('Input changed while freezing: ' + name)
        copy = frozen / name; copy.parent.mkdir(parents=True, exist_ok=True); copy.write_bytes(data)
    for asset in assets.iterdir():
        copy = frozen / 'fixture-assets' / asset.name; copy.parent.mkdir(parents=True, exist_ok=True)
        copy.write_bytes(asset.read_bytes())
    print(json.dumps({'status': 'built-external-documents-fixture', 'package': package, 'apks': report['apks']}))


def interrupt_owned_install(destination, package):
    adb = str(build_android.discover_tools()['sdk'] / 'platform-tools/adb')
    command = [adb, '-s', SERIAL, 'shell', 'am', 'instrument', '-w', '-e', 'phase', 'prepare',
               package + '/dev.loopy.desktop.OmarchyDocumentPickerProbe']
    with (destination / 'interrupted-preparation.log').open('wb') as output:
        with subprocess.Popen(command, stdout=output, stderr=subprocess.STDOUT) as worker:
            try:
                end, prepared = time.monotonic() + 25, None
                while time.monotonic() < end:
                    try:
                        prepared = json.loads(setup.adb('exec-out', 'run-as', package, 'cat',
                                                       'files/interrupted-prepared.json'))
                        break
                    except (RuntimeError, json.JSONDecodeError):
                        if worker.poll() is not None:
                            raise RuntimeError('Preparation ended before the active install was recorded')
                    time.sleep(.05)
                if prepared is None or prepared['status'] != 'prepared' or not prepared['active']:
                    raise RuntimeError('Live owned installation was not prepared')
                pids = setup.adb('shell', 'pidof', package).decode().split()
                if str(prepared['pid']) not in pids or worker.poll() is not None:
                    raise RuntimeError('Prepared process is not the still-live owned instrumentation')
                (destination / 'interrupted-prepared.json').write_text(json.dumps(prepared, indent=2) + '\n')
                setup.adb('shell', 'am', 'force-stop', package)
                try: worker.wait(timeout=10)
                except subprocess.TimeoutExpired: worker.terminate(); worker.wait(timeout=10)
                state = subprocess.run([adb, '-s', SERIAL, 'shell', 'pidof', package], capture_output=True, timeout=10)
                if state.stdout.strip() or state.returncode not in (0, 1):
                    raise RuntimeError('Owned Android process termination was not confirmed')
                (destination / 'owned-process-termination.json').write_text(json.dumps({
                    'package': package, 'serial': SERIAL, 'terminated_pid': prepared['pid'],
                    'active_install_before_termination': True, 'no_package_process_after_termination': True,
                    'user_or_existing_apps_stopped': False, 'physical_device': False}, indent=2) + '\n')
                return prepared
            finally:
                if worker.poll() is None: worker.terminate(); worker.wait(timeout=10)


def execute(destination):
    receipt = json.loads((destination / 'build-receipt.json').read_text())
    for key in ('package', 'provider_package'):
        if not re.fullmatch(re.escape(SCOPE) + r'\.(documents\.)?picker[0-9]{2}', receipt[key]):
            raise RuntimeError('Fixture package outside owned scope')
    if setup.adb('get-state').strip() != b'device' or setup.adb('shell', 'getprop', 'ro.kernel.qemu').strip() != b'1' \
            or setup.adb('emu', 'avd', 'name').decode().splitlines()[0] != 'LoopyOmarchySetup20261007':
        raise RuntimeError('Owned AVD identity changed')
    for name, digest in receipt['sources'].items():
        if setup.digest(ROOT / name) != digest:
            raise RuntimeError('Source changed: ' + name)
    for name, digest in receipt['apks'].items():
        if setup.digest(destination / name) != digest:
            raise RuntimeError('APK changed')
    for key, name in [('provider_package', 'provider.apk'), ('package', 'picker.apk')]:
        if receipt[key].encode() in setup.adb('shell', 'pm', 'list', 'packages', receipt[key]):
            raise RuntimeError('Owned fixture already exists; earlier evidence preserved')
        (destination / (name + '.install.log')).write_bytes(setup.adb('install', str(destination / name), timeout=60))
    package = receipt['package']
    setup.adb('shell', 'pm', 'grant', package, 'android.permission.POST_NOTIFICATIONS')
    prepared = interrupt_owned_install(destination, package) if receipt['mode'].startswith('interrupted') else None
    arguments = ['-e', 'phase', 'recover'] if prepared is not None else []
    try:
        output = setup.adb('shell', 'am', 'instrument', '-w', *arguments,
                           package + '/dev.loopy.desktop.OmarchyDocumentPickerProbe', timeout=70)
    except subprocess.TimeoutExpired as pending:
        (destination / 'observation-timeout.json').write_text(json.dumps({'status': 'observation-timeout',
            'package': package, 'instrumentation_may_still_be_live': True}) + '\n')
        (destination / 'instrumentation-partial.log').write_bytes(pending.stdout or b'')
        raise
    (destination / 'instrumentation.log').write_bytes(output)
    report = json.loads(setup.adb('exec-out', 'run-as', package, 'cat', 'files/document-picker-report.json'))
    report['apks'] = receipt['apks']; report['sources'] = receipt['sources']
    report['serial'] = SERIAL; report['observed_at'] = datetime.now(timezone.utc).isoformat()
    if prepared is not None:
        report['terminated_install'] = prepared
    (destination / 'execution-receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({k: report[k] for k in ('status', 'app_uid', 'provider_uid', 'checks', 'error') if k in report}))
    if report['status'] != 'passed':
        raise RuntimeError('Real native picker execution failed; preserved receipt explains the failure')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--execute-only', action='store_true')
    parser.add_argument('--mode', choices=['completed', 'cancelled', 'existing', 'interrupted', 'interrupted-existing',
                                         'journal-write-failure'], default='completed')
    args = parser.parse_args(); destination = args.build_dir.resolve()
    if not destination.is_relative_to(BASE) or destination == BASE:
        raise RuntimeError('Use a directory inside the owned setup diagnostic root')
    execute(destination) if args.execute_only else build(destination, args.mode)


if __name__ == '__main__':
    main()
