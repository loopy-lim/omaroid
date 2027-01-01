import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from native.omarchy.y900 import check_x11_frame as frame
from tools import prepare_y900_gpu as gpu


class Y900GpuTests(unittest.TestCase):
    def test_x11_probe_requires_both_pixels_and_complete_callback_markers(self):
        markers = ('mapped: expect green\n'
                   'frame.done=123 callback-only=120 size=1128x718: expect orange\n')
        green, orange = 0xff04a977, 0xffed7734
        with patch.object(frame.time, 'sleep'):
            for text, pixels, expected in ((markers, [green, orange], True),
                                           (markers, [green, green], False),
                                           (markers, [orange, orange], False),
                                           (markers.replace('123', '122'), [green], False),
                                           (markers.splitlines()[0], [green], False),
                                           (markers + 'failed', [green, orange], False)):
                with self.subTest(text=text, pixels=pixels):
                    self.assertEqual(frame.verify(io.StringIO(text), iter(pixels).__next__), expected)
        with self.assertRaisesRegex(ValueError, 'outer X11 display'):
            frame.check(':0', io.StringIO(markers))

    def test_refuses_corrupt_cached_input_instead_of_replacing_it(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            commit, size, *_ = gpu.PROJECTS['aquamarine']
            archive = root / f'aquamarine-{commit}.tar.gz'
            archive.write_bytes(b'x' * size)
            with patch.object(gpu, 'download') as download:
                with self.assertRaisesRegex(ValueError, 'SHA256 mismatch'):
                    gpu.prepare(root, root / 'out', fetch=True)
            download.assert_not_called()
            self.assertEqual(list(root.iterdir()), [archive])

    def test_release_and_experimental_profiles_are_separate(self):
        cache = gpu.ROOT / 'build/omarchy-sources'
        if not all((cache / row[3]).is_file() for row in gpu.PROJECTS.values()):
            self.skipTest('requires the Y900 release sources from --fetch')
        with tempfile.TemporaryDirectory() as folder:
            profiles = []
            for mode in ('release', 'damage', 'idle'):
                target = Path(folder) / mode
                damage = mode != 'release'
                gpu.prepare(cache, target, damage=mode == 'damage', idle=mode == 'idle')
                receipt = json.loads((target / 'sources.json').read_bytes())
                self.assertEqual(receipt['status'], 'source-prepared')
                self.assertEqual(bool(receipt['damagePatches']), damage)
                self.assertEqual(set(receipt['dependencies']), set(gpu.DEPENDENCIES))
                for path in ('aquamarine/src/backend/Wayland.cpp', 'Hyprland/src/render/gl/GLRenderbuffer.cpp'):
                    self.assertEqual(hashlib.sha256((target / path).read_bytes()).hexdigest(), receipt['files'][path])
                backend = (target / 'aquamarine/src/backend/Wayland.cpp').read_text()
                self.assertIn('waylandState.dmabuf->version() < 4', backend)
                self.assertIn('HYPRLAND_GL_DMABUF_EXPORT', (target / 'Hyprland/src/render/gl/GLRenderbuffer.cpp').read_text())
                self.assertEqual('presentationDamage(reusable)' in backend, damage)
                self.assertEqual('idle-callback.patch' in receipt['damagePatches'], mode == 'idle')
                self.assertEqual('if (!idle)' in backend, mode == 'idle')
                profiles.append(receipt['files'])
                with self.assertRaisesRegex(ValueError, 'Refusing to replace'):
                    gpu.prepare(cache, target)
            self.assertEqual(profiles[0].keys(), profiles[1].keys())
            changed = {name for name in profiles[0] if profiles[0][name] != profiles[1][name]}
            self.assertEqual({name for name in profiles[1] if profiles[1][name] != profiles[2][name]},
                             {'aquamarine/src/backend/Wayland.cpp'})
            changed.remove('Hyprland/src/render/Renderer.cpp')
            changed.remove('Hyprland/src/output/Monitor.cpp')
            renderer = (target / 'Hyprland/src/render/Renderer.cpp').read_text()
            failure = renderer.split('if (!initRenderBuffer(m_currentBuffer,', 1)[1].split('return false;', 1)[0]
            self.assertRegex(failure, r'if \(!buffer\)\s+pMonitor->m_output->swapchain->rollback\(\);')
            self.assertEqual(len(changed), 6)
            self.assertTrue(all(name.startswith('aquamarine/') for name in changed))
