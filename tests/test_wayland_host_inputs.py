"""An APK must not silently package a compositor from different native sources."""
import importlib.util
from pathlib import Path
import shutil
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class WaylandHostInputsTests(unittest.TestCase):
    def test_changed_native_source_or_binary_blocks_packaging(self):
        path = ROOT / 'tools/wayland_host_inputs.py'
        self.assertTrue(path.is_file(), 'APK native host source identity gate is missing')
        spec = importlib.util.spec_from_file_location('wayland_inputs', path)
        module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module)
        inputs = module.checked_inputs(ROOT)
        with tempfile.TemporaryDirectory(prefix='loopy-native-provenance-') as folder:
            root = Path(folder)
            for source in inputs:
                target = root / source.relative_to(ROOT); target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, target)
            module.checked_inputs(root)
            for name in ('native/wayland-host/src/input_queue.rs', 'build/native/arm64-v8a/libloopy_wayland.so'):
                path = root / name; saved = path.read_bytes(); path.write_bytes(saved + b'changed')
                with self.assertRaises(ValueError, msg=name): module.checked_inputs(root)
                path.write_bytes(saved)
            extra = root / 'native/wayland-host/src/new_input.rs'; extra.write_text('new source')
            with self.assertRaises(ValueError): module.checked_inputs(root)


if __name__ == '__main__': unittest.main()
