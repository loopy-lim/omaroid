#!/usr/bin/env python3
"""Use the separate owned tablet AVD while retaining the previous full-image proofs."""
import argparse
import json
from pathlib import Path
import probe_android_omarchy_full as full

ROOT = Path(__file__).resolve().parents[1]
BASE = ROOT / 'build/diagnostics/omarchy-entry-android-20261007'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('build', 'install', 'execute'))
    parser.add_argument('--build-dir', type=Path, required=True)
    parser.add_argument('--phase', choices=('install', 'commands'), default='install')
    args = parser.parse_args()
    scope = json.loads((BASE / 'scope.json').read_text())
    if scope['serial'] != 'emulator-5592' or scope['avd_name'] != 'LoopyOmarchyEntry20261007' \
            or scope['physical_device'] or scope['user_home_imported'] or scope['existing_avd_modified']:
        raise RuntimeError('Separate owned entry AVD required')
    full.BASE, full.SERIAL, full.NAME = BASE, scope['serial'], scope['avd_name']
    destination = args.build_dir.resolve()
    if destination.parent != BASE: raise RuntimeError('Owned entry diagnostic root required')
    source = Path(__file__).resolve()
    if args.action == 'build':
        full.build(destination)
        receipt = json.loads((destination / 'build-receipt.json').read_text())
        receipt['sources'][str(source.relative_to(ROOT))] = full.digest(source)
        (destination / 'build-receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        frozen = destination / 'frozen-inputs' / source.relative_to(ROOT)
        frozen.parent.mkdir(parents=True, exist_ok=True); frozen.write_bytes(source.read_bytes())
    else:
        full.verify(destination)
        if args.action == 'install': full.install(destination)
        else: full.execute(destination, args.phase)


if __name__ == '__main__': main()
