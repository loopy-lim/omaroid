"""APK build inputs must retain signed package provenance and the source helper copies."""
from pathlib import Path
import json
import os
import shutil
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class OmarchyRemoteInputsTests(unittest.TestCase):
    def require_base_bundle(self):
        from tools.omarchy_catalog import BUNDLE
        if not all(os.path.lexists(ROOT / BUNDLE / name) for name in ('receipt.json', 'manifest.json')):
            self.skipTest('requires the verified base Omarchy rootfs bundle')

    def tracked_provenance(self):
        from tools.omarchy_remote_inputs import checked_provenance
        return checked_provenance(ROOT)

    def test_actual_cache_sources_and_producer_are_verified_before_packaging(self):
        receipt = json.loads((ROOT / 'android/assets/omarchy-remote-client.provenance.json').read_text())
        self.assertTrue('trusted_icons' in receipt, 'signed public raw icon caches are missing')
        self.assertEqual(set(receipt['trusted_icons']['themes']), {'Adwaita', 'hicolor'})
        self.assertEqual(self.tracked_provenance(), receipt)
        self.require_base_bundle()
        from tools.omarchy_remote_inputs import checked_inputs
        paths = checked_inputs(ROOT)
        self.assertIn(ROOT / 'tools/omarchy_remote_icons.py', paths)

    def test_actual_remote_assets_are_verified_and_included_as_build_inputs(self):
        self.assertTrue((ROOT / 'tools/omarchy_remote_inputs.py').is_file(), 'remote client build verification is missing')
        self.assertEqual(self.tracked_provenance()['selected_plugins'], ['RDP', 'VNC'])
        from tools.omarchy_remote_inputs import checked_sources, checked_inputs
        self.assertIn(ROOT / 'guest/desktop/usr/local/lib/omaroid/remote_connections.py', checked_sources(ROOT))
        self.require_base_bundle()
        paths = checked_inputs(ROOT)
        self.assertIn(ROOT / 'android/assets/omarchy-remote-client.tar.gz', paths)
        self.assertIn(ROOT / 'guest/desktop/usr/local/lib/omaroid/remote_connections.py', paths)
        self.assertIn(ROOT / 'third_party/omarchy-remote-signing-key.asc', paths)

    def test_provenance_rejects_materialized_bytes_not_backed_by_archive(self):
        import tarfile
        import tools.omarchy_remote_inputs as tool
        from tools.prepare_omarchy_remote import ASSET, PROVENANCE, INVENTORY
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            for source in (ASSET, PROVENANCE, INVENTORY, 'third_party/omarchy-remote-signing-key.asc', 'tools/omarchy_remote_icons.py'):
                (folder / source).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(ROOT / source, folder / source)
            tool.checked_provenance(folder)
            provenance = folder / PROVENANCE
            data = json.loads(provenance.read_text())
            before, after = str(data['materialized_bytes']).encode(), str(data['materialized_bytes'] + 1).encode()
            data['materialized_bytes'] += 1
            provenance.write_text(json.dumps(data))
            inventory = folder / INVENTORY
            inventory.write_bytes(inventory.read_bytes().replace(before, after))
            with self.assertRaisesRegex(ValueError, 'inventory'):
                tool.checked_provenance(folder)

    def test_stale_derived_helper_is_rejected_before_packaging(self):
        self.assertTrue((ROOT / 'tools/omarchy_remote_inputs.py').is_file(), 'remote client build verification is missing')
        from tools.omarchy_remote_inputs import checked_sources
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for directory in ('android/assets/omarchy-bridge', 'guest/desktop/usr/local/lib/omaroid'):
                (root / directory).mkdir(parents=True)
                for name in ('remote_connections.py', 'remote_desktop.py'):
                    shutil.copyfile(ROOT / 'guest/desktop/usr/local/lib/omaroid' / name, root / directory / name)
            path = root / 'android/assets/omarchy-bridge/remote_connections.py'
            original = path.read_bytes(); path.write_bytes(original + b'\n# stale\n')
            with self.assertRaises(ValueError): checked_sources(root)
            self.assertEqual(path.read_bytes(), original + b'\n# stale\n')

    def test_native_library_resolution_rejects_missing_or_cyclic_inputs(self):
        from tools.omarchy_remote_elf import resolve_library
        base = {'usr/lib/libc.so.6': {'kind': 'file'}}
        self.assertEqual(resolve_library('libc.so.6', {}, base), 'usr/lib/libc.so.6')
        with self.assertRaises(ValueError): resolve_library('libvncclient.so.1', {}, base)
        cycle = {'usr/lib/libvncclient.so.1': {'kind': 'symlink', 'target': 'usr/lib/libvncclient.so.1'}}
        with self.assertRaises(ValueError): resolve_library('libvncclient.so.1', cycle, base)


if __name__ == '__main__':
    unittest.main()
