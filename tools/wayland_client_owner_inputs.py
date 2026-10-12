"""Accept only the exact isolated, source-bound client-owner JNI and native proof."""
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import struct
try:
    from tools.android_elf import verify_android_elf
except ModuleNotFoundError:
    from android_elf import verify_android_elf

CANDIDATE = 'build/native-candidates/client-owner-fence-20261008-02'
BINARY_SHA = 'af19e15c50993876f0682f36d989a0d4d8ca64b182b6757c88a41995ac568f4d'
RECEIPT_SHA = 'e30e3f9be8ebed5c0a50a3d1f0bdab0372111d9f60b74b6a0b6de19403d6a9a9'
REGRESSION = 'pending_old_client_key_cannot_replay_into_a_successor_on_the_same_attachment'


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def checked_inputs(root, candidate):
    root = Path(root).absolute()
    selected = Path(candidate)
    selected = selected if selected.is_absolute() else root / selected
    if selected != root / CANDIDATE:
        raise ValueError('Exact approved isolated Wayland client-owner candidate required')
    inputs = []

    def regular(name, sha=None, maximum=16 * 1024**2):
        relative = PurePosixPath(name)
        if relative.is_absolute() or '..' in relative.parts or '\\' in name:
            raise ValueError('Project-relative client-owner input required')
        path = root / name
        if path.is_symlink() or path.resolve() != root.resolve() / name or not path.is_file() \
                or not 0 < path.stat().st_size <= maximum:
            raise ValueError('Regular bounded unredirected client-owner input required: ' + name)
        if sha is not None and digest(path) != sha:
            raise ValueError('Client-owner input identity differs: ' + name)
        inputs.append(path)
        return path

    artifact = regular(CANDIDATE + '/arm64-v8a/libloopy_wayland.so', BINARY_SHA)
    receipt = regular(CANDIDATE + '/arm64-v8a/libloopy_wayland.receipt.json', RECEIPT_SHA, maximum=1024**2)
    record = json.loads(receipt.read_text())
    if record.get('schema') != 1 or record.get('kind') != 'wayland-client-owner-fence' \
            or record.get('candidate') != CANDIDATE or record.get('target') != 'aarch64-linux-android' \
            or record.get('min_sdk') != 28 or record.get('ndk') != '27.1.12297006' \
            or record.get('link_flags') != ['-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384'] \
            or record.get('physical_device') is not False \
            or record.get('artifact') != {'path': str(artifact.relative_to(root)),
                                         'sha256': BINARY_SHA, 'bytes': artifact.stat().st_size}:
        raise ValueError('Pinned client-owner Android artifact identity required')
    data = artifact.read_bytes()
    if verify_android_elf(data) != record.get('elf') or struct.unpack_from('<H', data, 16)[0] != 3:
        raise ValueError('Matched Android shared JNI with 16KiB LOAD/RELRO required')
    command = record.get('command', [])
    if not all(value in command for value in ('build', '--locked', '--release', '--target',
                                               'aarch64-linux-android', '--manifest-path')):
        raise ValueError('Locked release Android producer command required')
    sources = {'native/wayland-host/' + name for name in ('Cargo.toml', 'Cargo.lock', 'build.rs')}
    sources.update(('tools/build_wayland_client_owner_android.py', 'tools/build_native.py', 'tools/android_elf.py',
                    'build/host-xkb/out/libxkbcommon.0.dylib'))
    sources.update(str(path.relative_to(root)) for path in (root / 'native/wayland-host/src').rglob('*')
                   if path.is_file() or path.is_symlink())
    sources.update(str(path.relative_to(root)) for path in (root / 'native/wayland-host/tests').rglob('*')
                   if path.suffix in ('.rs', '.c', '.py') and '__pycache__' not in path.parts)
    if set(record.get('inputs', {})) != sources:
        raise ValueError('Complete live Cargo/Rust/C/test source inventory required')
    for name, sha in record['inputs'].items():
        regular(name, sha)
    expected_snapshot = {CANDIDATE + '/source/' + name: sha for name, sha in record['inputs'].items()}
    if record.get('snapshot') != expected_snapshot:
        raise ValueError('Frozen native snapshot must exactly match all live inputs')
    for name, sha in expected_snapshot.items():
        regular(name, sha)
    proof_names = {CANDIDATE + '/proof/' + name for name in
                   ('host-tests.log', 'regression-red.log', 'retired-fence-mutant.rs',
                    'android-build.log', 'android-elf.log')}
    if set(record.get('proof_files', {})) != proof_names:
        raise ValueError('Complete native host/RED/Android/ELF proof closure required')
    for name, sha in record['proof_files'].items():
        regular(name, sha)
    results = re.findall(r'test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored;',
                         (root / (CANDIDATE + '/proof/host-tests.log')).read_text())
    tests = record.get('host_tests', {})
    if tests.get('status') != 'passed' or (tests.get('passed'), tests.get('failed'), tests.get('ignored')) != (75, 0, 0) \
            or sum(int(passed) for passed, _, _ in results) != 75 \
            or any(int(failed) or int(ignored) for _, failed, ignored in results):
        raise ValueError('Actual source-bound 75 native tests must all pass')
    red = record.get('regression_red', {})
    red_log = (root / (CANDIDATE + '/proof/regression-red.log')).read_text()
    if red.get('kind') != 'controlled-constructor-binding-removal' or red.get('test') != REGRESSION \
            or red.get('exit') != 101 \
            or 'old-client pending key crossed a real disconnect/focus boundary: [(30, 1)]' not in red_log \
            or 'test result: FAILED. 0 passed; 1 failed;' not in red_log:
        raise ValueError('Controlled removal must reproduce the actual queued-key RED')
    fixed = (root / 'native/wayland-host/src/server.rs').read_text()
    before = '        input.require_client();\n        host.state.input_queue = Some(input);'
    mutant = fixed.replace(before, '        let _ = input; // Controlled removal of client-owner binding.')
    if fixed.count(before) != 1 or (root / (CANDIDATE + '/proof/retired-fence-mutant.rs')).read_text() != mutant:
        raise ValueError('Regression mutant must remove only the owned constructor binding')
    expected = set(expected_snapshot) | proof_names | {str(artifact.relative_to(root)), str(receipt.relative_to(root))}
    actual = set()
    for path in (root / CANDIDATE).rglob('*'):
        if path.is_symlink():
            raise ValueError('Redirected candidate entry')
        if path.is_file():
            actual.add(str(path.relative_to(root)))
    if actual != expected:
        raise ValueError('Extra or missing frozen candidate input')
    regular('tools/wayland_client_owner_inputs.py')
    return artifact, sorted(set(inputs))


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project-root', type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument('--candidate', type=Path, required=True)
    args = parser.parse_args()
    artifact, inputs = checked_inputs(args.project_root, args.candidate)
    print(json.dumps({'artifact': str(artifact), 'sha256': digest(artifact), 'inputs': len(inputs)}))
