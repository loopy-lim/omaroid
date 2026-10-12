"""The frozen consumer must reject tampering and redirection before APK selection."""
from pathlib import Path
import shutil
import tempfile
import unittest

from tools import virgl_context_inputs as gate

ROOT = Path(__file__).resolve().parents[1]


class ContextInputTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.directory = tempfile.TemporaryDirectory(dir=ROOT / 'build', prefix='virgl-gate-test-')
        cls.root = Path(cls.directory.name)
        cls.artifact, paths = gate.checked_inputs(ROOT, gate.CANDIDATE)
        for source in paths:
            target = cls.root / source.relative_to(ROOT)
            target.parent.mkdir(parents=True, exist_ok=True)
            if source.is_symlink():
                target.symlink_to(source.readlink())
            else:
                shutil.copyfile(source, target)

    @classmethod
    def tearDownClass(cls):
        cls.directory.cleanup()

    def test_valid_complete_closure_accepts_exact_candidate(self):
        artifact, paths = gate.checked_inputs(self.root, gate.CANDIDATE)
        self.assertEqual(artifact.relative_to(self.root), self.artifact.relative_to(ROOT))
        self.assertGreater(len(paths), 1500)

    def test_changed_api_is_rejected_even_when_library_is_unchanged(self):
        api = self.root / gate.CANDIDATE / 'work/virgl-source/virglrenderer-virglrenderer-1.3.0/src/virglrenderer.c'
        original = api.read_bytes()
        try:
            api.write_bytes(original + b'\n/* uncompiled drift */\n')
            with self.assertRaisesRegex(ValueError, 'identity differs'):
                gate.checked_inputs(self.root, gate.CANDIDATE)
        finally:
            api.write_bytes(original)

    def test_additional_prepared_source_is_rejected(self):
        extra = self.root / gate.CANDIDATE / 'work/virgl-source/virglrenderer-virglrenderer-1.3.0/uncompiled.c'
        try:
            extra.write_text('int injected_source;\n')
            with self.assertRaisesRegex(ValueError, 'Extra or missing prepared'):
                gate.checked_inputs(self.root, gate.CANDIDATE)
        finally:
            extra.unlink()

    def test_same_bytes_artifact_symlink_and_old_candidate_are_rejected(self):
        artifact = self.root / self.artifact.relative_to(ROOT)
        backup = artifact.with_suffix('.saved')
        artifact.rename(backup)
        try:
            artifact.symlink_to(backup.name)
            with self.assertRaisesRegex(ValueError, 'source link'):
                gate.checked_inputs(self.root, gate.CANDIDATE)
        finally:
            artifact.unlink()
            backup.rename(artifact)
        with self.assertRaisesRegex(ValueError, 'Exact approved'):
            gate.checked_inputs(self.root, 'build/virgl-context-isolation-20261008-01')


if __name__ == '__main__':
    unittest.main()
