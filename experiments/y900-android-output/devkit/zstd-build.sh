#!/bin/bash
set -euo pipefail
archive=$(realpath "$1")
[[ $(sha256sum "$archive" | cut -d' ' -f1) == eb33e51f49a15e023950cd7825ca74a4a2b43db8354825ac24fc1b7ee09e6fa3 ]]
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
tar xzf "$archive" -C "$work" --no-same-owner
cd "$work/zstd-1.5.7/programs"
export LC_ALL=C
python3 -I -B - <<'PY'
from pathlib import Path
import hashlib
import json
import subprocess
import time


def build(rebuild):
    if rebuild:
        Path('zstdcli.c').touch()
    start = time.monotonic_ns()
    output = subprocess.check_output(['make','-j2','zstd','CC=gcc','ZSTD_LEGACY_SUPPORT=0',
                                      'HAVE_ZLIB=0','HAVE_LZMA=0','HAVE_LZ4=0'], text=True)
    elapsed = time.monotonic_ns() - start
    print(output, flush=True)
    objects = [line for line in output.splitlines() if line.startswith('CC ')]
    if not any(line.startswith('LINK ') for line in output.splitlines()) or not any(line.endswith('/zstdcli.o') for line in objects):
        raise RuntimeError('missing compiler or linker work')
    if (rebuild and len(objects)!=1) or (not rebuild and len(objects)<20):
        raise RuntimeError('unexpected object count')
    binary = Path('zstd').read_bytes()
    version = subprocess.check_output(['./zstd','--version'], text=True)
    if '1.5.7' not in version or binary[18:20] != b'\xb7\0':
        raise RuntimeError('wrong zstd binary')
    raw = Path('zstdcli.c').read_bytes() + Path('../lib/compress/zstd_compress.c').read_bytes()
    encoded = subprocess.check_output(['./zstd','-qc'],input=raw)
    if len(encoded)>=len(raw) or subprocess.check_output(['./zstd','-qdc'],input=encoded)!=raw:
        raise RuntimeError('compression roundtrip failed')
    print('ZSTD', json.dumps(dict(rebuild=rebuild, ns=elapsed, objects=len(objects), raw=len(raw), encoded=len(encoded),
                                  size=len(binary), sha256=hashlib.sha256(binary).hexdigest())), flush=True)


build(False)
build(True)
PY
