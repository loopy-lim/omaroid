"""Translate the captured Hyprland broadcast shader with the pinned real translator."""
import argparse
import hashlib
import importlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / 'tests/native/virgl_shader_broadcast.c'


def translation_check(source, work):
    """Compile upstream parser/translator for the host; no GL driver is substituted."""
    source, work = Path(source), Path(work)
    version = (source / 'src/virgl-version.h.meson').read_text()
    for label, value in (('MAJOR', '1'), ('MINOR', '3'), ('MICRO', '0')):
        version = version.replace(f'@VIRGL_{label}_VERSION@', value)
    (work / 'virgl-version.h').write_text(version)
    config = work / 'config.h'
    config.write_text('#define UTIL_ARCH_LITTLE_ENDIAN 1\n#define UTIL_ARCH_BIG_ENDIAN 0\n'
                      '#define HAVE___BUILTIN_BSWAP32 1\n#define HAVE___BUILTIN_BSWAP64 1\n'
                      '#define HAVE___BUILTIN_CLZ 1\n#define HAVE___BUILTIN_CLZLL 1\n'
                      '#define HAVE___BUILTIN_EXPECT 1\n#define HAVE___BUILTIN_FFS 1\n'
                      '#define HAVE___BUILTIN_FFSLL 1\n#define HAVE___BUILTIN_POPCOUNT 1\n'
                      '#define HAVE___BUILTIN_POPCOUNTLL 1\n')
    auxiliary = source / 'src/gallium/auxiliary'
    generator = auxiliary / 'util/u_format_table.py'
    python = ROOT / 'build/virgl/venv/bin/python3'
    enums = subprocess.run([str(python if python.is_file() else sys.executable),
                            str(generator), str(auxiliary / 'util/u_format.yaml'), '--enums'],
                           capture_output=True, text=True, check=True)
    (work / 'u_format_gen.h').write_text(enums.stdout)
    table = subprocess.run([str(python if python.is_file() else sys.executable),
                            str(generator), str(auxiliary / 'util/u_format.yaml')],
                           capture_output=True, text=True, check=True)
    format_table = work / 'u_format_table.c'
    format_table.write_text(table.stdout)
    files = [source / 'src/vrend/vrend_shader.c']
    files.extend(auxiliary / 'tgsi' / f'tgsi_{name}.c' for name in
                 ('text', 'build', 'strings', 'sanity', 'parse', 'info', 'iterate', 'scan', 'util', 'dump'))
    files.extend([auxiliary / 'cso_cache/cso_hash.c', auxiliary / 'cso_cache/cso_cache.c',
                  source / 'src/mesa/util/u_debug.c',
                  source / 'src/mesa/util/os_misc.c', format_table])
    includes = [work, source / 'src', source / 'src/vrend', source / 'src/mesa',
                source / 'src/mesa/compat',
                source / 'src/mesa/pipe', source / 'src/mesa/util', auxiliary / 'util',
                source / 'src/gallium/include', auxiliary]
    executable = work / 'shader-broadcast'
    command = [shutil.which('cc'), '-std=c11', '-O1', '-DNDEBUG', '-DHAVE_CONFIG_H',
               '-include', str(config),
               '-D_GNU_SOURCE', '-D_DARWIN_C_SOURCE', '-o', str(executable), str(FIXTURE)]
    command.extend(f'-I{path}' for path in includes)
    command.extend(map(str, files))
    command.append('-lm')
    compiled = subprocess.run(command, capture_output=True, text=True)
    if compiled.returncode:
        raise RuntimeError('Native shader regression compilation failed:\n' + compiled.stderr)
    return subprocess.run([str(executable)], capture_output=True, text=True)


class VirglShaderOverlayTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.work = Path(self.directory.name)
        self.overlay = importlib.import_module('tools.virgl_shader_overlay')

    def source(self, content):
        shader = self.work / 'source/src/vrend/vrend_shader.c'
        shader.parent.mkdir(parents=True)
        shader.write_bytes(content)
        return shader

    def test_changed_source_is_rejected_before_any_write(self):
        shader = self.source(b'changed upstream shader')
        with self.assertRaisesRegex(RuntimeError, 'Pinned shader'):
            self.overlay.apply(self.work / 'source')
        self.assertEqual(shader.read_bytes(), b'changed upstream shader')

    def test_actual_pinned_translator_preserves_broadcast_and_dual_source_modes(self):
        from tools.build_virgl_android import extract_source
        archive = ROOT / 'build/third-party/virgl/virglrenderer.tar.gz'
        if not archive.is_file():
            self.skipTest('Pinned source cache required; run tools/build_virgl_android.py first')
        lock = json.loads((ROOT / 'third_party/virgl.lock.json').read_text())
        self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(),
                         lock['sources']['virglrenderer']['sha256'])
        source = extract_source(archive, self.work / 'source')
        paths = self.overlay.apply(source)
        self.assertEqual(paths, (source / 'src/vrend/vrend_shader.c',))
        result = translation_check(source, self.work)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('32 cases, 0 failures', result.stdout)
        before = paths[0].read_bytes()
        with self.assertRaisesRegex(RuntimeError, 'Pinned shader'):
            self.overlay.apply(source)
        self.assertEqual(paths[0].read_bytes(), before)


if __name__ == '__main__':
    if '--source' in sys.argv:
        parser = argparse.ArgumentParser()
        parser.add_argument('--source', type=Path, required=True)
        args = parser.parse_args()
        with tempfile.TemporaryDirectory() as work:
            result = translation_check(args.source, work)
            print(result.stdout, end='')
            print(result.stderr, end='', file=sys.stderr)
            sys.exit(result.returncode)
    unittest.main()
