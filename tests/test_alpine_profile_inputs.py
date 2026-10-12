"""Reject mixed shell versions and corrupted prepared Alpine caches."""
from pathlib import Path
import shutil
import tempfile
import unittest

from tools.alpine_profile_inputs import checked_inputs

ROOT = Path(__file__).resolve().parents[1]


class AlpineProfileInputsTests(unittest.TestCase):
    def test_actual_native_payload_has_complete_provenance(self):
        self.assertGreaterEqual(len(checked_inputs(ROOT)), 5)

    def test_changed_asset_is_rejected_before_source_or_device_access(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); assets = root / 'android/assets'; assets.mkdir(parents=True)
            original = ROOT / 'android/assets/alpine-profile.tar.gz'
            shutil.copyfile(original.with_name('alpine-profile.provenance.json'), assets / 'alpine-profile.provenance.json')
            data = bytearray(original.read_bytes()); data[len(data) // 2] ^= 1
            (assets / original.name).write_bytes(data)
            with self.assertRaises(ValueError): checked_inputs(root)

    def test_project_without_the_optional_payload_is_supported(self):
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(checked_inputs(Path(directory)), [])
