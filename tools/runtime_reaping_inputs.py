"""Select one exact isolated Linux runtime plus its source and actual ARM proof."""
import hashlib
import json
import os
from pathlib import Path
import stat
import subprocess
import types
import zipfile

CANDIDATE = 'build/diagnostics/y900-recovery-input-20261008-01/runtime-reaping-candidate01'
CHECKER_SHA = '2b120ed062fe6500965544bee967a149346358c339931733283af250d4ff11ba'
GREEN_SHA = 'f825b31e885189307185825787c43eb07eb124c95a99a1da556e5c892b08c7c3'
BINARY_SHA = 'bf47825bcbf48af2a10b31e25ff0f533bd6b9bfe760d0d86efcaa1aa4c66041e'
RECEIPT_SHA = '5c9ce8a86e9535627b0f96eb71bcc39d5263886133ba6708f29e0dc7cbe8d4d3'
NDK = Path('/Users/loopy/Library/Android/sdk/ndk/27.1.12297006')
READER_RELATIVE = 'toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-readobj'


def digest(path):
    with path.open('rb') as source: return hashlib.file_digest(source, 'sha256').hexdigest()


def verified_bytes(root, relative, sha, size):
    path = root / relative
    if path.resolve() != path or any(p.is_symlink() for p in [path, *path.parents] if p != root):
        raise ValueError('Bounded unredirected exact runtime proof required: ' + relative)
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, 'rb') as source:
        before = os.fstat(source.fileno())
        if not stat.S_ISREG(before.st_mode) or before.st_size != size:
            raise ValueError('Bounded regular runtime proof required: ' + relative)
        data = source.read(size + 1)
        after = os.fstat(source.fileno())
    current = path.lstat()
    identity = lambda info: (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns, info.st_mode)
    if identity(before) != identity(after) or identity(after) != identity(current) \
            or len(data) != size or hashlib.sha256(data).hexdigest() != sha:
        raise ValueError('Stable exact runtime proof bytes required: ' + relative)
    return path, data


class FrozenReceipt:
    """Only this leaf receipt read is replaced; returned closure becomes Paths."""
    def __init__(self, path, payload): self.path, self.payload = path, payload
    def read_bytes(self): return self.payload
    def __fspath__(self): return str(self.path)
    def __hash__(self): return hash(self.path)
    def __eq__(self, other): return self.path == getattr(other, 'path', other)


def verified_reader(expected):
    target = NDK / READER_RELATIVE
    alias = target.with_name('llvm-readelf')
    before = alias.lstat()
    if not stat.S_ISLNK(before.st_mode) or before.st_size != len('llvm-readobj') \
            or os.readlink(alias) != 'llvm-readobj' or alias.parent.resolve() != target.parent:
        raise ValueError('Exact LLVM reader alias metadata/relative hop required')
    verified_bytes(NDK, READER_RELATIVE, expected['sha256'], expected['bytes'])
    after = alias.lstat()
    if (before.st_dev, before.st_ino, before.st_mtime_ns, before.st_ctime_ns) \
            != (after.st_dev, after.st_ino, after.st_mtime_ns, after.st_ctime_ns) \
            or os.readlink(alias) != 'llvm-readobj':
        raise ValueError('Stable LLVM reader alias required')
    return alias, target


def protect_leaf(module, root, receipt, receipt_bytes):
    original_checked_file = module.checked_file
    def checked_file(selected_root, name, expected):
        if name == str(receipt.relative_to(root)):
            if Path(selected_root).resolve() != root or expected != {'sha256': RECEIPT_SHA, 'bytes': 38650}:
                raise ValueError('Unexpected frozen leaf receipt request')
            return FrozenReceipt(receipt, receipt_bytes)
        return original_checked_file(selected_root, name, expected)
    module.checked_file = checked_file
    value = json.loads(receipt_bytes)
    reader_identity = value['input_closure'][str(NDK / READER_RELATIVE)]
    alias, target = verified_reader(reader_identity)
    def run(command, *args, **kwargs):
        expected_command = [str(alias), '-h', '-l', '-d', '-s', str(root / CANDIDATE / 'candidate/libloopy_runtime.so')]
        if list(command) != expected_command or 'executable' in kwargs:
            raise ValueError('Only the fixed runtime ELF reader invocation is allowed')
        verified_reader(reader_identity)
        # Executable lookup never follows the alias, while argv0 keeps the
        # llvm-readelf GNU output mode expected by the unchanged leaf.
        return subprocess.run(command, *args, executable=str(target), **kwargs)
    module.subprocess = types.SimpleNamespace(run=run)
    return alias


def checked_inputs(root, candidate):
    root = Path(root).resolve()
    selected = Path(candidate)
    selected = selected if selected.is_absolute() else root / selected
    if selected != root / CANDIDATE:
        raise ValueError('Exact approved isolated runtime candidate required')
    checker, checker_bytes = verified_bytes(root, CANDIDATE + '/check_inputs.py', CHECKER_SHA, 5224)
    module = types.ModuleType('loopy_runtime_candidate_checker')
    module.__file__ = str(checker)
    exec(compile(checker_bytes, str(checker), 'exec'), module.__dict__)
    receipt, receipt_bytes = verified_bytes(root, CANDIDATE + '/package01/build-receipt.json', RECEIPT_SHA, 38650)
    alias = protect_leaf(module, root, receipt, receipt_bytes)
    artifact, inputs = module.checked_inputs(root)
    inputs = [Path(path) for path in inputs]
    if len(inputs) != 131 or artifact != root / CANDIDATE / 'candidate/libloopy_runtime.so' \
            or artifact.stat().st_size != 11096 or digest(artifact) != BINARY_SHA:
        raise ValueError('Complete exact 131-input runtime closure required')
    green, green_bytes = verified_bytes(root, CANDIDATE + '/actual-device-green01.json', GREEN_SHA, 4561)
    proof = json.loads(green_bytes)
    tests = proof['tests']
    if proof['candidate_sha256'] != BINARY_SHA or proof['closed_input_count'] != 131 \
            or proof['complete'] is not True or proof['passed'] is not True \
            or [test['name'] for test in tests] != ['adopted-exit', 'normal-cleanup', 'cancel-cleanup'] \
            or any(test['exit_code'] != 0 or test['stderr'] or test['result']['uid'] != 2000
                or test['result']['passed'] is not True or test['result']['precondition'] is not True
                or test['result']['unrelated_sentinel_live'] is not True
                or test['result']['sentinel_exit'] != 0 for test in tests):
        raise ValueError('Matched actual shell-owned Linux runtime process proof required')
    return artifact, [*inputs, green, alias]


def input_name(root, path):
    """Keep validated external NDK closure inputs in the build hash snapshot."""
    return str(path.relative_to(root)) if path.is_relative_to(root) else str(path)


def apk_entry(root, apk, artifact):
    if artifact is None: return None
    entry = 'lib/arm64-v8a/libloopy_runtime.so'
    selected_bytes = artifact.read_bytes()
    try:
        with zipfile.ZipFile(apk) as archive:
            if archive.namelist().count(entry) != 1 or archive.read(entry) != selected_bytes:
                raise ValueError('Exact selected runtime APK entry required')
    except (zipfile.BadZipFile, KeyError) as error:
        raise ValueError('Exact selected runtime APK entry required') from error
    return {'entry': entry, 'source': str(artifact.relative_to(root)),
            'sha256': hashlib.sha256(selected_bytes).hexdigest(), 'bytes': len(selected_bytes)}
