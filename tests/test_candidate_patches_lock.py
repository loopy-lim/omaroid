"""Every patch and metadata JSON under native/omarchy/patches must be pinned by exactly one lock."""
import ast
import hashlib
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
PATCH_DIR = ROOT / 'native/omarchy/patches'
ALLOWED_STATUS_BY_TRACK = {
    'gpu-recovery-watchdog': {'current-candidate', 'superseded'},
    'parent-refresh': {'standalone-candidate'},
}


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def hyprland_pin_from(omarchy_lock):
    for source in omarchy_lock['graphics_sources']:
        if source['repo'] == 'hyprwm/Hyprland':
            return source['commit']
    raise AssertionError('hyprwm/Hyprland missing from omarchy.lock.json graphics_sources')


def producer_constant(path, name):
    tree = ast.parse(Path(path).read_text(), filename=str(path))
    for node in tree.body:
        if isinstance(node, ast.Assign):
            for target in node.targets:
                if isinstance(target, ast.Name) and target.id == name:
                    return ast.literal_eval(node.value)
    return None


class CandidatePatchesLockTests(unittest.TestCase):
    def load(self, name):
        return json.loads((ROOT / 'third_party' / name).read_text())

    def test_candidate_lock_pins_each_standalone_patch_with_matching_identity(self):
        lock = self.load('candidate-patches.lock.json')
        hyprland_pin = hyprland_pin_from(self.load('omarchy.lock.json'))
        self.assertEqual(lock['schema_version'], 1)
        entries = lock['patches']
        self.assertTrue(entries, 'candidate lock is empty')
        names = [entry['name'] for entry in entries]
        self.assertEqual(len(names), len(set(names)), 'duplicate candidate entries')
        for entry in entries:
            patch = ROOT / entry['patch']
            metadata_file = ROOT / entry['metadata_file']
            self.assertTrue(patch.is_file(), entry['patch'] + ' missing')
            self.assertTrue(metadata_file.is_file(), entry['metadata_file'] + ' missing')
            self.assertEqual(sha256(patch), entry['patch_sha256'], entry['name'] + ' patch bytes drifted')
            self.assertEqual(sha256(metadata_file), entry['metadata_sha256'], entry['name'] + ' metadata bytes drifted')
            metadata = json.loads(metadata_file.read_text())
            self.assertEqual(metadata['patch_sha256'], entry['patch_sha256'], entry['name'] + ' metadata disagrees with lock')
            self.assertEqual(metadata['upstream_commit'], hyprland_pin, entry['name'] + ' targets a different upstream pin')
            for dest, src_rel in metadata.get('added_file_inputs', {}).items():
                src = ROOT / src_rel
                self.assertTrue(src.is_file(), src_rel + ' missing')
                self.assertEqual(sha256(src), metadata['added_files'][dest], src_rel + ' drifted from metadata added_files')
            producer = ROOT / entry['producer_tool']
            self.assertTrue(producer.is_file(), entry['producer_tool'] + ' missing')
            tool_meta_sha = producer_constant(producer, 'METADATA_SHA256')
            if tool_meta_sha is not None:
                self.assertEqual(tool_meta_sha, entry['metadata_sha256'], entry['producer_tool'] + ' METADATA_SHA256 drifted')
            tool_commit = producer_constant(producer, 'COMMIT')
            if tool_commit is not None:
                self.assertEqual(tool_commit, hyprland_pin, entry['producer_tool'] + ' COMMIT drifted')
            for field in ('track', 'status', 'status_note'):
                self.assertTrue(entry.get(field), entry['name'] + ' lacks ' + field)

    def test_every_patch_and_metadata_on_disk_is_pinned_exactly_once_across_all_locks(self):
        omarchy = self.load('omarchy.lock.json')
        hyprtoolkit = self.load('hyprtoolkit.lock.json')
        candidate = self.load('candidate-patches.lock.json')
        chains = {}
        for entry in omarchy['graphics_patches'] + omarchy['hyprland_patches'] + hyprtoolkit['patches'] + candidate['patches']:
            name = Path(entry['patch']).name
            chains.setdefault(name, []).append(entry['patch'])
        on_disk_patches = {path.name for path in PATCH_DIR.glob('*.patch')}
        self.assertEqual(set(chains), on_disk_patches, 'patch directory and lock coverage differ')
        for name, references in chains.items():
            self.assertEqual(len(references), 1, name + ' is pinned by more than one lock')
        on_disk_jsons = {path.stem for path in PATCH_DIR.glob('*.json')}
        self.assertEqual({Path(name).stem for name in chains}, on_disk_jsons, 'orphan metadata json under patches/')

    def test_omarchy_lock_inline_identity_matches_metadata_json(self):
        """Deployed lock entries may duplicate metadata fields; keep them identical."""
        omarchy = self.load('omarchy.lock.json')
        for entry in omarchy['graphics_patches'] + omarchy['hyprland_patches']:
            metadata = json.loads((ROOT / entry['metadata_file']).read_text())
            self.assertEqual(sha256(ROOT / entry['metadata_file']), entry['metadata_sha256'],
                             entry['patch'] + ' metadata_sha256 drifted')
            self.assertEqual(sha256(ROOT / entry['patch']), entry['patch_sha256'],
                             entry['patch'] + ' patch_sha256 drifted')
            self.assertEqual(metadata.get('patch_sha256'), entry['patch_sha256'],
                             entry['patch'] + ' metadata patch_sha256 disagrees')
            for key in ('files', 'added_files', 'scope'):
                if key in entry and key in metadata:
                    self.assertEqual(entry[key], metadata[key],
                                     entry['patch'] + ' ' + key + ' disagrees with metadata JSON')
                elif key in ('files', 'added_files') and key in entry:
                    self.assertEqual(entry[key], metadata.get(key, {}),
                                     entry['patch'] + ' ' + key + ' disagrees with metadata JSON')

    def test_candidate_patches_stay_out_of_the_deployed_graphics_chains(self):
        omarchy = self.load('omarchy.lock.json')
        deployed = {Path(entry['patch']).name for entry in omarchy['graphics_patches'] + omarchy['hyprland_patches']}
        candidate = {Path(entry['patch']).name for entry in self.load('candidate-patches.lock.json')['patches']}
        self.assertFalse(deployed & candidate, 'candidate patches leaked into the deployed chain')

    def test_candidate_tracks_satisfy_status_invariants(self):
        entries = self.load('candidate-patches.lock.json')['patches']
        for entry in entries:
            allowed = ALLOWED_STATUS_BY_TRACK.get(entry['track'])
            self.assertIsNotNone(allowed, 'unknown candidate track: ' + entry['track'])
            self.assertIn(entry['status'], allowed, entry['name'] + ' has invalid status ' + entry['status'])
        watchdog = [entry for entry in entries if entry['track'] == 'gpu-recovery-watchdog']
        current = [entry for entry in watchdog if entry['status'] == 'current-candidate']
        self.assertEqual(len(current), 1, 'exactly one watchdog generation must be current')
        superseded = [entry for entry in watchdog if entry['status'] == 'superseded']
        self.assertEqual(len(superseded), len(watchdog) - 1, 'all non-current watchdog entries must be superseded')


if __name__ == '__main__':
    unittest.main()
