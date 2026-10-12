#!/usr/bin/env python3
"""Build only the bounded same-directory cache move primitive, with the installed pinned NDK."""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from cache_files_inputs import CACHE_SOURCES, digest, checked_inputs, candidate_directory
from android_elf import verify_android_elf

ROOT = Path(__file__).resolve().parents[1]


def build(ndk, output=None):
    properties = ndk / 'source.properties'
    if not properties.is_file() or 'Pkg.Revision = 27.1.12297006' not in properties.read_text():
        raise ValueError('Pinned NDK 27.1.12297006 required')
    platform = 'darwin-x86_64' if sys.platform == 'darwin' else 'linux-x86_64'
    bin_dir = ndk / 'toolchains/llvm/prebuilt' / platform / 'bin'
    compiler = bin_dir / 'aarch64-linux-android28-clang'; readelf = bin_dir / 'llvm-readelf'
    destination = candidate_directory(ROOT, output) if output is not None else ROOT / 'build/native/arm64-v8a'
    artifact = destination / 'libloopy_files.so'
    if artifact.exists() or artifact.is_symlink():
        checked_inputs(ROOT, output); return json.loads(artifact.with_suffix('.receipt.json').read_text())
    if artifact.with_suffix('.receipt.json').exists() or artifact.with_suffix('.receipt.json').is_symlink():
        raise ValueError('Refuse to replace an existing cache publication receipt')
    inputs = {n: digest(ROOT / n) for n in CACHE_SOURCES}
    with tempfile.TemporaryDirectory(prefix='loopy-cache-files-', dir=ROOT / 'build') as folder:
        staged = Path(folder) / artifact.name
        command = [compiler, '-shared', '-fPIC', '-O2', '-Wall', '-Werror', '-fvisibility=hidden',
            ROOT / 'native/files/cache_move_jni.c', '-Wl,-z,max-page-size=16384',
            '-Wl,-z,common-page-size=16384', '-o', staged]
        compiled = subprocess.run(list(map(str, command)), capture_output=True, text=True, timeout=60)
        if compiled.returncode: raise ValueError(compiled.stdout + compiled.stderr)
        elf = verify_android_elf(staged.read_bytes())
        symbols = subprocess.check_output([readelf, '--dyn-syms', '--wide', staged], text=True)
        for name in ('CacheFilePublisher', 'HomeFilePublisher', 'OmarchyNativeUpdate'):
            if 'Java_dev_loopy_desktop_' + name + '_moveNoReplace' not in symbols:
                raise ValueError('Expected bounded file publisher JNI symbol absent: ' + name)
        if 'Java_dev_loopy_desktop_HomeFilePublisher_moveArtworkNoReplace' not in symbols:
            raise ValueError('Expected bounded artwork publisher JNI symbol absent')
        if inputs != {n: digest(ROOT / n) for n in CACHE_SOURCES}:
            raise ValueError('Cache publication source changed during build')
        record = {'schema': 1, 'generated_at': datetime.now(timezone.utc).isoformat(),
                  'ndk': '27.1.12297006', 'min_sdk': 28, 'inputs': inputs, 'elf': elf,
                  'sha256': digest(staged), 'bytes': staged.stat().st_size,
                  'android_app_uid_execution': False, 'physical_device_validation': False}
        artifact.parent.mkdir(parents=True, exist_ok=True)
        os.link(staged, artifact)
        with artifact.with_suffix('.receipt.json').open('x') as receipt:
            receipt.write(json.dumps(record, indent=2) + '\n')
    checked_inputs(ROOT, output); return record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ndk', type=Path, default=Path.home() / 'Library/Android/sdk/ndk/27.1.12297006')
    parser.add_argument('--output', type=Path, help='Separate project build/cache-files-* candidate directory')
    args = parser.parse_args(); record = build(args.ndk.resolve(), args.output)
    print(json.dumps({'sha256': record['sha256'], 'bytes': record['bytes'], 'android_executed': False}))


if __name__ == '__main__': main()
