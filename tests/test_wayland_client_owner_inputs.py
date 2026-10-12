"""Reject redirected/tampered packaging inputs using the actual isolated JNI proof."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

from tools.wayland_client_owner_inputs import CANDIDATE, checked_inputs

ROOT = Path(__file__).resolve().parents[1]


class WaylandClientOwnerInputsTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='loopy-client-owner-gate-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        _, inputs = checked_inputs(ROOT, CANDIDATE)
        for source in inputs:
            destination = self.root / source.relative_to(ROOT)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, destination)

    def check(self):
        return checked_inputs(self.root, CANDIDATE)

    def test_actual_candidate_returns_artifact_and_complete_source_proof_closure(self):
        artifact, inputs = self.check()
        self.assertEqual(artifact, self.root / CANDIDATE / 'arm64-v8a/libloopy_wayland.so')
        self.assertIn(self.root / 'native/wayland-host/src/jni_session.rs', inputs)
        self.assertIn(self.root / 'native/wayland-host/src/android.c', inputs)
        self.assertIn(self.root / 'native/wayland-host/tests/client_input_lifecycle.rs', inputs)
        self.assertIn(self.root / CANDIDATE / 'proof/host-tests.log', inputs)
        self.assertIn(self.root / CANDIDATE / 'proof/regression-red.log', inputs)
        self.assertIn(self.root / 'tools/wayland_client_owner_inputs.py', inputs)
        self.assertNotIn(self.root / 'build/native/arm64-v8a/libloopy_wayland.so', inputs)

    def test_unexpected_candidate_cannot_select_canonical_or_another_directory(self):
        for candidate in ('build/native', CANDIDATE + '-other', CANDIDATE + '/arm64-v8a', '../outside'):
            with self.subTest(candidate=candidate), self.assertRaises(ValueError):
                checked_inputs(self.root, candidate)

    def test_each_live_snapshot_artifact_receipt_and_proof_tamper_is_rejected(self):
        names = ('native/wayland-host/src/input_queue.rs',
                 'native/wayland-host/tests/client_input_lifecycle.rs',
                 CANDIDATE + '/source/native/wayland-host/src/android.c',
                 CANDIDATE + '/arm64-v8a/libloopy_wayland.so',
                 CANDIDATE + '/arm64-v8a/libloopy_wayland.receipt.json',
                 CANDIDATE + '/proof/host-tests.log',
                 CANDIDATE + '/proof/regression-red.log',
                 CANDIDATE + '/proof/retired-fence-mutant.rs')
        for name in names:
            with self.subTest(name=name):
                path = self.root / name
                saved = path.read_bytes()
                path.write_bytes(saved + b'changed')
                with self.assertRaises(ValueError): self.check()
                path.write_bytes(saved)

    def test_forged_matching_receipt_cannot_reauthorize_a_changed_binary(self):
        artifact = self.root / CANDIDATE / 'arm64-v8a/libloopy_wayland.so'
        artifact.write_bytes(artifact.read_bytes() + b'changed')
        receipt = artifact.with_suffix('.receipt.json')
        record = json.loads(receipt.read_text())
        import hashlib
        record['artifact']['sha256'] = hashlib.sha256(artifact.read_bytes()).hexdigest()
        record['artifact']['bytes'] = artifact.stat().st_size
        receipt.write_text(json.dumps(record))
        with self.assertRaises(ValueError): self.check()

    def test_same_bytes_through_leaf_symlinks_are_rejected(self):
        for name in ('native/wayland-host/src/input.rs', CANDIDATE + '/proof/host-tests.log',
                     CANDIDATE + '/arm64-v8a/libloopy_wayland.so'):
            with self.subTest(name=name):
                path = self.root / name
                saved = path.read_bytes()
                outside = self.root / 'same-bytes'
                outside.write_bytes(saved)
                path.unlink()
                path.symlink_to(outside)
                with self.assertRaises(ValueError): self.check()
                path.unlink()
                path.write_bytes(saved)
                outside.unlink()

    def test_redirected_parent_and_untracked_candidate_link_are_rejected(self):
        parent = self.root / CANDIDATE / 'proof'
        redirected = self.root / 'proof-redirect'
        parent.rename(redirected)
        parent.symlink_to(redirected, target_is_directory=True)
        with self.assertRaises(ValueError): self.check()
        parent.unlink()
        redirected.rename(parent)
        (self.root / CANDIDATE / 'extra-link').symlink_to('proof')
        with self.assertRaises(ValueError): self.check()

    def test_unrecorded_live_source_and_frozen_candidate_file_are_rejected(self):
        for name in ('native/wayland-host/src/extra.rs', CANDIDATE + '/source/extra.txt',
                     CANDIDATE + '/proof/extra.log'):
            with self.subTest(name=name):
                path = self.root / name
                path.write_text('extra')
                with self.assertRaises(ValueError): self.check()
                path.unlink()

    def test_missing_regression_source_or_proof_is_rejected(self):
        for name in ('native/wayland-host/tests/client_input_lifecycle.rs',
                     CANDIDATE + '/proof/regression-red.log'):
            with self.subTest(name=name):
                path = self.root / name
                saved = path.read_bytes()
                path.unlink()
                with self.assertRaises(ValueError): self.check()
                path.write_bytes(saved)


if __name__ == '__main__':
    unittest.main()
