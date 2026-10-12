"""Select a matched publication JNI without rewriting a released native artifact."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

from tools import cache_files_inputs as gate

ROOT = Path(__file__).resolve().parents[1]


class CacheFilesCandidateTests(unittest.TestCase):
    def prepare(self, root):
        for name in gate.CACHE_SOURCES:
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, path)
        canonical = root / 'build/native/arm64-v8a/libloopy_files.so'
        canonical.parent.mkdir(parents=True)
        shutil.copyfile(ROOT / 'build/native/arm64-v8a/libloopy_files.so', canonical)
        canonical.with_suffix('.receipt.json').write_text('RELEASED_RECEIPT\n')
        candidate = root / 'build/cache-files-watchdog-test/libloopy_files.so'
        candidate.parent.mkdir(parents=True)
        shutil.copyfile(canonical, candidate)
        record = {'schema': 1, 'ndk': '27.1.12297006', 'min_sdk': 28,
                  'sha256': gate.digest(candidate), 'bytes': candidate.stat().st_size,
                  'inputs': {name: gate.digest(root / name) for name in gate.CACHE_SOURCES}}
        candidate.with_suffix('.receipt.json').write_text(json.dumps(record))
        return canonical, candidate

    def test_explicit_candidate_is_selected_and_canonical_release_preserved(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); canonical, candidate = self.prepare(root)
            before = (canonical.read_bytes(), canonical.with_suffix('.receipt.json').read_bytes())
            artifact, inputs = gate.checked_inputs(root, 'build/cache-files-watchdog-test')
            self.assertEqual(artifact, candidate)
            self.assertIn(candidate.with_suffix('.receipt.json'), inputs)
            self.assertNotIn(canonical, inputs)
            self.assertEqual(before, (canonical.read_bytes(), canonical.with_suffix('.receipt.json').read_bytes()))
            with self.assertRaises(ValueError): gate.checked_inputs(root)

    def test_candidate_is_required_bounded_and_not_redirectable(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); _, candidate = self.prepare(root)
            for selected in ('build/cache-files-missing', '../outside', '/tmp/other',
                             'build/native/arm64-v8a', ''):
                with self.subTest(selected=selected), self.assertRaises(ValueError):
                    gate.checked_inputs(root, selected)
            old = candidate.read_bytes(); candidate.write_bytes(old + b'drift')
            with self.assertRaises(ValueError): gate.checked_inputs(root, candidate.parent)
            candidate.write_bytes(old)
            source = root / gate.CACHE_SOURCES[0]; source.write_bytes(source.read_bytes() + b'drift')
            with self.assertRaises(ValueError): gate.checked_inputs(root, candidate.parent)
            source.write_bytes((ROOT / gate.CACHE_SOURCES[0]).read_bytes())
            candidate.unlink(); candidate.symlink_to(ROOT / 'build/native/arm64-v8a/libloopy_files.so')
            with self.assertRaises(ValueError): gate.checked_inputs(root, candidate.parent)
            candidate.unlink(); shutil.copyfile(ROOT / 'build/native/arm64-v8a/libloopy_files.so', candidate)
            destination = root / 'saved'; candidate.parent.rename(destination)
            candidate.parent.symlink_to(destination, target_is_directory=True)
            with self.assertRaises(ValueError): gate.checked_inputs(root, candidate.parent)


if __name__ == '__main__': unittest.main()
