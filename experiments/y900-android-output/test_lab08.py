import json
import unittest

from check_lab08 import HERE, verify


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.record = json.loads((HERE.parents[1]/'build/diagnostics/y900-android-output-20261229-08/result.json').read_text())

    def test_round_trip(self):
        self.assertEqual(verify(self.record), self.record['summary'])

    def test_missing_surface_id(self):
        self.record['tests'][1]['markers'][2] = 59
        with self.assertRaisesRegex(ValueError, 'media path'):
            verify(self.record)

    def test_missing_gcc_work(self):
        self.record['builds'][1]['zstd'][0]['objects'] = 1
        with self.assertRaisesRegex(ValueError, 'zstd work'):
            verify(self.record)

    def test_lost_renderer(self):
        self.record['browsers']['new']['runs'][0]['gpuExits'] = 1
        with self.assertRaisesRegex(ValueError, 'browser acceleration'):
            verify(self.record)

    def test_scroll_stationary(self):
        self.record['browsers']['new']['runs'][1]['positions'] = [120]*30
        with self.assertRaisesRegex(ValueError, 'scroll not moving'):
            verify(self.record)


if __name__=='__main__':
    unittest.main()
