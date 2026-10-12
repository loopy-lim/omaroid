"""The APK packager must not accept a hash-matched non-Android executable."""
import hashlib
import json
from pathlib import Path
import struct
import tempfile
import unittest
from tools.virgl_inputs import check_elf, checked_inputs


def elf():
    data = bytearray(512)
    data[:6] = b'\x7fELF\x02\x01'
    struct.pack_into('<HH', data, 16, 3, 183)
    struct.pack_into('<Q', data, 32, 64)
    struct.pack_into('<HH', data, 54, 56, 2)
    struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, 512, 512, 16384)
    interpreter = b'/system/bin/linker64\0'
    struct.pack_into('<IIQQQQQQ', data, 120, 3, 4, 200, 200, 200, len(interpreter), len(interpreter), 1)
    data[200:200 + len(interpreter)] = interpreter
    return data


class VirglInputsTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)

    def package(self):
        artifact = self.root / 'build/virgl/arm64-v8a/libvirgl_server.so'
        artifact.parent.mkdir(parents=True)
        artifact.write_bytes(elf())
        inputs = {}
        lock = {'min_sdk': 28, 'target': 'aarch64-linux-android'}
        for name, content in [('third_party/virgl.lock.json', json.dumps(lock)),
                              ('tools/build_virgl_android.py', 'builder'),
                              ('tools/virgl_egl_overlay.py', 'guarded overlay'),
                              ('tools/virgl_shader_overlay.py', 'broadcast shader overlay'),
                              ('tools/android_elf.py', 'alignment validator')]:
            source = self.root / name
            source.parent.mkdir(parents=True, exist_ok=True)
            source.write_text(content)
            inputs[name] = hashlib.sha256(source.read_bytes()).hexdigest()
        receipt = {'schema_version': 1, 'lock': lock, 'inputs': inputs,
                   'artifact': {'path': str(artifact.relative_to(self.root)),
                                'bytes': artifact.stat().st_size,
                                'sha256': hashlib.sha256(artifact.read_bytes()).hexdigest()}}
        path = artifact.with_suffix('.receipt.json')
        path.write_text(json.dumps(receipt))
        return artifact, path, receipt

    def test_matching_overlay_is_a_packaging_input(self):
        artifact, _, _ = self.package()
        selected, inputs = checked_inputs(self.root)
        self.assertEqual(selected, artifact)
        self.assertIn(self.root / 'tools/virgl_egl_overlay.py', inputs)

    def test_shader_overlay_is_required_and_hash_bound(self):
        _, receipt_path, receipt = self.package()
        shader_overlay = self.root / 'tools/virgl_shader_overlay.py'
        _, inputs = checked_inputs(self.root)
        self.assertIn(shader_overlay, inputs)
        shader_overlay.write_text('changed fragment output policy')
        with self.assertRaisesRegex(ValueError, 'source changed'):
            checked_inputs(self.root)
        shader_overlay.unlink()
        with self.assertRaisesRegex(ValueError, 'missing/unsafe'):
            checked_inputs(self.root)
        shader_overlay.write_text('broadcast shader overlay')
        receipt['inputs'].pop('tools/virgl_shader_overlay.py')
        receipt_path.write_text(json.dumps(receipt))
        with self.assertRaisesRegex(ValueError, 'source changed'):
            checked_inputs(self.root)

    def test_changed_missing_and_unrecorded_overlay_rejected(self):
        _, receipt_path, receipt = self.package()
        overlay = self.root / 'tools/virgl_egl_overlay.py'
        overlay.write_text('changed capability handling')
        with self.assertRaisesRegex(ValueError, 'source changed'):
            checked_inputs(self.root)
        overlay.unlink()
        with self.assertRaisesRegex(ValueError, 'missing/unsafe'):
            checked_inputs(self.root)
        overlay.write_text('guarded overlay')
        receipt['inputs'].pop('tools/virgl_egl_overlay.py')
        receipt_path.write_text(json.dumps(receipt))
        with self.assertRaisesRegex(ValueError, 'source changed'):
            checked_inputs(self.root)

    def test_android_elf_program_headers(self):
        check_elf(elf())

    def test_changed_alignment_validator_invalidates_the_helper_receipt(self):
        self.package()
        (self.root / 'tools/android_elf.py').write_text('changed RELRO rules')
        with self.assertRaisesRegex(ValueError, 'source changed'):
            checked_inputs(self.root)

    def test_wrong_abi_truncation_loader_and_alignment_rejected(self):
        broken = []
        data = elf(); struct.pack_into('<H', data, 18, 62); broken.append(data)
        data = elf(); struct.pack_into('<Q', data, 112, 4096); broken.append(data)
        data = elf(); data[200] = 0; broken.append(data)
        data = elf(); struct.pack_into('<Q', data, 32, 512); broken.append(data)
        for data in [b'not an Android ELF', *broken]:
            with self.subTest(data=data[:20]):
                with self.assertRaises(ValueError): check_elf(data)


if __name__ == '__main__': unittest.main()
