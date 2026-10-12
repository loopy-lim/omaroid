"""Mesa's EGL frontend must match its Gallium library, not merely exist by name."""
import json
from pathlib import Path
import unittest
from tools import prepare_desktop, prepare_guest

ROOT = Path(__file__).resolve().parents[1]


class GraphicsPackagingTests(unittest.TestCase):
    def test_dri_frontend_is_pinned_to_same_mesa_build_and_dependency_closure(self):
        lock = prepare_desktop.load_desktop_lock()
        packages = {p['name']: p for p in lock['packages']}
        self.assertIn('mesa-dri-gallium', lock['requested'])
        driver = packages['mesa-dri-gallium']
        mesa = packages['mesa']
        self.assertEqual(driver['version'], mesa['version'])
        self.assertEqual(driver['source_commit'], mesa['source_commit'])
        self.assertIn('mesa=' + mesa['version'], driver['dependencies'])
        cache = ROOT / 'build/desktop/packages' / (driver['name'] + '-' + driver['version'] + '.apk')
        if cache.is_file():
            import io
            import tarfile
            data = prepare_guest.verify_apk(cache.read_bytes(), driver)
            with tarfile.open(fileobj=io.BytesIO(data)) as archive:
                names = {m.name for m in archive}
            self.assertIn('usr/lib/dri/swrast_dri.so', names)
            self.assertIn('usr/lib/dri/libdril_dri.so', names)


if __name__ == '__main__':
    unittest.main()
