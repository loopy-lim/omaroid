#!/usr/bin/env python3
"""Build only the isolated JNI client-owner candidate from frozen Rust/C inputs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys

try:
    from tools.android_elf import verify_android_elf
except ModuleNotFoundError:
    from android_elf import verify_android_elf

ROOT = Path(__file__).resolve().parents[1]
CANDIDATE = 'build/native-candidates/client-owner-fence-20261008-02'
WORK = 'build/native-candidate-work/client-owner-fence-20261008-02'
NDK = '27.1.12297006'
TARGET = 'aarch64-linux-android'
LINK_FLAGS = ('-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384')
PROTECTED = {
    'build/native/arm64-v8a/libloopy_wayland.so': '0e67cbd5cf698a1660611ab25f7e75f0661cd4a40d7b1646a2865931ea388e23',
    'build/native/arm64-v8a/libloopy_wayland.receipt.json': '3843b13582dc3470be82d69c9ab8af781a108df4e0a00cdccedc0213ce75afb5',
    'tools/build_native.py': '3a955f9a034b0271248f4e58df5fadb1f2694eaf41025c6b745174d270c4157c',
}
REGRESSION = 'pending_old_client_key_cannot_replay_into_a_successor_on_the_same_attachment'


def regular(root, name):
    path = root / name
    if path.is_symlink() or path.resolve() != root.resolve() / name or not path.is_file() \
            or not 0 < path.stat().st_size <= 16 * 1024**2:
        raise ValueError('Regular bounded client-owner input required: ' + name)
    return path


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def input_names(root):
    crate = root / 'native/wayland-host'
    names = {'native/wayland-host/' + name for name in ('Cargo.toml', 'Cargo.lock', 'build.rs')}
    names.update(('tools/build_wayland_client_owner_android.py', 'tools/build_native.py', 'tools/android_elf.py',
                  'build/host-xkb/out/libxkbcommon.0.dylib'))
    names.update(str(path.relative_to(root)) for path in (crate / 'src').rglob('*')
                 if path.is_file() or path.is_symlink())
    names.update(str(path.relative_to(root)) for path in (crate / 'tests').rglob('*')
                 if path.suffix in ('.rs', '.c', '.py') and '__pycache__' not in path.parts)
    return sorted(names)


def hashes(root):
    return {name: digest(regular(root, name)) for name in input_names(root)}


def fresh_directory(root, relative):
    path = root / relative
    if path.exists() or path.is_symlink() or path.resolve() != root.resolve() / relative:
        raise ValueError('Fresh unredirected candidate directory required: ' + relative)
    path.mkdir(parents=True, exist_ok=False)
    return path


def run(command, root, env, log):
    result = subprocess.run(list(map(str, command)), cwd=root, env=env, text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    with log.open('x') as output:
        output.write('$ ' + ' '.join(map(str, command)) + '\n' + result.stdout)
    return result.returncode, result.stdout


def build(root, ndk):
    root = Path(root).absolute()
    ndk = Path(ndk).absolute()
    properties = ndk / 'source.properties'
    if not properties.is_file() or f'Pkg.Revision = {NDK}' not in properties.read_text():
        raise ValueError('Pinned Android NDK 27.1.12297006 required')
    host = 'darwin-x86_64' if sys.platform == 'darwin' else 'linux-x86_64'
    binaries = ndk / 'toolchains/llvm/prebuilt' / host / 'bin'
    compiler, archiver, readelf = [binaries / name for name in
                                ('aarch64-linux-android28-clang', 'llvm-ar', 'llvm-readelf')]
    cargo = shutil.which('cargo')
    if not cargo or not all(path.is_file() for path in (compiler, archiver, readelf)):
        raise ValueError('Pinned API 28 Android tools and cargo required')
    if {name: digest(regular(root, name)) for name in PROTECTED} != PROTECTED:
        raise ValueError('Canonical JNI/receipt/build producer differs from protected preimage')
    inputs = hashes(root)
    candidate = fresh_directory(root, CANDIDATE)
    work = fresh_directory(root, WORK)
    snapshot = candidate / 'source'
    for name, sha in inputs.items():
        output = snapshot / name
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_bytes(regular(root, name).read_bytes())
        if digest(output) != sha:
            raise ValueError('Native source changed during snapshot: ' + name)
    proof = candidate / 'proof'
    proof.mkdir()
    env = os.environ.copy()
    env.update({'CARGO_HOME': str(root / 'build/cargo-home'),
                'CARGO_TARGET_DIR': str(work / 'host-target'), 'CARGO_TERM_COLOR': 'never',
                'CARGO_ENCODED_RUSTFLAGS': '',
                'LOOPY_TEST_XKBCOMMON': str(snapshot / 'build/host-xkb/out/libxkbcommon.0.dylib')})
    manifest = snapshot / 'native/wayland-host/Cargo.toml'
    test_command = [cargo, 'test', '--locked', '--manifest-path', manifest]
    code, text = run(test_command, snapshot, env, proof / 'host-tests.log')
    results = re.findall(r'test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored;', text)
    if code or sum(int(passed) for passed, _, _ in results) != 75 \
            or any(int(failed) or int(ignored) for _, failed, ignored in results):
        raise RuntimeError('All 75 source-bound native tests must pass')
    red = work / 'red-source'
    shutil.copytree(snapshot / 'native/wayland-host', red)
    server = red / 'src/server.rs'
    fixed = server.read_text()
    before = '        input.require_client();\n        host.state.input_queue = Some(input);'
    if fixed.count(before) != 1:
        raise ValueError('Expected exact owned constructor binding for regression mutant')
    mutant = fixed.replace(before, '        let _ = input; // Controlled removal of client-owner binding.')
    server.write_text(mutant)
    (proof / 'retired-fence-mutant.rs').write_text(mutant)
    red_command = [cargo, 'test', '--locked', '--manifest-path', red / 'Cargo.toml',
                   '--test', 'client_input_lifecycle', REGRESSION, '--', '--nocapture']
    code, text = run(red_command, red, env, proof / 'regression-red.log')
    if code != 101 or 'old-client pending key crossed a real disconnect/focus boundary: [(30, 1)]' not in text \
            or 'test result: FAILED. 0 passed; 1 failed;' not in text:
        raise RuntimeError('Removed-binding mutant must reproduce the real queued-key failure')
    for name, sha in inputs.items():
        if name.startswith('native/wayland-host/'):
            source = red / name.removeprefix('native/wayland-host/')
            expected = hashlib.sha256(mutant.encode()).hexdigest() if name.endswith('/src/server.rs') else sha
            if digest(source) != expected:
                raise ValueError('Controlled RED source changed during compilation: ' + name)
    env.update({'CARGO_TARGET_DIR': str(work / 'android-target'),
                'CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER': str(compiler),
                'CC_aarch64_linux_android': str(compiler), 'AR_aarch64_linux_android': str(archiver),
                'CARGO_ENCODED_RUSTFLAGS': '\x1f'.join(
                    value for flag in LINK_FLAGS for value in ('-C', 'link-arg=' + flag))})
    command = [cargo, 'build', '--locked', '--release', '--target', TARGET, '--manifest-path', manifest]
    code, _ = run(command, snapshot, env, proof / 'android-build.log')
    if code:
        raise RuntimeError('Isolated Android JNI compilation failed; preserved build log')
    compiled = work / 'android-target' / TARGET / 'release/libloopy_wayland.so'
    data = compiled.read_bytes()
    elf = verify_android_elf(data)
    if struct.unpack_from('<H', data, 16)[0] != 3:
        raise ValueError('Android shared JNI ELF required')
    dynamic = subprocess.check_output([readelf, '--dynamic', compiled], text=True)
    symbols = subprocess.check_output([readelf, '--dyn-syms', '--wide', compiled], text=True)
    (proof / 'android-elf.log').write_text(dynamic + '\n' + symbols)
    needed = sorted(set(re.findall(r'\(NEEDED\).*\[([^\]]+)\]', dynamic)))
    exports = sorted(set(re.findall(r'\b(Java_dev_loopy_desktop_NativeBridge_\w+)\b', symbols)))
    if 'Java_dev_loopy_desktop_NativeBridge_key' not in exports:
        raise ValueError('Actual Android JNI keyboard entry point missing')
    if hashes(root) != inputs or hashes(snapshot) != inputs \
            or {name: digest(regular(root, name)) for name in PROTECTED} != PROTECTED:
        raise ValueError('Frozen input or protected canonical changed during isolated build')
    output = candidate / 'arm64-v8a/libloopy_wayland.so'
    output.parent.mkdir()
    with output.open('xb') as artifact:
        artifact.write(data)
    record = {
        'schema': 1, 'kind': 'wayland-client-owner-fence', 'candidate': CANDIDATE,
        'target': TARGET, 'min_sdk': 28, 'ndk': NDK, 'link_flags': list(LINK_FLAGS),
        'command': list(map(str, command)), 'rustc': subprocess.check_output(['rustc', '--version'], text=True).strip(),
        'artifact': {'path': str(output.relative_to(root)), 'sha256': digest(output), 'bytes': len(data)},
        'elf': elf, 'needed': needed, 'jni_exports': exports,
        'inputs': inputs,
        'snapshot': {str((snapshot / name).relative_to(root)): sha for name, sha in inputs.items()},
        'proof_files': {str(path.relative_to(root)): digest(path) for path in sorted(proof.iterdir())},
        'host_tests': {'status': 'passed', 'passed': 75, 'failed': 0, 'ignored': 0,
                       'command': list(map(str, test_command))},
        'regression_red': {'kind': 'controlled-constructor-binding-removal', 'test': REGRESSION,
                           'exit': 101, 'command': list(map(str, red_command))},
        'protected_unchanged': PROTECTED, 'physical_device': False,
    }
    receipt = output.with_suffix('.receipt.json')
    with receipt.open('x') as destination:
        destination.write(json.dumps(record, indent=2, sort_keys=True) + '\n')
    print(json.dumps({'artifact': str(output), 'sha256': digest(output), 'receipt_sha256': digest(receipt),
                      'source_inputs': len(inputs), 'host_tests': 75}))
    return output


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project-root', type=Path, default=ROOT)
    parser.add_argument('--ndk', type=Path, default=Path.home() / 'Library/Android/sdk/ndk' / NDK)
    args = parser.parse_args()
    build(args.project_root, args.ndk)
