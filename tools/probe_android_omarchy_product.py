#!/usr/bin/env python3
"""Exercise the frozen product APK in the exact owned Omarchy product AVD."""
import argparse
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import shutil
import subprocess
import threading
import time

import build_android
from omarchy_catalog import BUNDLE

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'build/diagnostics/omarchy-product-android-20261007'
FROZEN = ROOT / 'build/deliverables/LoopyDesktop-2026-10-07-native-prompt-arm64'
SERIAL, NAME = 'emulator-5594', 'LoopyOmarchyProduct20261007'
PACKAGE, PROBE = 'dev.loopy.desktop', 'dev.loopy.desktop.productvalidation.product01'
PROVIDER = PROBE + '.documents'
PORT = 58699
ADB = Path.home() / 'Library/Android/sdk/platform-tools/adb'


def digest(path):
    with path.open('rb') as source: return hashlib.file_digest(source, 'sha256').hexdigest()


def adb(*args, optional=False, timeout=30):
    result = subprocess.run([str(ADB), '-s', SERIAL, *args], capture_output=True, timeout=timeout)
    if result.returncode and not optional: raise RuntimeError(result.stderr.decode(errors='replace'))
    return result.stdout


def guard():
    scope = json.loads((BASE / 'scope.json').read_text())
    assert scope['serial'] == SERIAL and scope['avd_name'] == NAME
    assert not any(scope[x] for x in ['existing_avd_modified', 'physical_device', 'user_home_imported'])
    assert adb('emu', 'avd', 'name').decode().splitlines()[0] == NAME
    assert adb('shell', 'getprop', 'ro.kernel.qemu').strip() == b'1'
    assert adb('shell', 'getprop', 'sys.boot_completed').strip() == b'1'


def build(destination):
    destination.mkdir()
    snapshot = json.loads((FROZEN / 'snapshot.json').read_text())
    assert digest(FROZEN / 'app.apk') == snapshot['apks']['app']['sha256']
    config = build_android.discover_tools()
    assert (ROOT / 'build/debug.keystore').is_file()
    key = build_android.create_keystore(ROOT / 'build', config)
    product_sources = sorted((FROZEN / 'inputs/android/src').rglob('*.java'))
    for path in product_sources:
        relative = str(path.relative_to(FROZEN / 'inputs'))
        assert digest(path) == snapshot['exact_inputs'][relative]
    classes = destination / 'product-api-classes'; classes.mkdir()
    build_android.run([config['tools']['javac'], '-encoding', 'UTF-8', '-source', '8', '-target', '8',
        '-Xlint:-options', '-classpath', config['jar'], '-d', classes, *product_sources], config['env'])
    assets = destination / 'assets'; assets.mkdir()
    for name in ['omarchy-runtime.properties']:
        shutil.copyfile(FROZEN / 'inputs/android/assets' / name, assets / name)
    (assets / 'provider-authority.txt').write_text(PROVIDER + '.public\n')
    (assets / 'provider-title-suffix.txt').write_text('product01\n')
    (assets / 'public-endpoint.txt').write_text(f'http://127.0.0.1:{PORT}/omarchy-full-image\n')
    bundle = ROOT / BUNDLE; image = json.loads((bundle / 'receipt.json').read_text())
    assert digest(bundle / 'rootfs.tar.zst') == image['archive_sha256']
    catalog = dict(line.split('=', 1) for line in (assets / 'omarchy-runtime.properties').read_text().splitlines())
    assert catalog['archive_sha256'] == image['archive_sha256']
    assert int(catalog['archive_bytes']) == image['archive_bytes']
    (assets / 'package-names.txt').write_text('\n'.join(image['package_names']) + '\n')
    entries = json.loads((bundle / 'manifest.json').read_text())['files']
    names = ['usr/bin/zsh', 'usr/bin/tmux', 'usr/bin/nvim', 'usr/bin/Hyprland', 'usr/bin/hyprctl',
        'usr/bin/quickshell', 'usr/bin/foot', 'usr/lib/ld-linux-aarch64.so.1', 'usr/lib/libc.so.6']
    (assets / 'critical-files.json').write_text(json.dumps({n: entries[n] for n in names}) + '\n')
    provider_source = ROOT / 'tests/android/omarchy-full/OmarchyFullDocumentsProvider.java'
    driver = ROOT / 'tests/android/omarchy-full/OmarchyFullPickerDriver.java'
    probe_source = ROOT / 'tests/android/omarchy-product/OmarchyProductInstallProbe.java'
    provider_manifest = destination / 'ProviderManifest.xml'
    provider_manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PROVIDER}">
      <uses-permission android:name="android.permission.INTERNET"/>
      <application android:label="Owned Omarchy product image" android:debuggable="true" android:allowBackup="false" android:usesCleartextTraffic="true">
        <provider android:name="dev.loopy.desktop.OmarchyFullDocumentsProvider" android:authorities="{PROVIDER}.public" android:exported="true" android:grantUriPermissions="true" android:permission="android.permission.MANAGE_DOCUMENTS">
          <intent-filter><action android:name="android.content.action.DOCUMENTS_PROVIDER"/></intent-filter>
        </provider>
      </application></manifest>''')
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PROBE}">
      <application android:label="Owned product installation validation" android:debuggable="true" android:allowBackup="false"/>
      <instrumentation android:name="dev.loopy.desktop.OmarchyProductInstallProbe" android:targetPackage="{PACKAGE}"/>
    </manifest>''')
    build_android.compile_apk(config, provider_manifest, [provider_source], destination / 'provider-build',
        destination / 'provider.apk', key, assets=assets)
    build_android.compile_apk(config, manifest, [probe_source, driver, provider_source], destination / 'probe-build',
        destination / 'probe.apk', key, assets=assets, app_classes=classes)
    sources = [Path(__file__), provider_source, driver, probe_source, manifest, provider_manifest, *assets.iterdir()]
    source_hashes = {str(p.relative_to(ROOT)): digest(p) for p in sources}
    kept = destination / 'source-inputs'
    for source in sources:
        copy = kept / source.relative_to(ROOT); copy.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, copy)
    receipt = {'product_apk_sha256': digest(FROZEN / 'app.apk'), 'frozen_product_inputs': str(FROZEN.relative_to(ROOT)),
        'product_sources': len(product_sources), 'sources': source_hashes,
        'apks': {n: digest(destination / n) for n in ['provider.apk', 'probe.apk']},
        'archive_sha256': image['archive_sha256'], 'archive_bytes': image['archive_bytes'],
        'package': PACKAGE, 'instrumentation_package': PROBE, 'serial': SERIAL,
        'product_classes_packaged_in_probe': False, 'physical_device': False}
    (destination / 'build-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': 'built', 'product_apk': receipt['product_apk_sha256'], 'test_apks': receipt['apks']}), flush=True)


def verify(destination):
    receipt = json.loads((destination / 'build-receipt.json').read_text())
    assert receipt['package'] == PACKAGE and receipt['serial'] == SERIAL
    assert digest(FROZEN / 'app.apk') == receipt['product_apk_sha256']
    for name, sha in receipt['sources'].items(): assert digest(ROOT / name) == sha, name
    for name, sha in receipt['apks'].items(): assert digest(destination / name) == sha, name
    return receipt


def install(destination):
    guard(); receipt = verify(destination)
    for package, path in [(PACKAGE, FROZEN / 'app.apk'), (PROVIDER, destination / 'provider.apk'), (PROBE, destination / 'probe.apk')]:
        assert ('package:' + package).encode() not in adb('shell', 'pm', 'list', 'packages', package).splitlines()
        (destination / (package + '-install.log')).write_bytes(adb('install', str(path), timeout=90))
    (destination / 'installed.json').write_text(json.dumps({'serial': SERIAL, 'product_apk_sha256': receipt['product_apk_sha256'], 'apks': receipt['apks']}, indent=2) + '\n')
    print('exact product and separate public provider/probe installed', flush=True)


def execute(destination, phase):
    guard(); receipt = verify(destination)
    assert json.loads((destination / 'installed.json').read_text())['product_apk_sha256'] == receipt['product_apk_sha256']
    worker_path = destination / (phase + '-worker.json'); assert not worker_path.exists()
    archive = ROOT / BUNDLE / 'rootfs.tar.zst'
    assert digest(archive) == receipt['archive_sha256']
    if phase == 'install': assert shutil.disk_usage(ROOT).free > 8558128286 + 512 * 1024**2
    state = {'requests': 0, 'bytes': 0}; lock = threading.Lock()
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_): pass
        def do_GET(self):
            with lock:
                if self.path != '/omarchy-full-image' or state['requests']:
                    self.send_error(404); return
                state['requests'] += 1
            self.send_response(200); self.send_header('Content-Length', str(receipt['archive_bytes'])); self.end_headers()
            try:
                with archive.open('rb') as source:
                    while block := source.read(262144):
                        self.wfile.write(block); state['bytes'] += len(block)
            except (BrokenPipeError, ConnectionResetError) as failure: state['error'] = type(failure).__name__
            finally: (destination / 'host-stream.json').write_text(json.dumps(state, indent=2) + '\n')
    server = ThreadingHTTPServer(('127.0.0.1', PORT), Handler) if phase == 'install' else None
    if server:
        threading.Thread(target=server.serve_forever, daemon=True).start(); adb('reverse', f'tcp:{PORT}', f'tcp:{PORT}')
    command = [str(ADB), '-s', SERIAL, 'shell', 'am', 'instrument', '-w', '-e', 'phase', phase,
        PROBE + '/dev.loopy.desktop.OmarchyProductInstallProbe']
    try:
        with (destination / (phase + '-instrumentation.log')).open('wb') as output:
            worker = subprocess.Popen(command, stdout=output, stderr=subprocess.STDOUT)
            worker_path.write_text(json.dumps({'host_pid': worker.pid, 'command': command}, indent=2) + '\n')
            previous = None
            while worker.poll() is None:
                time.sleep(5)
                progress = adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/full-image-progress.json', optional=True) if phase == 'install' else b''
                if progress:
                    try:
                        value = json.loads(progress); signal = (value['state'], value['percent'])
                        (destination / 'progress-current.json').write_text(json.dumps(value, indent=2) + '\n')
                        if signal != previous: print(json.dumps(value), flush=True); previous = signal
                    except json.JSONDecodeError: pass
            assert worker.returncode == 0, 'instrumentation transport failed'
        report = json.loads(adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/full-image-' + phase + '-report.json'))
        report.update(serial=SERIAL, product_apk_sha256=receipt['product_apk_sha256'], apks=receipt['apks'])
        (destination / (phase + '-report.json')).write_text(json.dumps(report, indent=2) + '\n')
        print(json.dumps({k: report[k] for k in ['status', 'app_uid', 'error', 'actual_package_records'] if k in report}), flush=True)
        assert report['status'] == 'passed', 'actual product probe failed; inspect preserved report'
    finally:
        if server:
            server.shutdown(); server.server_close(); adb('reverse', '--remove', f'tcp:{PORT}', optional=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['build', 'install', 'execute'])
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--phase', choices=['install', 'commands'], default='install')
    args = parser.parse_args(); destination = args.build_dir.resolve()
    assert destination.parent == BASE and destination.name.startswith('install-')
    if args.action == 'build': build(destination)
    elif args.action == 'install': install(destination)
    else: execute(destination, args.phase)

if __name__ == '__main__': main()
