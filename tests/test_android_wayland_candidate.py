"""Exercise the explicit JNI selector and publication guards without invoking an SDK."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from tests.elf_fixture import arm64_elf
from tests.test_android_build import AndroidBuildTests
from tools.wayland_client_owner_inputs import CANDIDATE, checked_inputs

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools'))
import build_android as builder


class AndroidWaylandCandidateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.artifact, cls.closure = checked_inputs(ROOT, CANDIDATE)

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='loopy-builder-client-owner-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name).resolve()
        AndroidBuildTests().make_project(self.root)
        for source in self.closure:
            destination = self.root / source.relative_to(ROOT)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, destination)
        gate = self.root/'tools/wayland_host_inputs.py'
        shutil.copyfile(ROOT/'tools/wayland_host_inputs.py', gate)
        self.canonical = self.root/'build/native/arm64-v8a/libloopy_wayland.so'
        self.canonical.parent.mkdir(parents=True)
        self.canonical.write_bytes(arm64_elf(b'frozen-original-jni'))
        self.canonical.with_suffix('.receipt.json').write_bytes(b'{}\n')
        self.runtime = self.canonical.with_name('libloopy_runtime.so')
        self.runtime.write_bytes(arm64_elf(b'original-supervisor'))

    def selected(self):
        return builder.require_inputs(self.root, wayland_arg=CANDIDATE)

    def test_cli_accepts_only_the_exact_candidate_and_preserves_canonical(self):
        def invoke(candidate):
            return subprocess.run([sys.executable, '-B', str(ROOT/'tools/build_android.py'),
                '--project-root', str(self.root), '--wayland-host-candidate', candidate, '--check-inputs'],
                capture_output=True, text=True, timeout=20)
        selected = invoke(CANDIDATE)
        self.assertEqual(selected.returncode, 0, selected.stdout + selected.stderr)
        rejected = invoke(CANDIDATE.replace('-02', '-01'))
        self.assertEqual(rejected.returncode, 2)
        self.assertIn('Exact approved isolated Wayland', rejected.stderr)
        self.assertEqual(self.canonical.read_bytes(), arm64_elf(b'frozen-original-jni'))
        self.assertEqual(self.canonical.with_suffix('.receipt.json').read_bytes(), b'{}\n')

    def test_selector_uses_full_closure_and_keeps_runtime_while_default_gate_remains(self):
        with patch.object(builder, 'wayland_host_inputs', side_effect=AssertionError('selected candidate used old gate')):
            inputs = self.selected()
        selected = self.root / self.artifact.relative_to(ROOT)
        self.assertEqual(inputs['native'].count(selected), 1)
        self.assertNotIn(self.canonical, inputs['native'])
        self.assertNotIn(self.canonical, inputs['inputs'])
        self.assertIn(self.runtime, inputs['native'])
        self.assertEqual(inputs['wayland_host_candidate'], CANDIDATE)
        self.assertEqual(inputs['wayland_host_input_verifier'], 'tools/wayland_client_owner_inputs.py')
        self.assertTrue({self.root/path.relative_to(ROOT) for path in self.closure} <= set(inputs['inputs']))
        with patch.object(builder, 'wayland_host_inputs', wraps=builder.wayland_host_inputs) as old_gate:
            with self.assertRaisesRegex(builder.BuildError, 'Native host changed'):
                builder.require_inputs(self.root)
            old_gate.assert_called_once_with(self.root)

    def fixture_config(self):
        sdk = self.root/'fake-sdk'; sdk.mkdir()
        jar = sdk/'android.jar'; jar.write_bytes(b'platform fixture')
        (sdk/'core-lambda-stubs.jar').write_bytes(b'lambda fixture')
        return {'jdk': self.root/'fake-jdk', 'sdk': sdk, 'jar': jar,
                'tools': {'d8': sdk/'d8'}, 'env': {}}

    def fixture_compile(self, config, manifest, sources, workspace, output, *args, **kwargs):
        # External SDK compilation is replaced by bytes solely to exercise the
        # builder's same-selector check and receipt/publication boundary.
        output.write_bytes(b'compiler-output-fixture')
        return workspace/'classes'

    def test_receipt_pins_selected_verifier_and_postbuild_reuses_all_selectors(self):
        inputs = self.selected(); config = self.fixture_config()
        with patch.object(builder, 'tool_versions', return_value={}), \
                patch.object(builder, 'create_keystore', return_value=self.root/'fixture-key'), \
                patch.object(builder, 'compile_apk', side_effect=self.fixture_compile), \
                patch.object(builder, 'require_inputs', wraps=builder.require_inputs) as recheck:
            receipt = builder.build(self.root, config, inputs)
        recheck.assert_called_once_with(self.root, inputs['rootfs'], None, None, CANDIDATE)
        verifier = ROOT/'tools/wayland_client_owner_inputs.py'
        self.assertEqual(receipt['wayland_host_candidate'], CANDIDATE)
        self.assertEqual(receipt['wayland_host_input_verifier'], 'tools/wayland_client_owner_inputs.py')
        self.assertEqual(receipt['wayland_host_input_verifier_sha256'], hashlib.sha256(verifier.read_bytes()).hexdigest())
        self.assertIn(str(self.artifact.relative_to(ROOT)), receipt['native_elf'])
        self.assertNotIn(str(self.canonical.relative_to(self.root)), receipt['native_elf'])
        self.assertEqual(receipt['cache_files_candidate'], None)
        self.assertEqual(receipt['virgl_candidate'], None)

    def test_verifier_drift_prevents_publication_without_changing_frozen_outputs(self):
        inputs = self.selected(); config = self.fixture_config()
        frozen = self.root/'build/build-receipt.json'; frozen.write_bytes(b'frozen receipt')
        output = self.root/'build/loopy-desktop-debug.apk'; output.write_bytes(b'frozen package')
        verifier = ROOT/'tools/wayland_client_owner_inputs.py'; original_hash = builder.sha256
        calls = 0
        def drifting_hash(path):
            nonlocal calls
            if path == verifier:
                calls += 1
                return '0'*64 if calls == 1 else '1'*64
            return original_hash(path)
        with patch.object(builder, 'tool_versions', return_value={}), \
                patch.object(builder, 'create_keystore', return_value=self.root/'fixture-key'), \
                patch.object(builder, 'compile_apk', side_effect=self.fixture_compile), \
                patch.object(builder, 'sha256', side_effect=drifting_hash):
            with self.assertRaisesRegex(builder.BuildError, 'input changed during build'):
                builder.build(self.root, config, inputs)
        self.assertEqual(calls, 2)
        self.assertEqual(frozen.read_bytes(), b'frozen receipt')
        self.assertEqual(output.read_bytes(), b'frozen package')


if __name__ == '__main__': unittest.main()
