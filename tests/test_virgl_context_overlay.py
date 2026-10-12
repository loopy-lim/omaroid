"""Fail closed on drift/reapplication; actual GLES behavior is in the native probe."""
from pathlib import Path
import tempfile
import unittest

from tools import virgl_context_overlay
from tools.build_virgl_android import extract_source

ROOT = Path(__file__).resolve().parents[1]


class ContextOverlayTests(unittest.TestCase):
    def test_unpinned_input_is_rejected_without_mutation(self):
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder)
            api = source / 'src/virglrenderer.c'
            api.parent.mkdir()
            api.write_bytes(b'changed upstream context API')
            with self.assertRaisesRegex(RuntimeError, 'Pinned context API'):
                virgl_context_overlay.apply(source)
            self.assertEqual(api.read_bytes(), b'changed upstream context API')

    def test_reapplication_is_rejected_without_mutation(self):
        with tempfile.TemporaryDirectory() as folder:
            source = extract_source(ROOT / 'build/third-party/virgl/virglrenderer.tar.gz', Path(folder) / 'source')
            paths = virgl_context_overlay.apply(source)
            api = source / 'src/virglrenderer.c'
            self.assertEqual(paths, (api,))
            before = api.read_bytes()
            with self.assertRaisesRegex(RuntimeError, 'Pinned context API'):
                virgl_context_overlay.apply(source)
            self.assertEqual(api.read_bytes(), before)


if __name__ == '__main__':
    unittest.main()
