import json
from pathlib import Path
import unittest

import check


RECEIPT = Path(__file__).resolve().parents[3]/'build/diagnostics/y900-workload-20261229-01/result.json'


class Workload(unittest.TestCase):
    def setUp(self):
        self.record = json.loads(RECEIPT.read_text())
        self.game, self.default, self.vulkan, self.busy = self.record['rounds'][0]['runs']

    def test_summary(self):
        self.assertEqual(check.check(self.record), self.record['summary'])

    def test_reject_bad_color(self):
        self.vulkan['browser']['gl']['pixel'][0] = 0
        with self.assertRaisesRegex(ValueError,'WebGL'):
            check.check(self.record)

    def test_reject_disjoint_load(self):
        for build in self.busy['builds']:
            build['start'] += 60_000_000_000
            build['end'] += 60_000_000_000
        with self.assertRaisesRegex(ValueError,'overlap'):
            check.check(self.record)

    def test_reject_same_paint(self):
        seq = self.default['browser']['samples']
        seq[1] = seq[0]
        with self.assertRaisesRegex(ValueError,'chronology'):
            check.check(self.record)

    def test_reject_missing_playback(self):
        self.default['browser']['videos'][0]['total'] = 0
        with self.assertRaisesRegex(ValueError,'playback'):
            check.check(self.record)

    def test_reject_build_mismatch(self):
        self.game['builds'][1]['sha256'] = '0'*64
        with self.assertRaisesRegex(ValueError,'build output'):
            check.check(self.record)

    def test_reject_missing_edit(self):
        self.record['editor']['runs'][0]['bytes'] = 0
        with self.assertRaisesRegex(ValueError,'editor proof'):
            check.check(self.record)

    def test_reject_missing_game_work(self):
        self.game['game']['verified'] = 0
        with self.assertRaisesRegex(ValueError,'game execution'):
            check.check(self.record)


if __name__ == '__main__':
    unittest.main()
