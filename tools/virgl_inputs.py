"""Optional VirGL packaging requires a matching source and artifact receipt."""
import hashlib
import json
from pathlib import Path
import struct


def check_elf(data):
    if len(data) < 64 or len(data) > 16 * 1024 * 1024 or data[:6] != b'\x7fELF\x02\x01' \
            or struct.unpack_from('<HH', data, 16) != (3, 183):
        raise ValueError('VirGL must be an AArch64 ELF64 little-endian PIE')
    offset = struct.unpack_from('<Q', data, 32)[0]
    size, count = struct.unpack_from('<HH', data, 54)
    if size != 56 or not 0 < count <= 128 or offset + size * count > len(data):
        raise ValueError('VirGL ELF program headers invalid')
    interpreter, load = False, False
    for index in range(count):
        kind, flags, start, vaddr, paddr, filesz, memsz, align = struct.unpack_from('<IIQQQQQQ', data, offset + size * index)
        if start + filesz > len(data): raise ValueError('VirGL ELF segment outside file')
        if kind == 3:
            interpreter = data[start:start + filesz] == b'/system/bin/linker64\0'
        elif kind == 1:
            load = True
            if align < 16384 or align & (align - 1) or start % align != vaddr % align:
                raise ValueError('VirGL ELF requires valid 16KiB LOAD alignment')
    if not interpreter or not load: raise ValueError('VirGL Android loader/LOAD segment missing')


def checked_inputs(root):
    root = Path(root)
    artifact = root / 'build/virgl/arm64-v8a/libvirgl_server.so'
    if not artifact.exists(): return None, []
    receipt = artifact.with_name('libvirgl_server.receipt.json')
    sources = [root / 'third_party/virgl.lock.json', root / 'tools/build_virgl_android.py',
               root / 'tools/virgl_egl_overlay.py', root / 'tools/virgl_shader_overlay.py',
               root / 'tools/android_elf.py']
    paths = [artifact, receipt, *sources]
    if any(p.is_symlink() or not p.is_file() for p in paths):
        raise ValueError('VirGL artifact, source or receipt missing/unsafe')
    if artifact.stat().st_size > 16 * 1024 * 1024: raise ValueError('VirGL executable too large')
    check_elf(artifact.read_bytes())
    data = json.loads(receipt.read_text())
    if data.get('schema_version') != 1:
        raise ValueError('VirGL receipt schema mismatch')
    recorded = data.get('artifact', {})
    if recorded.get('path') != str(artifact.relative_to(root)) \
            or recorded.get('bytes') != artifact.stat().st_size \
            or recorded.get('sha256') != hashlib.sha256(artifact.read_bytes()).hexdigest():
        raise ValueError('VirGL executable hash mismatch')
    for source in sources:
        if data.get('inputs', {}).get(str(source.relative_to(root))) != hashlib.sha256(source.read_bytes()).hexdigest():
            raise ValueError('VirGL source changed; rebuild native server')
    lock = json.loads(sources[0].read_text())
    if data.get('lock') != lock or lock.get('min_sdk') != 28 or lock.get('target') != 'aarch64-linux-android':
        raise ValueError('VirGL source lock/ABI mismatch')
    return artifact, paths
