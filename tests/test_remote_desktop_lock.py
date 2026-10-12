"""Dependency lock rejects stale indexes before changing any package identity."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class RemoteDesktopLockTests(unittest.TestCase):
    def setUp(self):
        self.assertTrue((ROOT / 'tools/extend_remote_lock.py').is_file(), 'remote package lock extension is missing')
        from tools import extend_remote_lock
        self.tool = extend_remote_lock
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.workspace = Path(self.temp.name)
        (self.workspace / 'third_party').mkdir()
        (self.workspace / 'build/guest/indexes').mkdir(parents=True)
        for name in ('main', 'community'):
            shutil.copyfile(ROOT / f'build/guest/indexes/{name}-APKINDEX.tar.gz',
                            self.workspace / f'build/guest/indexes/{name}-APKINDEX.tar.gz')
        shutil.copyfile(ROOT / 'third_party/desktop.lock.json', self.workspace / 'third_party/desktop.lock.json')

    def test_real_pinned_closure_keeps_existing_packages(self):
        lock, added, repositories = self.tool.plan_extension(self.workspace)
        self.assertIn('remmina', {p['P'] for p in added} | {p['name'] for p in lock['packages']})
        existing = {p['name']: p['version'] for p in lock['packages']}
        for item in added:
            self.assertNotIn(item['P'], existing)
            self.assertIn(repositories[item['P']], ('main', 'community'))

    def test_any_corrupt_pinned_index_is_rejected_without_lock_mutation(self):
        path = self.workspace / 'third_party/desktop.lock.json'
        original = path.read_bytes()
        for name in ('main', 'community'):
            index = self.workspace / f'build/guest/indexes/{name}-APKINDEX.tar.gz'
            data = index.read_bytes()
            index.write_bytes(data[:-1] + bytes([data[-1] ^ 1]))
            with self.assertRaises(ValueError):
                self.tool.plan_extension(self.workspace)
            self.assertEqual(path.read_bytes(), original)
            index.write_bytes(data)


if __name__ == '__main__':
    unittest.main()
