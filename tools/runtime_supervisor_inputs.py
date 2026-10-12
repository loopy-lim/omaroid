"""Require the ordinary repaired runtime and its fresh source-bound receipt."""
import hashlib
import json
import os
from pathlib import Path
import stat
from android_elf import verify_android_elf

SOURCE = 'native/runtime-supervisor.c'
SOURCE_SHA = 'f87dcf9a622a7d5297f2b3ecab103ac33ab1124d7c4e83f8b1fa4dac7f186ed9'
ARTIFACT = 'build/runtime-supervisor/arm64-v8a/libloopy_runtime.so'
RECEIPT = 'build/runtime-supervisor/runtime-supervisor-receipt.json'
SOURCES = (SOURCE, 'tools/build_runtime_supervisor.py', 'tools/runtime_supervisor_inputs.py', 'tools/android_elf.py')
LINK_FLAGS = ['-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384']


def checked_bytes(root, relative, limit=16*1024**2):
    path = root / relative
    if path.resolve() != path:
        raise ValueError('Regular unredirected runtime input required: '+relative)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as opened:
        before = os.fstat(opened.fileno())
        if not stat.S_ISREG(before.st_mode) or not 0 <= before.st_size <= limit:
            raise ValueError('Bounded regular runtime input required: '+relative)
        data = opened.read(limit+1); after = os.fstat(opened.fileno())
    identity = lambda value: (value.st_dev,value.st_ino,value.st_mode,value.st_uid,
                             value.st_size,value.st_mtime_ns,value.st_ctime_ns)
    if path.resolve() != path or identity(before) != identity(after) \
            or identity(after) != identity(path.lstat()) or len(data) != before.st_size:
        raise ValueError('Runtime input changed while read: '+relative)
    return path, data


def checked_inputs(root):
    root = Path(root).resolve()
    receipt, data = checked_bytes(root, RECEIPT, 65536)
    try: record = json.loads(data)
    except (ValueError, UnicodeDecodeError) as error:
        raise ValueError('Matching ordinary runtime receipt required') from error
    library, binary = checked_bytes(root, ARTIFACT)
    sources = [checked_bytes(root, name) for name in SOURCES]
    hashes = {str(path.relative_to(root)):hashlib.sha256(value).hexdigest() for path,value in sources}
    if not isinstance(record, dict) or record.get('api') != 28 or record.get('abi') != 'arm64-v8a' \
            or record.get('ndk') != '27.1.12297006' or record.get('source') != SOURCE \
            or record.get('output') != ARTIFACT or record.get('link_flags') != LINK_FLAGS \
            or record.get('source_sha256') != hashes[SOURCE] or hashes[SOURCE] != SOURCE_SHA \
            or record.get('inputs') != hashes or record.get('bytes') != len(binary) \
            or record.get('binary_sha256') != hashlib.sha256(binary).hexdigest():
        raise ValueError('Ordinary runtime changed; rebuild the repaired matching supervisor')
    if record.get('elf') != verify_android_elf(binary):
        raise ValueError('Matching ordinary runtime ELF receipt required')
    return library, [library, receipt, *(path for path,_ in sources)]
