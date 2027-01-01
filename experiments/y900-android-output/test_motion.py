import contextlib
import io
import json
import unittest

import motion


class MotionTest(unittest.TestCase):
    def setUp(self):
        self.client = ['IDLE 2000000000 0 0 0', 'MOTION 1128 718 100 60 120 20000000']
        self.sink = ['SINK 0 0 5000000']
        self.keys = []
        for i in range(60, 421):
            start = i * 10_000_000
            self.client.append(f'S {i} {start}')
            self.sink.append(f'R {i} {start + 4_000_000}')
            self.keys.append(f'K {i} {start - 3_000_000}')

    def summary(self, keyboard=False):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            sink = self.sink + (self.keys if keyboard else [])
            motion.summarize('\n'.join(self.client), '\n'.join(sink))
        return json.loads(output.getvalue().split('RESULT ')[1].splitlines()[0])

    def test_boundaries(self):
        self.assertNotIn('keyP95Ms', self.summary())
        result = self.summary(True)
        self.assertEqual(result['observedHz'], 100)
        self.assertEqual(result['frames'], 361)
        self.assertEqual(result['p95Ms'], 4)
        self.assertEqual(result['keyP95Ms'], 7)
        self.assertAlmostEqual(result['corePercent'][0], 100 * .6 / 3.6)

    def test_reject_torn_duplicate_missing_or_unordered(self):
        for i, bad in ((0, 'SINK 1 0 5000000'), (0, 'SINK 0 1 5000000'),
                       (1, 'R 60 0'), (150, 'R 209 0'), (2, 'R 61 500000000'),
                       (2, 'R 60 614000000'), (361, 'R 420 0')):
            original = self.sink[i]
            self.sink[i] = bad
            with self.subTest(value=bad), self.assertRaises(ValueError):
                self.summary()
            self.sink[i] = original

    def test_key_cannot_arrive_after_its_commit(self):
        self.keys[0] = 'K 60 601000000'
        with self.assertRaises(ValueError):
            self.summary(True)

    def test_key_cannot_precede_previous_observation(self):
        self.keys[1] = 'K 61 603000000'
        with self.assertRaises(ValueError):
            self.summary(True)

    def test_empty_cpu_sample(self):
        self.client[1] = 'MOTION 1128 718 100 0 120 20000000'
        with self.assertRaises(ValueError):
            self.summary()


if __name__ == '__main__':
    unittest.main()
