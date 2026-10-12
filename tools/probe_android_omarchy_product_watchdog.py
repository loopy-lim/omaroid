#!/usr/bin/env python3
"""Exact installed product UI validation; optional finite owned-AVD policy comparison with restoration."""
import argparse
import json
from pathlib import Path
import shutil
import shlex
import subprocess
import time

import build_android
import probe_android_omarchy_product as product

ROOT, BASE = product.ROOT, product.BASE
PACKAGE = product.PACKAGE
PROBE = PACKAGE + '.productwatchdogvalidation'
INSTALL = BASE / 'install-02'


def build(destination, frozen):
    destination.mkdir()
    installed = json.loads((INSTALL / 'install-report.json').read_text())
    assert installed['status'] == 'passed'
    snapshot = json.loads((frozen / 'snapshot.json').read_text())
    assert product.digest(frozen / 'app.apk') == snapshot['apks']['app']['sha256']
    config = build_android.discover_tools()
    key = build_android.create_keystore(ROOT / 'build', config)
    source = ROOT / 'tests/android/omarchy-product/OmarchyProductWatchdogProbe.java'
    observer = ROOT / 'tests/android/omarchy-product/recovery_observer.py'
    assets = destination / 'assets'; assets.mkdir()
    shutil.copyfile(observer, assets / observer.name)
    pixels = frozen / 'inputs/android/test/dev/loopy/desktop/SurfacePixels.java'
    sources = sorted((frozen / 'inputs/android/src').rglob('*.java'))
    for path in sources:
        assert product.digest(path) == snapshot['exact_inputs'][str(path.relative_to(frozen / 'inputs'))]
    classes = destination / 'product-api-classes'; classes.mkdir()
    build_android.run([config['tools']['javac'], '-encoding', 'UTF-8', '-source', '8', '-target', '8',
        '-Xlint:-options', '-classpath', config['jar'], '-d', classes, *sources], config['env'])
    manifest = destination / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{PROBE}">
      <application android:label="Owned product entry validation" android:debuggable="true" android:allowBackup="false"/>
      <instrumentation android:name="dev.loopy.desktop.OmarchyProductWatchdogProbe" android:targetPackage="{PACKAGE}"/>
    </manifest>''')
    build_android.compile_apk(config, manifest, [source, pixels], destination / 'compile',
        destination / 'probe.apk', key, assets=assets, app_classes=classes)
    hashes = {}
    for path in [Path(__file__), source, observer, pixels, manifest]:
        relative = path.relative_to(ROOT); hashes[str(relative)] = product.digest(path)
        kept = destination / 'source-inputs' / relative; kept.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, kept)
    receipt = {'product_apk_sha256': snapshot['apks']['app']['sha256'], 'probe_apk_sha256': product.digest(destination / 'probe.apk'),
        'frozen_product_directory': str(frozen.relative_to(ROOT)),
        'sources': hashes, 'product_classes_packaged_in_probe': False, 'serial': product.SERIAL,
        'archive_sha256': json.loads((INSTALL / 'build-receipt.json').read_text())['archive_sha256']}
    (destination / 'build-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps({'status': 'built', **{k: v for k, v in receipt.items() if k.endswith('sha256')}}), flush=True)


def policy():
    return {'global_monitor': product.adb('shell', 'settings', 'get', 'global', 'settings_enable_monitor_phantom_procs').decode().strip(),
        'device_config_limit': product.adb('shell', 'device_config', 'get', 'activity_manager', 'max_phantom_processes').decode().strip(),
        'effective_lines': [line.strip() for line in product.adb('shell', 'dumpsys', 'activity', 'settings').decode().splitlines()
            if 'max_phantom_processes=' in line]}


def execute(destination, finite_process_limit=None):
    product.guard(); receipt = json.loads((destination / 'build-receipt.json').read_text())
    frozen = ROOT / receipt['frozen_product_directory']
    assert product.digest(frozen / 'app.apk') == receipt['product_apk_sha256']
    assert product.digest(destination / 'probe.apk') == receipt['probe_apk_sha256']
    for name, digest in receipt['sources'].items(): assert product.digest(ROOT / name) == digest, name
    installed_path = product.adb('shell', 'pm', 'path', PACKAGE).decode().strip().removeprefix('package:')
    assert installed_path.endswith('/base.apk') and '\n' not in installed_path
    assert product.adb('shell', 'sha256sum', installed_path).decode().split()[0] == receipt['product_apk_sha256']
    before = policy(); assert before == json.loads((BASE / 'original-process-policy.json').read_text())
    (destination / 'policy-before.json').write_text(json.dumps(before, indent=2) + '\n')
    assert not (destination / 'worker.json').exists()
    settings = product.adb('shell', 'settings', 'get', 'secure', 'immersive_mode_confirmations').decode().strip()
    (destination / 'immersive-confirmation-before.json').write_text(json.dumps({'value': settings}) + '\n')
    (destination / 'install.log').write_bytes(product.adb('install', '-r', str(destination / 'probe.apk'), timeout=90))
    probe_id = 'product-' + destination.name
    command = [str(product.ADB), '-s', product.SERIAL, 'shell', 'am', 'instrument', '-w', '-e', 'probe_id', probe_id,
        PROBE + '/dev.loopy.desktop.OmarchyProductWatchdogProbe']
    if finite_process_limit is not None:
        assert finite_process_limit == 128
        command[-1:-1] = ['-e', 'finite_process_limit', str(finite_process_limit)]
    try:
        if finite_process_limit is not None:
            product.adb('shell', 'device_config', 'put', 'activity_manager', 'max_phantom_processes', str(finite_process_limit))
            selected = policy()
            assert selected['global_monitor'] == before['global_monitor']
            assert selected['device_config_limit'] == str(finite_process_limit)
            assert 'max_phantom_processes=128' in selected['effective_lines']
            (destination / 'finite-policy-during.json').write_text(json.dumps(selected, indent=2) + '\n')
        with (destination / 'instrumentation.log').open('wb') as log:
            process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
            (destination / 'worker.json').write_text(json.dumps({'host_pid': process.pid, 'command': command}, indent=2) + '\n')
            previous = None
            while process.poll() is None:
                time.sleep(4)
                data = product.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/' + probe_id + '-report.json', optional=True)
                try:
                    report = json.loads(data)
                    (destination / 'progress.json').write_text(json.dumps(report, indent=2) + '\n')
                    phase = report.get('phase')
                    if phase != previous: print(json.dumps({'phase': phase}), flush=True); previous = phase
                except json.JSONDecodeError: pass
            assert process.returncode == 0, 'instrumentation transport failed'
        report = json.loads(product.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/' + probe_id + '-report.json'))
        report.update({k: v for k, v in receipt.items() if k != 'sources'})
        (destination / 'report.json').write_text(json.dumps(report, indent=2) + '\n')
        image = product.adb('exec-out', 'run-as', PACKAGE, 'cat', 'files/' + probe_id + '-surface.png', optional=True)
        if image.startswith(b'\x89PNG\r\n\x1a\n'): (destination / 'surface.png').write_bytes(image)
        print(json.dumps({k: report[k] for k in ['status', 'phase', 'error', 'app_uid', 'entry_ready_ms', 'first_zle_ready_ms'] if k in report}), flush=True)
    finally:
        if finite_process_limit is not None:
            if before['device_config_limit'] == 'null':
                product.adb('shell', 'device_config', 'delete', 'activity_manager', 'max_phantom_processes')
            else:
                product.adb('shell', 'device_config', 'put', 'activity_manager', 'max_phantom_processes', before['device_config_limit'])
        after = policy()
        (destination / 'policy-after.json').write_text(json.dumps(after, indent=2) + '\n')
        current = product.adb('shell', 'settings', 'get', 'secure', 'immersive_mode_confirmations').decode().strip()
        if current != settings:
            if settings == 'null': product.adb('shell', 'settings', 'delete', 'secure', 'immersive_mode_confirmations')
            else: product.adb('shell', 'settings put secure immersive_mode_confirmations ' + shlex.quote(settings))
        restored = product.adb('shell', 'settings', 'get', 'secure', 'immersive_mode_confirmations').decode().strip()
        (destination / 'cleanup.json').write_text(json.dumps({'process_policy_unchanged': after == before,
            'finite_process_limit_during_probe': finite_process_limit,
            'default_process_policy_tested': finite_process_limit is None,
            'fullscreen_guide_setting_restored': restored == settings, 'original_setting': settings}, indent=2) + '\n')
        assert restored == settings, 'fullscreen guide setting restoration failed'
        assert after == before, 'unexpected process policy change'
    assert report['status'] == 'passed', 'actual product UI probe failed; preserved report is authoritative'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['build', 'execute'])
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--product-dir', type=Path, default=product.FROZEN)
    parser.add_argument('--finite-process-limit', type=int, choices=[128], help='Owned AVD comparison only; restored in finally')
    args = parser.parse_args(); destination = args.build_dir.resolve()
    assert destination.parent == BASE and destination.name.startswith('watchdog-')
    frozen = args.product_dir.resolve(); assert frozen.parent == ROOT / 'build/deliverables'
    if args.action == 'build': build(destination, frozen)
    else: execute(destination, args.finite_process_limit)


if __name__ == '__main__': main()
