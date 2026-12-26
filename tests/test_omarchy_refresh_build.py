import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


class RefreshBuildPreparationTests(unittest.TestCase):
    def test_duplicate_or_inconsistent_promoted_patch_never_publishes(self):
        from tools.build_omarchy_refresh import ROOT, prepare_candidate

        entries = json.loads((ROOT / 'third_party/omarchy.lock.json').read_text())['graphics_patches']
        refresh = next(row for row in entries if row['patch'].endswith('aquamarine-parent-refresh.patch'))
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary) / 'candidate'
            for rows in ([refresh, refresh], [dict(refresh, patch_sha256='0' * 64)], [dict(refresh, files={})]):
                receipt = {'patches': rows, 'patches_applied': len(rows)}
                with self.subTest(rows=rows), patch('tools.build_omarchy_graphics.prepare', return_value=receipt):
                    with self.assertRaisesRegex(ValueError, 'Parent refresh patch identity'):
                        prepare_candidate(output)
                    self.assertFalse(output.exists())

    def test_fresh_candidate_prepares_both_guarded_patch_chains_and_preserves_existing_result(self):
        root = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory(prefix="omarchy-refresh-test-", dir=root / "build") as temporary:
            candidate = Path(temporary)
            candidate.rmdir()
            command = [sys.executable, str(root / "tools/build_omarchy_refresh.py"),
                       "--prepare-only", "--output", str(candidate)]
            result = subprocess.run(command, capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stderr)
            lock = json.loads((root / 'third_party/omarchy.lock.json').read_text())
            for component, count in (("aquamarine", 9), ("hyprland", 8)):
                receipt = json.loads((candidate / (component + "-source") / "loopy-source-receipt.json").read_text())
                self.assertEqual(receipt["status"], "source-prepared")
                self.assertEqual(receipt["patches_applied"], count)
                paths = [row['patch'] for row in receipt['patches']]
                self.assertEqual(paths.count(f'native/omarchy/patches/{component}-parent-refresh.patch'), 1)
                if component == 'aquamarine':
                    self.assertEqual(receipt['patches'], lock['graphics_patches'])
                else:
                    self.assertEqual(receipt['patches'][:-1], lock['hyprland_patches'])
                self.assertTrue(receipt["source_files"])
            original = (candidate / "aquamarine-source/loopy-source-receipt.json").read_bytes()
            again = subprocess.run(command, capture_output=True, text=True, timeout=30)
            self.assertNotEqual(again.returncode, 0)
            self.assertEqual((candidate / "aquamarine-source/loopy-source-receipt.json").read_bytes(), original)


if __name__ == "__main__":
    unittest.main()
