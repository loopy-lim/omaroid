"""Recompute Lab 02 statistics from the saved Y900 sample series."""
import hashlib
import json
from pathlib import Path
import statistics
import sys


def check(condition, message):
    if not condition:
        raise ValueError(message)


def close(actual, expected, name):
    check(abs(actual - expected) < .002, f'{name}: {actual} != {expected}')


def verify(path):
    report = json.loads((path / 'result.json').read_text())
    measurement = report['measurement']
    samples = (path / 'samples.json').read_bytes()
    check(hashlib.sha256(samples).hexdigest() == report['samplesSHA256'], 'sample hash')
    raw = json.loads(samples)
    index = {(sample['round'], sample['build'], sample['mode']): sample for sample in raw}
    check(len(index) == len(raw) == 30, '30 unique Surface runs')
    groups = {}
    for row in measurement['rows']:
        tag, mode, n = row['tag'], row['mode'], row['round']
        check(row['size'] == [1128, 718] and row['clockTicks'] == 100, 'geometry or tick rate')
        check(row['seconds'] > 0 and all(t > 0 for t in row['ticks']), 'active CPU sample')
        close(row['guest'], row['ticks'][0] / row['seconds'], 'compositor CPU')
        close(row['activeSum'], sum(row['ticks']) / row['seconds'], 'process sum')
        close(row['clientRate'], 360 / row['seconds'], 'client Hz')
        close(row['idleSum'], sum(row['idleTicks']) * 1e9 / row['idleNs'], 'idle CPU')
        groups.setdefault(f'{tag}-{mode}', []).append(row)
        if tag == 'X':
            check(row['finalPixel'] and len(row['ticks']) == 3, 'X11 endpoint')
            continue
        sample = index.pop((n, tag, mode))
        check(row['frames'] == 361 and row['missing'] == row['invalid'] == row['duplicates'] == 0, 'bad frame counts')
        if tag == 'B':
            check(row['imports'] >= 360 and row['partial'] >= 350, 'GPU paths not exercised')
        sent = sample['submitDeltaUs']
        latency = sample['latencyUs']
        check(sent[0] == 0 and len(sent) == len(latency) == 361, 'endpoint count')
        finish = [a + b for a, b in zip(sent, latency)]
        check(sent == sorted(set(sent)) and finish == sorted(set(finish)), 'frame order')
        close(row['seconds'], sent[-1] / 1e6, 'duration')
        close(row['observedHz'], 360e6 / (finish[-1] - finish[0]), 'image Hz')
        close(row['longestObservedIntervalMs'], max(b-a for a, b in zip(finish, finish[1:])) / 1000, 'max interval')
        for prefix, values in [('', latency), ('key', sample.get('keyToPixelUs'))]:
            if prefix and mode != 'input-test':
                check(values is None, 'unexpected key data')
                continue
            check(len(values) == 361 and min(values) > 0, 'invalid latency')
            if prefix:
                for i, value in enumerate(values):
                    check(value > latency[i] and (not i or finish[i] - value >= finish[i-1] - 2), 'key order')
            close(row['keyMedianMs' if prefix else 'medianMs'], statistics.median(values) / 1000, 'median')
            close(row['keyP95Ms' if prefix else 'p95Ms'], sorted(values)[342] / 1000, 'p95')
    check(not index and len(groups) == 7 and groups.keys() == measurement['summary'].keys(), 'incomplete matrix')
    for name, rows in groups.items():
        check(sorted(r['round'] for r in rows) == [1, 2, 3, 4, 5], 'missing trial')
        for key, bounds in measurement['summary'][name].items():
            values = [r[key] for r in rows]
            check(bounds == [round(f(values), 3) for f in (statistics.median, min, max)], f'{name} {key}')
    print('35 runs: 10,830 paired Surface IDs, 5 X11 final pixel checks, all reported ranges verified')


if __name__ == '__main__':
    verify(Path(sys.argv[1]))
