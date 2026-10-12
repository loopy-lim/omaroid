#!/usr/bin/env python3
"""Complete pinned image proof in one owned Android AVD; never targets the physical tablet."""
import argparse
from datetime import datetime, timezone
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import subprocess
import threading
import time

import build_android
from omarchy_catalog import checked_catalog, BUNDLE as CATALOG_BUNDLE
from proot_inputs import select_proot
from zstd_inputs import checked_inputs
from arch_profile_inputs import checked_inputs as profile_inputs
from cache_files_inputs import checked_inputs as cache_publication_inputs
from omarchy_native_inputs import checked_inputs as native_component_inputs
from probe_android_omarchy_setup import SOURCES

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'build/diagnostics/omarchy-full-image-android-20261007'
BUNDLE = ROOT / CATALOG_BUNDLE
SERIAL, NAME = 'emulator-5590', 'LoopyOmarchyImage20261007'
PREFIX = 'dev.loopy.desktop.omarchyimagevalidation'
PORT = 58697


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def adb(*args, timeout=40, optional=False):
    result = subprocess.run([str(build_android.discover_tools()['sdk'] / 'platform-tools/adb'),
                             '-s', SERIAL, *args], capture_output=True, timeout=timeout)
    if result.returncode and not optional:
        raise RuntimeError('Owned AVD command failed: ' + result.stderr.decode(errors='replace')[:400])
    return result.stdout


def guard():
    scope = json.loads((BASE / 'scope.json').read_text())
    if scope['serial'] != SERIAL or scope['avd_name'] != NAME or scope['existing_avd_modified'] \
            or scope['physical_device'] or scope['user_home_imported']:
        raise RuntimeError('Full-image AVD scope mismatch')
    if adb('emu', 'avd', 'name').decode().splitlines()[0] != NAME \
            or adb('shell', 'getprop', 'ro.kernel.qemu').strip() != b'1' \
            or adb('shell', 'getprop', 'sys.boot_completed').strip() != b'1':
        raise RuntimeError('Exact owned full-image AVD must be booted')


def build(destination, identity=None, key_source=None):
    if not re.fullmatch(r'full-[0-9]{2}', destination.name) or destination.parent != BASE:
        raise RuntimeError('Use fresh full-NN under owned full-image diagnostic root')
    destination.mkdir()
    package = identity or PREFIX + '.' + destination.name.replace('-', '')
    if not re.fullmatch(re.escape(PREFIX) + r'\.full[0-9]{2}', package):
        raise RuntimeError('Owned package identity mismatch')
    provider = package + '.documents'; authority = provider + '.public'
    config = build_android.discover_tools()
    if key_source and (not key_source.is_file() or key_source.is_symlink() or key_source.parent.parent != BASE):
        raise RuntimeError('Existing owned signing key required for data-preserving update')
    key = build_android.create_keystore(key_source.parent if key_source else destination, config)
    library, provenance = checked_inputs(ROOT)
    if library is None:
        raise RuntimeError('Source-matched ARM64 decoder required')
    catalog = checked_catalog(ROOT, library)
    profile_provenance = profile_inputs(ROOT)
    component_provenance = native_component_inputs(ROOT)
    cache_files, cache_file_sources = cache_publication_inputs(ROOT)
    if cache_files is None: raise RuntimeError('Actual no-replace cache publication JNI required')
    proot, proot_sources = select_proot(ROOT, ROOT / 'build/runtime/arm64-v8a/libproot.so')
    native = [library, proot, proot.with_name('libproot_loader.so'), ROOT / 'build/native/arm64-v8a/libloopy_runtime.so', cache_files]
    if any(not path.is_file() for path in native):
        raise RuntimeError('Actual native execution artifacts required')
    assets = destination / 'assets'; assets.mkdir()
    (assets / 'omarchy-runtime.properties').write_bytes((ROOT / 'android/assets/omarchy-runtime.properties').read_bytes())
    import shutil
    profile_bundle = ROOT / 'android/assets/arch-profile.tar.gz'
    shutil.copyfile(profile_bundle, assets / profile_bundle.name)
    bridge_assets = ROOT / 'android/assets/omarchy-bridge'
    shutil.copytree(bridge_assets, assets / bridge_assets.name)
    shutil.copytree(ROOT / 'android/assets/native-shell', assets / 'native-shell')
    shutil.copytree(ROOT / 'android/assets/omarchy-native', assets / 'omarchy-native')
    (assets / 'provider-authority.txt').write_text(authority + '\n')
    (assets / 'public-endpoint.txt').write_text(f'http://127.0.0.1:{PORT}/omarchy-full-image\n')
    bundle = json.loads((BUNDLE / 'receipt.json').read_text())
    (assets / 'package-names.txt').write_text('\n'.join(bundle['package_names']) + '\n')
    manifest_files = json.loads((BUNDLE / 'manifest.json').read_text())['files']
    names = ['usr/bin/zsh', 'usr/bin/tmux', 'usr/bin/nvim', 'usr/bin/Hyprland', 'usr/bin/hyprctl',
             'usr/bin/quickshell', 'usr/bin/foot', 'usr/lib/ld-linux-aarch64.so.1', 'usr/lib/libc.so.6']
    critical = {name: manifest_files[name] for name in names}
    if any(value['kind'] != 'file' for value in critical.values()):
        raise RuntimeError('Expected actual critical binaries in pinned manifest')
    (assets / 'critical-files.json').write_text(json.dumps(critical) + '\n')
    header = '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="'
    source = ROOT / 'tests/android/omarchy-full'
    provider_manifest = destination / 'ProviderManifest.xml'
    provider_manifest.write_text(header + provider + f'''">
    <uses-permission android:name="android.permission.INTERNET"/>
    <application android:label="Owned complete public image" android:allowBackup="false" android:debuggable="true"
        android:usesCleartextTraffic="true">
        <provider android:name="dev.loopy.desktop.OmarchyFullDocumentsProvider" android:authorities="{authority}"
            android:exported="true" android:grantUriPermissions="true" android:permission="android.permission.MANAGE_DOCUMENTS">
            <intent-filter><action android:name="android.content.action.DOCUMENTS_PROVIDER"/></intent-filter>
        </provider>
    </application></manifest>''')
    provider_sources = [source / 'OmarchyFullDocumentsProvider.java']
    build_android.compile_apk(config, provider_manifest, provider_sources, destination / 'provider-compile',
                              destination / 'provider.apk', key, assets=assets)
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(header + package + f'''">
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"/>
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
    <application android:label="Owned complete image validation" android:debuggable="true" android:allowBackup="false"
        android:theme="@android:style/Theme.Material.NoActionBar" android:extractNativeLibs="true">
        <activity android:name="dev.loopy.desktop.OmarchySetupActivity" android:exported="false" android:resizeableActivity="true"/>
        <service android:name="dev.loopy.desktop.OmarchyInstallService" android:exported="false" android:foregroundServiceType="specialUse">
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="Complete public image extraction validation"/>
        </service>
    </application>
    <instrumentation android:name="dev.loopy.desktop.OmarchyFullImageProbe" android:targetPackage="{package}"/>
    </manifest>''')
    runtime_names = ['RuntimeSession.java', 'RuntimeKernelInfo.java', 'OmarchyNativeUpdate.java', 'OmarchyHome.java', 'TextFiles.java', 'HomeFilePublisher.java', 'OmarchySessionBridge.java', 'OmarchyAppLaunchFiles.java', 'OmarchyShellStartup.java', 'OmarchyFirstRun.java', 'RuntimeIdentity.java', 'RuntimeProfile.java', 'NativeShellProfile.java', 'HomeCompletionCache.java', 'CacheFilePublisher.java', 'RuntimeBackend.java', 'RuntimeResult.java', 'ProcessOutput.java',
                     'RootfsInstaller.java', 'TarArchive.java', 'HomeDirectory.java', 'RuntimeDns.java', 'SharedFilesProvider.java']
    java = [ROOT / 'android/src/dev/loopy/desktop' / name for name in [*SOURCES, *runtime_names]]
    java += [source / name for name in ('OmarchyFullImageProbe.java', 'OmarchyFullPickerDriver.java')]
    # Provider constants are used by the driver; class is not registered in the receiving app.
    java += provider_sources
    build_android.compile_apk(config, manifest, java, destination / 'compile', destination / 'probe.apk', key,
                              assets=assets, native=native)
    paths = set([*java, *native, *provenance, *proot_sources, *catalog, *profile_provenance, *component_provenance, *cache_file_sources, manifest, provider_manifest, profile_bundle,
                 Path(__file__), ROOT / 'tools/build_android.py',
                 *[p for p in assets.rglob('*') if p.is_file()], *[p for p in bridge_assets.rglob('*') if p.is_file()]])
    receipt = {'package': package, 'provider_package': provider, 'serial': SERIAL,
               'sources': {str(path.relative_to(ROOT)): digest(path) for path in sorted(paths)},
               'apks': {name: digest(destination / name) for name in ('probe.apk', 'provider.apk')},
               'archive_sha256': bundle['archive_sha256'], 'archive_bytes': bundle['archive_bytes'],
               'full_image': True, 'physical_device': False, 'whole_omarchy_runtime': False,
               'user_home_imported': False, 'keystore': str(key.relative_to(ROOT))}
    (destination / 'build-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    frozen = destination / 'frozen-inputs'
    for path in paths:
        if path.stat().st_size <= 16 * 1024**2:
            copy = frozen / path.relative_to(ROOT); copy.parent.mkdir(parents=True, exist_ok=True)
            copy.write_bytes(path.read_bytes())
    print(json.dumps({'status': 'built-complete-image-probe', 'package': package, 'apks': receipt['apks']}), flush=True)


def verify(destination):
    receipt = json.loads((destination / 'build-receipt.json').read_text())
    if receipt['serial'] != SERIAL or not re.fullmatch(re.escape(PREFIX) + r'\.full[0-9]{2}', receipt['package']):
        raise RuntimeError('Owned build identity mismatch')
    for name, sha in receipt['sources'].items():
        if digest(ROOT / name) != sha:
            raise RuntimeError('Exact probe source changed: ' + name)
    for name, sha in receipt['apks'].items():
        if digest(destination / name) != sha:
            raise RuntimeError('Exact probe APK changed')
    return receipt


def install(destination):
    guard(); receipt = verify(destination)
    for key, name in [('provider_package', 'provider.apk'), ('package', 'probe.apk')]:
        if ('package:' + receipt[key]).encode() in adb('shell', 'pm', 'list', 'packages', receipt[key]).splitlines():
            raise RuntimeError('Fresh owned package required; previous evidence preserved')
        (destination / (name + '.install.log')).write_bytes(adb('install', str(destination / name), timeout=60))
    adb('shell', 'pm', 'grant', receipt['package'], 'android.permission.POST_NOTIFICATIONS')
    (destination / 'installed.json').write_text(json.dumps({'installed_at': datetime.now(timezone.utc).isoformat(),
        'package': receipt['package'], 'serial': SERIAL, 'apks': receipt['apks']}, indent=2) + '\n')
    print(json.dumps({'status': 'installed-fresh-owned-packages', 'package': receipt['package']}), flush=True)


def execute(destination, phase):
    guard(); receipt = verify(destination); package = receipt['package']
    installed = json.loads((destination / 'installed.json').read_text())
    if installed['package'] != package or installed['serial'] != SERIAL or installed['apks'] != receipt['apks']:
        raise RuntimeError('Exact successful package installation receipt required')
    report_name = 'full-image-' + phase + '-report.json'
    if (destination / report_name).exists() or (destination / (phase + '-worker.json')).exists():
        raise RuntimeError('Prior observation preserved; inspect live handle instead of restarting')
    archive = BUNDLE / 'rootfs.tar.zst'; stream_record = {'requests': 0, 'bytes': 0}
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_): pass
        def do_GET(self):
            if self.path != '/omarchy-full-image' or stream_record['requests']:
                self.send_error(404); return
            stream_record['requests'] += 1
            self.send_response(200); self.send_header('Content-Length', str(receipt['archive_bytes']))
            self.send_header('Content-Type', 'application/zstd'); self.end_headers()
            try:
                with archive.open('rb') as source:
                    while data := source.read(262144):
                        self.wfile.write(data); stream_record['bytes'] += len(data)
            except (BrokenPipeError, ConnectionResetError) as error:
                stream_record['error'] = type(error).__name__
            finally:
                (destination / 'host-stream.json').write_text(json.dumps(stream_record, indent=2) + '\n')
    server = ThreadingHTTPServer(('127.0.0.1', PORT), Handler) if phase == 'install' else None
    if server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        adb('reverse', f'tcp:{PORT}', f'tcp:{PORT}')
    command = [str(build_android.discover_tools()['sdk'] / 'platform-tools/adb'), '-s', SERIAL,
               'shell', 'am', 'instrument', '-w', '-e', 'phase', phase,
               package + '/dev.loopy.desktop.OmarchyFullImageProbe']
    try:
        with (destination / (phase + '-instrumentation.log')).open('wb') as output:
            worker = subprocess.Popen(command, stdout=output, stderr=subprocess.STDOUT)
            (destination / (phase + '-worker.json')).write_text(json.dumps({'host_pid': worker.pid,
                'command': command, 'phase': phase, 'started_at': datetime.now(timezone.utc).isoformat()}, indent=2) + '\n')
            previous = None
            while worker.poll() is None:
                time.sleep(5)
                progress = adb('exec-out', 'run-as', package, 'cat', 'files/full-image-progress.json', optional=True) \
                    if phase == 'install' else b''
                if progress:
                    try:
                        value = json.loads(progress); signal = (value['state'], value['percent'])
                        (destination / 'progress-current.json').write_text(json.dumps(value, indent=2) + '\n')
                        if signal != previous:
                            print(json.dumps(value), flush=True); previous = signal
                    except json.JSONDecodeError:
                        pass  # Actual app report can be read while its bounded update is being written.
            if worker.returncode:
                raise RuntimeError('Owned instrumentation transport failed; worker/log preserved')
        report = json.loads(adb('exec-out', 'run-as', package, 'cat', 'files/' + report_name))
        report.update({'serial': SERIAL, 'observed_at': datetime.now(timezone.utc).isoformat(),
                       'apks': receipt['apks'], 'sources': receipt['sources']})
        (destination / report_name).write_text(json.dumps(report, indent=2) + '\n')
        print(json.dumps({key: report[key] for key in ('status', 'phase', 'app_uid', 'error', 'actual_package_records') if key in report}), flush=True)
        if report['status'] != 'passed':
            raise RuntimeError('Actual complete image probe failed; exact report retained')
    finally:
        if server:
            server.shutdown(); server.server_close()
            adb('reverse', '--remove', f'tcp:{PORT}', optional=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['build', 'install', 'execute'])
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--phase', choices=['install', 'commands'], default='install')
    parser.add_argument('--reuse-package-build', type=Path)
    args = parser.parse_args(); destination = args.build_dir.resolve()
    if destination.parent != BASE:
        raise RuntimeError('Owned diagnostic root required')
    if args.action == 'build':
        previous = json.loads((args.reuse_package_build.resolve() / 'build-receipt.json').read_text()) if args.reuse_package_build else None
        build(destination, previous['package'] if previous else None, ROOT / previous['keystore'] if previous else None)
    elif args.action == 'install': install(destination)
    else: execute(destination, args.phase)


if __name__ == '__main__':
    main()
