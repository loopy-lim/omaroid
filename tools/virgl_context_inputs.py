"""Accept only the isolated, source-bound context fix and its actual GLES regression."""
import hashlib
import json
from pathlib import Path, PurePosixPath
import struct
try:
    from tools.android_elf import verify_android_elf
    from tools import virgl_context_overlay
except ModuleNotFoundError:
    from android_elf import verify_android_elf
    import virgl_context_overlay

CANDIDATE = 'build/virgl-context-isolation-20261008-02'
PROOF = 'build/virgl-context-regression-20261008-02'
PROOF_SHA = 'af8b323e76aaf9a276470d1b3451fc67368a60fb53ce8755097bd2a521cfb1c2'
BINARY_SHA = '794e985096898cc508933d97375dcfd36667eb19c6fa3a7b84785666ff0d1ffa'
RECEIPT_SHA = '68478a0486d818b726a4a6f7e3b0fde04f7485b246ea4892008e742694e6a63f'
NOTICE_SHA = '9b73a665a5dee1cc8233eeb46a59e71d671289c8beeba6a7dec1fdbad343d188'
API_SHA = '77299dfef263d6f2946063b7ade287ac04c6c06d836d9aa3d98f24af6b648ee2'


def digest(path):
    with Path(path).open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def checked_inputs(root, candidate):
    root = Path(root).absolute()
    selected = Path(candidate)
    selected = selected if selected.is_absolute() else root / selected
    if selected != root / CANDIDATE:
        raise ValueError('Exact approved isolated VirGL context candidate required')
    inputs = []

    def regular(name, sha=None, internal=None, maximum=128 * 1024**2):
        relative = PurePosixPath(name)
        if relative.is_absolute() or '..' in relative.parts or '\\' in name:
            raise ValueError('Project relative VirGL context input required')
        path = root / name
        if any(parent.is_symlink() for parent in path.parents if parent != root):
            raise ValueError('Redirected VirGL context input parent')
        if not path.is_file() or not 0 <= path.stat().st_size <= maximum:
            raise ValueError('Bounded regular VirGL context input required: ' + name)
        if path.is_symlink() and (internal is None or path.readlink().is_absolute()
                                 or not path.resolve().is_relative_to(root / internal)):
            raise ValueError('Escaping VirGL context source link')
        if sha is not None and digest(path) != sha:
            raise ValueError('VirGL context input identity differs: ' + name)
        inputs.append(path)
        return path

    proof = json.loads(regular(PROOF + '/regression.json', PROOF_SHA, maximum=1024**2).read_text())
    if proof.get('schema') != 1 or proof.get('status') != 'passed' or proof.get('architecture') != 'aarch64' \
            or proof.get('uid') != 501 or proof.get('physical_device') is not False \
            or proof.get('hardware_gpu') is not False or proof.get('api_fixed_sha256') != API_SHA \
            or proof.get('api_baseline_sha256') != virgl_context_overlay.SOURCE_SHA256:
        raise ValueError('Matched real GLES context regression required')
    cases = proof.get('cases', [])
    if len(cases) != 6 or {(case['variant'], case['case']) for case in cases} != {
            (variant, case) for variant in ('baseline', 'fixed') for case in ('caps', 'create', 'repeat')}:
        raise ValueError('Both independent public context boundaries must be exercised')
    for case in cases:
        if case['variant'] == 'baseline':
            if case['exit'] != 1 or 'Unknown 1286' not in case['stderr'] \
                    or 'failed to dispatch CLEAR: 22' not in case['stderr']:
                raise ValueError('Baseline real GL framebuffer failure missing')
        elif case['exit'] != 0 or 'pixels=51,102,153,255 PASS' not in case['stdout']:
            raise ValueError('Fixed real texture readback missing')
    for name, sha in proof['inputs'].items():
        regular(name, sha)
    for name, sha in proof['snapshot'].items():
        if not name.startswith(PROOF + '/'):
            raise ValueError('Regression snapshot escapes frozen proof')
        regular(name, sha, internal=PROOF)
    actual = {str(path.relative_to(root)) for path in (root / PROOF).rglob('*') if path.is_file()}
    if actual != set(proof['snapshot']) | {PROOF + '/regression.json'}:
        raise ValueError('Extra or missing frozen GLES proof input')

    artifact = regular(CANDIDATE + '/arm64-v8a/libvirgl_server.so', BINARY_SHA)
    record = json.loads(regular(CANDIDATE + '/arm64-v8a/libvirgl_server.receipt.json', RECEIPT_SHA,
                               maximum=1024**2).read_text())
    if record.get('schema_version') != 1 or record['artifact']['path'] != str(artifact.relative_to(root)) \
            or record['artifact']['sha256'] != BINARY_SHA or record['artifact']['bytes'] != artifact.stat().st_size \
            or record['context_isolation_regression'] != {'path': PROOF + '/regression.json', 'sha256': PROOF_SHA}:
        raise ValueError('Exact Android context server identity required')
    data = artifact.read_bytes()
    if verify_android_elf(data) != record['android_elf'] or struct.unpack_from('<H', data, 16)[0] != 3:
        raise ValueError('Matched Android PIE alignment required')
    offset = struct.unpack_from('<Q', data, 32)[0]
    count = struct.unpack_from('<H', data, 56)[0]
    interpreters = []
    for index in range(count):
        kind, _, start, _, _, length, _, _ = struct.unpack_from('<IIQQQQQQ', data, offset + index * 56)
        if kind == 3:
            interpreters.append(data[start:start + length])
    if interpreters != [b'/system/bin/linker64\0']:
        raise ValueError('Actual Android linker interpreter required')
    lock = json.loads(regular('third_party/virgl.lock.json').read_text())
    if record['lock'] != lock or set(record['artifact']['needed']) != {'libm.so', 'libdl.so', 'libc.so'}:
        raise ValueError('Pinned existing VirGL lock and Android dependencies required')
    for name, sha in record['inputs'].items():
        regular(name, sha)
    for group in ('source_overlay_sha256', 'prepared_source_sha256', 'compiled_command_inputs'):
        for name, sha in record[group].items():
            if not name.startswith(CANDIDATE + '/'):
                raise ValueError('Prepared Android source escapes candidate')
            regular(name, sha, internal=CANDIDATE)
    sources = {str(path.relative_to(root)) for folder in ('virgl-source', 'epoxy-source')
               for path in (root / CANDIDATE / 'work' / folder).rglob('*') if path.is_file()}
    if sources != set(record['prepared_source_sha256']):
        raise ValueError('Extra or missing prepared Android source')
    api = CANDIDATE + '/work/virgl-source/virglrenderer-virglrenderer-1.3.0/src/virglrenderer.c'
    if record['source_overlay_sha256'].get(api) != API_SHA:
        raise ValueError('Android API differs from actual GLES regression')
    notices = {
        'COPYING-virglrenderer': record['prepared_source_sha256'][CANDIDATE + '/work/virgl-source/virglrenderer-virglrenderer-1.3.0/COPYING'],
        'COPYING-libepoxy': record['prepared_source_sha256'][CANDIDATE + '/work/epoxy-source/libepoxy-1.5.10/COPYING'],
        'Termux-LICENSE.md': lock['termux_license']['sha256'], 'NOTICE.md': NOTICE_SHA,
    }
    if {path.name for path in (root / CANDIDATE / 'notices').iterdir()} != set(notices):
        raise ValueError('Complete isolated source notices required')
    for name, sha in notices.items():
        regular(CANDIDATE + '/notices/' + name, sha)
    regular('tools/virgl_context_inputs.py')
    return artifact, sorted(set(inputs))


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project-root', type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument('--candidate', type=Path, required=True)
    args = parser.parse_args()
    artifact, inputs = checked_inputs(args.project_root, args.candidate)
    print(json.dumps({'artifact': str(artifact), 'sha256': digest(artifact), 'inputs': len(inputs)}))
