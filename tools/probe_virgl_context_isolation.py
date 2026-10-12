#!/usr/bin/env python3
"""Compile the pinned complete renderer and prove both public API failures with GLES pixels."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from tools.build_virgl_android import extract_source
from tools import virgl_context_overlay


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def probe(output):
    if ROOT != Path('/workspace') or os.getuid() != 501 or os.uname().machine != 'aarch64' \
            or Path('/etc/hostname').read_text().strip() != 'loopy-omarchy-build':
        raise ValueError('Named ordinary-user ARM VM required')
    if output.parent != ROOT / 'build' or not output.name.startswith('virgl-context-regression-') \
            or output.exists() or any(path.is_symlink() for path in output.parents):
        raise ValueError('Fresh unredirected regression output required')
    archive = ROOT / 'build/third-party/virgl/virglrenderer.tar.gz'
    lock = ROOT / 'third_party/virgl.lock.json'
    if sha(archive) != json.loads(lock.read_text())['sources']['virglrenderer']['sha256']:
        raise ValueError('Pinned source archive required')
    inputs = {str(path.relative_to(ROOT)): sha(path) for path in
              (archive, lock, Path(__file__), Path(virgl_context_overlay.__file__),
               ROOT / 'tools/build_virgl_android.py', ROOT / 'tests/native/virgl_context_isolation.c')}
    output.mkdir()
    baseline = extract_source(archive, output / 'baseline-source')
    fixed = output / 'fixed-source'
    shutil.copytree(baseline, fixed)
    virgl_context_overlay.apply(fixed)
    env = dict(os.environ, PYTHONPATH='/workspace/build/virgl/venv/lib/python3.14/site-packages',
               PYTHONDONTWRITEBYTECODE='1', EGL_PLATFORM='surfaceless', LIBGL_ALWAYS_SOFTWARE='1')
    commands, cases, dependencies, binaries = {}, [], {}, {}
    for name, source in (('baseline', baseline), ('fixed', fixed)):
        build = output / (name + '-build')
        setup = [sys.executable, '-B', '-m', 'mesonbuild.mesonmain', 'setup', str(build), str(source),
                 '--buildtype=release', '-Ddefault_library=shared', '-Dplatforms=egl', '-Dvenus=false',
                 '-Ddrm-renderers=[]', '-Dvideo=false', '-Dtests=false', '-Dfuzzer=false', '-Dtracing=none']
        compile_renderer = ['ninja', '-j', '4', '-C', str(build)]
        executable = output / (name + '-probe')
        compile_probe = ['cc', '-std=c11', '-Wall', '-Wextra', '-Werror', '-include', str(build / 'config.h'),
                         *['-I' + str(source / path) for path in
                           ('src', 'src/gallium/include', 'src/mesa/pipe', 'src/mesa', 'src/mesa/compat')],
                         '-I' + str(build / 'src'), str(ROOT / 'tests/native/virgl_context_isolation.c'),
                         '-L' + str(build / 'src'), '-Wl,-rpath,' + str(build / 'src'),
                         '-lvirglrenderer', '-lepoxy', '-o', str(executable)]
        commands[name] = [setup, compile_renderer, compile_probe]
        with (output / (name + '-build.log')).open('x') as log:
            for command in commands[name]:
                subprocess.run(command, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
        libraries = sorted((build / 'src').glob('libvirglrenderer.so.*'))
        library = next(path for path in libraries if not path.is_symlink())
        binaries[name] = {'library_sha256': sha(library), 'probe_sha256': sha(executable),
                          'compile_commands_sha256': sha(build / 'compile_commands.json')}
        loaded = subprocess.check_output(['ldd', str(executable)], env=env, text=True)
        for path in re.findall(r'(?:=> )?(/[^\s]+) \(', loaded):
            actual = Path(path).resolve(strict=True)
            dependencies[str(actual)] = {'sha256': sha(actual), 'bytes': actual.stat().st_size}
        for case in ('caps', 'create', 'repeat'):
            result = subprocess.run([str(executable), case], env=env, capture_output=True, text=True, timeout=15)
            text = result.stdout + result.stderr
            (output / (name + '-' + case + '.log')).write_text(text)
            if name == 'baseline':
                if result.returncode != 1 or 'Unknown 1286' not in text or 'failed to dispatch CLEAR: 22' not in text:
                    raise ValueError('Actual baseline context failure was not reproduced: ' + case)
            elif result.returncode != 0 or 'pixels=51,102,153,255 PASS' not in text or 'context error' in text:
                raise ValueError('Actual fixed context/pixel boundary failed: ' + case)
            cases.append({'variant': name, 'case': case, 'exit': result.returncode, 'stdout': result.stdout,
                          'stderr': result.stderr, 'log_sha256': sha(output / (name + '-' + case + '.log'))})
    if inputs != {name: sha(ROOT / name) for name in inputs}:
        raise ValueError('Regression inputs changed during compilation')
    snapshot = {str(path.relative_to(ROOT)): sha(path) for path in sorted(output.rglob('*')) if path.is_file()}
    record = {'schema': 1, 'status': 'passed', 'inputs': inputs, 'cases': cases, 'commands': commands,
              'binaries': binaries, 'runtime_dependencies': dependencies, 'snapshot': snapshot,
              'api_baseline_sha256': sha(baseline / 'src/virglrenderer.c'),
              'api_fixed_sha256': sha(fixed / 'src/virglrenderer.c'), 'physical_device': False,
              'hardware_gpu': False, 'uid': os.getuid(), 'architecture': 'aarch64',
              'evidence_boundary': 'Full pinned renderer C, actual surfaceless Mesa GLES contexts, real textures/CLEAR/RGBA readback; ARM VM llvmpipe, not Android Adreno acceptance.'}
    (output / 'regression.json').write_text(json.dumps(record, indent=2) + '\n')
    print(json.dumps({'status': 'passed', 'baseline_failures': 3, 'fixed_pixel_cases': 3,
                      'receipt_sha256': sha(output / 'regression.json')}))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    probe(parser.parse_args().output.absolute())
