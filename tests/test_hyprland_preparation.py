import json
import os
from pathlib import Path
import tempfile
import unittest

from tools.build_hyprland_rootless import prepare


class HyprlandPreparationTests(unittest.TestCase):
    def prepared(self):
        root = Path(__file__).resolve().parents[1]
        lock = json.loads((root / "third_party/omarchy.lock.json").read_text())
        source = next(s for s in lock["graphics_sources"] if s["repo"] == "hyprwm/Hyprland")
        cache = root / "build/omarchy-sources"
        if not os.path.lexists(cache / ("hyprland-" + source["commit"] + ".tar.gz")):
            self.skipTest("requires downloaded immutable sources")
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        output = Path(folder.name) / "candidate"
        return root, source, cache, output, prepare(root / "third_party/omarchy.lock.json", cache, output)

    def test_actual_archive_patch_overlay_and_dependencies_reproduce(self):
        root, source, cache, output, receipt = self.prepared()
        self.assertEqual(receipt["upstream_commit"], source["commit"])
        self.assertFalse(receipt["omarchy_support_complete"])
        for name in ("src/render/gl/OmaroidShmReadback.cpp", "src/render/gl/OmaroidShmReadback.hpp"):
            self.assertEqual((output / name).read_bytes(), (root / "native/omarchy/hyprland" / name).read_bytes())
        self.assertTrue((output / "subprojects/udis86/LICENSE").is_file())
        self.assertTrue((output / "subprojects/hyprland-protocols/LICENSE").is_file())
        self.assertTrue((output / "subprojects/omaroid-glaze/LICENSE").is_file())
        with self.assertRaises(ValueError):
            prepare(root / "third_party/omarchy.lock.json", cache, output)

    def test_actual_archive_matches_prepared_candidate(self):
        root, source, cache, output, receipt = self.prepared()
        expected = cache / "hyprland-shm"
        compared = ("src/render/OpenGL.cpp", "src/output/Monitor.cpp")
        if not os.path.lexists(expected):
            self.skipTest("requires the prepared Hyprland shm candidate")
        for name in compared:
            self.assertEqual((output / name).read_bytes(), (expected / name).read_bytes())


if __name__ == "__main__":
    unittest.main()
