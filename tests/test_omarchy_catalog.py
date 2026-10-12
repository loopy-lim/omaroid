"""Trusted image metadata is bounded and preserves 64-bit dimensions."""
import importlib
import hashlib
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
FIELDS = {'schema': '1', 'id': 'omarchy-1c4bcab5564c613a', 'name': 'Omarchy Arch ARM64',
          'release': '4.0.0.alpha', 'architecture': 'arm64-v8a', 'format': 'zstd-pax',
          'omarchy_commit': '81145eb1fd41532fcae4310b26f860608e2eaf82',
          'archive_sha256': '1c4bcab5564c613a3dcc40b564d76183431c70b0c76af2ecad6a8bc5ae2ad66e',
          'archive_bytes': '2619367366', 'materialized_bytes': '8557922249', 'entries': '254715',
          'packages': '921', 'original_requests': '158'}


def encode(fields=FIELDS): return ''.join(key + '=' + value + '\n' for key, value in fields.items()).encode()


@unittest.skipUnless((JDK / 'javac').is_file(), 'host JDK required')
class OmarchyCatalogTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.folder = tempfile.TemporaryDirectory(prefix='loopy-catalog-java-'); cls.addClassCleanup(cls.folder.cleanup)
        sources = [ROOT / 'tests/java/OmarchyCatalogTests.java']
        implementation = ROOT / 'android/src/dev/loopy/desktop/OmarchyRuntimeCatalog.java'
        if implementation.is_file():
            sources += [implementation, *[ROOT / 'android/src/dev/loopy/desktop' / name for name in
                                         ('ArchRootfsInstaller.java', 'ArchTarArchive.java', 'ZstdInputStream.java')]]
        result = subprocess.run([str(JDK / 'javac'), '-encoding', 'UTF-8', '-d', cls.folder.name, *map(str, sources)], capture_output=True, text=True)
        if result.returncode: raise AssertionError(result.stdout + result.stderr)

    def execute(self, content, mode='reject'):
        fixture = Path(self.folder.name) / 'catalog.properties'; fixture.write_bytes(content)
        result = subprocess.run([str(JDK / 'java'), '-cp', self.folder.name, 'dev.loopy.desktop.OmarchyCatalogTests', mode, str(fixture)], capture_output=True, text=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS catalog ' + mode, result.stdout)

    def test_full_image_64_bit_catalog_is_read_exactly(self): self.execute(encode(), 'accept')
    def test_unknown_duplicate_or_missing_keys_are_rejected(self):
        for content in (encode() + b'archive_bytes=10\n', encode() + b'download_url=https://example.invalid\n', encode({key: value for key, value in FIELDS.items() if key != 'original_requests'})):
            with self.subTest(content=content[-60:]): self.execute(content)
    def test_wrong_architecture_format_hash_and_original_scope_are_rejected(self):
        for key, value in [('architecture', 'x86_64'), ('format', 'gzip'), ('archive_sha256', 'bad'), ('original_requests', '157'), ('id', '../other'), ('omarchy_commit', 'unknown')]:
            with self.subTest(key=key): self.execute(encode({**FIELDS, key: value}))
    def test_overflow_zero_negative_or_oversized_inventory_is_rejected(self):
        for key, value in [('archive_bytes', '9223372036854775808'), ('materialized_bytes', '0'), ('entries', '-1'), ('entries', '300001')]:
            with self.subTest(key=key): self.execute(encode({**FIELDS, key: value}))
    def test_invalid_utf8_control_characters_or_oversized_catalog_is_rejected(self):
        for content in (encode() + b'\xff', encode({**FIELDS, 'name': 'Omarchy\x00invalid'}), b'x' * 8193):
            with self.subTest(size=len(content)): self.execute(content)


class OmarchyCatalogPackagingTests(unittest.TestCase):
    def setUp(self):
        try: self.catalog = importlib.import_module('tools.omarchy_catalog')
        except ModuleNotFoundError as missing: self.fail('catalog builder/packaging verification is missing: ' + str(missing))

    def test_serialization_is_the_exact_reader_format(self):
        self.assertEqual(self.catalog.encode_catalog(FIELDS), encode())
    def test_existing_apk_without_catalog_keeps_its_default_runtime(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(self.catalog.checked_catalog(Path(folder), None), [])
    def test_catalog_without_a_source_matched_native_decoder_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); asset = root / 'android/assets/omarchy-runtime.properties'; asset.parent.mkdir(parents=True); asset.write_bytes(encode())
            with self.assertRaises(ValueError): self.catalog.checked_catalog(root, None)

    def test_version_update_requires_the_exact_prior_asset_and_preserves_unexpected_edits(self):
        self.assertTrue(hasattr(self.catalog, 'publish_catalog'), 'explicit versioned catalog update is missing')
        with tempfile.TemporaryDirectory() as folder:
            asset = Path(folder) / 'catalog.properties'; before = encode(); asset.write_bytes(before)
            after = encode({**FIELDS, 'name': 'Current reproduced compositor'})
            with self.assertRaises(ValueError): self.catalog.publish_catalog(asset, after)
            self.assertEqual(asset.read_bytes(), before)
            with self.assertRaises(ValueError): self.catalog.publish_catalog(asset, after, expected_previous_sha256='0' * 64)
            self.assertEqual(asset.read_bytes(), before)
            self.catalog.publish_catalog(asset, after, expected_previous_sha256=hashlib.sha256(before).hexdigest())
            self.assertEqual(asset.read_bytes(), after)
            self.assertFalse(list(Path(folder).glob('.catalog.properties-*')))
            with self.assertRaises(ValueError): self.catalog.publish_catalog(asset, before, expected_previous_sha256=hashlib.sha256(before).hexdigest())
            self.assertEqual(asset.read_bytes(), after)


if __name__ == '__main__': unittest.main()
