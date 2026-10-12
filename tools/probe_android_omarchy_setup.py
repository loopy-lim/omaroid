#!/usr/bin/env python3
"""Build/run isolated Android fixtures against the actual setup and JNI installer.

This is not the production APK or the complete Omarchy image. A fresh owned AVD
and a unique validation package are mandatory. Existing devices are untouched.
"""
import argparse
from compression import zstd
from datetime import datetime, timezone
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile

import build_android
from omarchy_catalog import encode_catalog, checked_catalog
from zstd_inputs import checked_inputs

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'dev.loopy.desktop.omarchyvalidation'
SERIAL = 'emulator-5588'
BASE = ROOT / 'build/diagnostics/omarchy-setup-android-20261007'
SOURCES = ('OmarchySetupActivity.java', 'OmarchyInstallService.java', 'OmarchyInstallJob.java', 'OmarchyDocumentGrant.java',
           'OmarchyRuntimeCatalog.java', 'ArchRootfsInstaller.java', 'ArchTarArchive.java',
           'ZstdInputStream.java', 'DesktopInsets.java')


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def fixture():
    long_part = '/'.join(['a' * 64, 'b' * 64, 'c' * 64, 'd' * 64, '한글']) + '/tool'
    target = 'usr/lib/' + long_part
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode='w', format=tarfile.PAX_FORMAT) as archive:
        for name, kind, link, payload in [(target, tarfile.REGTYPE, '', b'PUBLIC_TOOL'),
                                        ('usr/bin/tool', tarfile.SYMTYPE, '../lib/' + long_part, b''),
                                        ('usr/bin/hard-tool', tarfile.LNKTYPE, target, b'')]:
            info = tarfile.TarInfo(name); info.type = kind; info.linkname = link
            info.mode = 0o755; info.mtime = 0; info.size = len(payload)
            archive.addfile(info, io.BytesIO(payload) if payload else None)
    return zstd.compress(output.getvalue()), target


def build(destination):
    # A new directory preserves every earlier test APK/report without clobbering.
    destination.mkdir()
    if not re.fullmatch(r'probe-[0-9]{2}', destination.name):
        raise RuntimeError('Use an owned numbered probe directory')
    package = PACKAGE + '.' + destination.name.replace('-', '')
    assets = destination / 'assets'; assets.mkdir()
    image, target = fixture(); sha = hashlib.sha256(image).hexdigest()
    (assets / 'fixture.tar.zst').write_bytes(image)
    (assets / 'long-path.txt').write_text(target + '\n')
    (assets / 'omarchy-runtime.properties').write_bytes(encode_catalog({
        'schema': '1', 'id': 'omarchy-' + sha[:16], 'name': 'Public JNI setup fixture ONLY',
        'release': 'fixture', 'architecture': 'arm64-v8a', 'format': 'zstd-pax',
        'omarchy_commit': '0' * 40, 'archive_sha256': sha, 'archive_bytes': len(image),
        'materialized_bytes': 22, 'entries': 3, 'packages': 921, 'original_requests': 158}))
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
    <application android:label="Omarchy setup fixture" android:debuggable="true" android:allowBackup="false"
        android:theme="@android:style/Theme.Material.NoActionBar" android:extractNativeLibs="true">
        <activity android:name="dev.loopy.desktop.OmarchySetupActivity" android:exported="false" android:resizeableActivity="true"/>
        <service android:name="dev.loopy.desktop.OmarchyInstallService" android:exported="false" android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Owned public install fixture"/>
        </service>
        <provider android:name="dev.loopy.desktop.OmarchyFixtureProvider" android:exported="false" android:authorities="{package}.fixture"/>
    </application>
    <instrumentation android:name="dev.loopy.desktop.OmarchySetupProbe" android:targetPackage="{package}"/>
</manifest>''')
    config = build_android.discover_tools()
    library, provenance = checked_inputs(ROOT)
    if library is None:
        raise RuntimeError('Actual source-matched ARM64 decoder is required')
    complete = checked_catalog(ROOT, library)
    if not complete:
        raise RuntimeError('Actual complete runtime catalog is required for Android low-space preflight')
    (assets / 'full-runtime.properties').write_bytes((ROOT / 'android/assets/omarchy-runtime.properties').read_bytes())
    java = [ROOT / 'android/src/dev/loopy/desktop' / name for name in SOURCES]
    java += sorted((ROOT / 'tests/android/omarchy').glob('*.java'))
    key = build_android.create_keystore(destination, config)
    apk = destination / 'setup-fixture.apk'
    build_android.compile_apk(config, manifest, java, destination / 'compile', apk, key,
                              assets=assets, native=[library])
    receipt = {'schema': 1, 'status': 'built-isolated-public-fixture', 'package': package, 'serial': SERIAL,
               'apk': str(apk.relative_to(ROOT)), 'apk_sha256': digest(apk),
               'sources': {str(path.relative_to(ROOT)): digest(path) for path in
                           [*java, library, *provenance, *complete, Path(__file__), manifest]},
               'fixture_archive_sha256': sha, 'fixture_archive_bytes': len(image),
               'fixture_materialized_bytes': 22, 'fixture_entries': 3,
               'fixture_catalog_package_counts_are_synthetic': True,
               'whole_omarchy_runtime': False, 'full_image': False, 'physical_device': False,
               'user_home_imported': False, 'android_execution': False}
    (destination / 'build-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return receipt


def adb(*arguments, timeout=40):
    command = [str(build_android.discover_tools()['sdk'] / 'platform-tools/adb'), '-s', SERIAL, *arguments]
    result = subprocess.run(command, capture_output=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError('Owned AVD command failed: ' + result.stderr.decode(errors='replace')[:500])
    return result.stdout


def execute(destination):
    receipt = json.loads((destination / 'build-receipt.json').read_text())
    scope = json.loads((BASE / 'scope.json').read_text())
    package = receipt['package']
    if not re.fullmatch(re.escape(PACKAGE) + r'\.probe[0-9]{2}', package):
        raise RuntimeError('Validation package is outside the owned scope')
    if scope['serial'] != SERIAL or scope['target_package'] != PACKAGE or scope['existing_avd_modified']:
        raise RuntimeError('Owned AVD identity changed')
    if adb('get-state').strip() != b'device' or adb('shell', 'getprop', 'ro.kernel.qemu').strip() != b'1' \
            or adb('shell', 'getprop', 'sys.boot_completed').strip() != b'1':
        raise RuntimeError('Owned AVD is not a booted emulator')
    if package.encode() in adb('shell', 'pm', 'list', 'packages', package):
        raise RuntimeError('Validation package already exists; earlier evidence preserved')
    apk = ROOT / receipt['apk']
    if digest(apk) != receipt['apk_sha256'] or any(digest(ROOT / name) != sha for name, sha in receipt['sources'].items()):
        raise RuntimeError('Fixture APK or source bytes changed since build')
    (destination / 'install.log').write_bytes(adb('install', str(apk), timeout=60))
    adb('shell', 'pm', 'grant', package, 'android.permission.POST_NOTIFICATIONS')
    instrument = adb('shell', 'am', 'instrument', '-w', package + '/dev.loopy.desktop.OmarchySetupProbe', timeout=100)
    (destination / 'instrumentation.log').write_bytes(instrument)
    report = json.loads(adb('exec-out', 'run-as', package, 'cat', 'files/setup-report.json'))
    if report['status'] == 'passed':
        (destination / 'setup.png').write_bytes(adb('exec-out', 'run-as', package, 'cat', 'files/setup.png'))
    report['apk_sha256'] = receipt['apk_sha256']; report['sources'] = receipt['sources']
    report['serial'] = SERIAL; report['observed_at'] = datetime.now(timezone.utc).isoformat()
    (destination / 'execution-receipt.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({key: report[key] for key in ('status', 'uid', 'checks') if key in report}))
    if report['status'] != 'passed':
        raise RuntimeError('Actual Android setup execution failed; inspect the preserved fixture receipt')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--execute-only', action='store_true')
    args = parser.parse_args()
    destination = args.build_dir.resolve()
    if not destination.is_relative_to(BASE) or destination == BASE:
        raise RuntimeError('Fixture work must stay in the newly owned setup diagnostic directory')
    if args.execute_only:
        execute(destination)
    else:
        receipt = build(destination)
        print(json.dumps({'status': receipt['status'], 'apk': receipt['apk'], 'apk_sha256': receipt['apk_sha256']}))


if __name__ == '__main__':
    main()
