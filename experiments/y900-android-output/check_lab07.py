"""Verify the Lab 07 timing and render evidence without a connected tablet."""
import hashlib
import json
from pathlib import Path
import statistics
import sys
import tarfile


PROFILES = {
    'balanced': [1920, 1280, 120], 'eco': [1920, 1280, 60], 'game': [1920, 1280, 144],
    'quality': [2560, 1600, 120], 'uhd': [3840, 2160, 60], 'native': [3840, 2560, 60],
}
INPUT = {'input-test': 'key', 'mouse-test': 'mouse', 'free-mouse-test': 'mouse', 'pad-test': 'pad'}


def check(ok, message):
    if not ok:
        raise ValueError(message)


def same(value, expected):
    check(abs(value - expected) < .00001, f'{value} != {expected}')


def verify_series(row, sample):
    sent, received = sample['commits'], sample['pixels']
    check(row['frames'] == len(sent) == len(received) == 361 and not row['missing'] and not row['invalid'], 'incomplete series')
    check(sent == sorted(set(sent)) and received == sorted(set(received)), 'ordering')
    check(row['duplicates'] >= 0 and row['passed'] == (row['duplicates'] == 0), 'incorrect repeat verdict')
    check(row['clockTicks'] == 100 and len(row['ticks']) == 2 and min(row['ticks']) > 0 and row['idleNs'] >= 1950000000, 'CPU sample')
    expected_size = {1920: [1128,718], 2560: [1576,950], 3840: [1896, row['output'][1]//2-50]}
    check(row['size'] == expected_size[row['output'][0]], 'workload size')
    same(row['seconds'], (sent[-1] - sent[0]) / 1e9)
    same(row['observedHz'], 360e9 / (received[-1] - received[0]))
    same(row['longestMs'], max(t-s for s, t in zip(received, received[1:])) / 1e6)
    for cost, ticks in zip(row['corePercent'], row['ticks'], strict=True):
        same(cost, ticks / row['seconds'])
    same(row['guestCpu'], row['corePercent'][0])
    same(row['presenterCpu'], row['corePercent'][1])
    check(row['gpuWait'] >= 360 and row['draws'] >= 361, 'GPU path')
    prefix = INPUT.get(row['mode'])
    check(('inputs' in sample) == bool(prefix), 'input series')
    for key, source in [('', sent), (prefix, sample.get('inputs'))]:
        if key is None:
            continue
        if key:
            check(len(source) == 361 and all(e < s for e, s in zip(source, sent)), 'late input')
            check(all(a <= b for a, b in zip(received, source[1:])), 'input before preceding ID')
        values = sorted(b-a for a, b in zip(source, received))
        check(values[0] > 0, 'non-positive latency')
        same(row[key+'MedianMs' if key else 'medianMs'], values[180]/1e6)
        same(row[key+'P95Ms' if key else 'p95Ms'], values[342]/1e6)


def summarize(rows):
    result = {}
    for mode in sorted({r['mode'] for r in rows}):
        group = [r for r in rows if r['mode'] == mode]
        check(sorted(r['round'] for r in group) == list(range(1, 6)), f'incomplete {mode}')
        metrics = ['clientHz'] if mode in ('game','game-shm') else [
            'observedHz','medianMs','p95Ms','longestMs','guestCpu','presenterCpu','generatorCorePercent','observerCorePercent','duplicates']
        if mode in INPUT:
            metrics += [INPUT[mode] + suffix for suffix in ('MedianMs','P95Ms')]
        result[mode] = {'passed': sum(int(r['passed']) for r in group)}
        for metric in metrics:
            vals = [r[metric] for r in group]
            result[mode][metric] = [round(f(vals), 3) for f in (statistics.median, min, max)]
    return result


def verify_release(data, dist):
    release = data['release']
    digest = release['archiveSHA256']
    suites = {s['id']: s for s in data['measurements']}
    check(len(suites) == len(data['measurements']) == 3, 'suite count')
    check(set(suites['pointer']['summary']) == {'free-mouse-test','mouse-test'}, 'pointer coverage')
    check(suites['matrix']['summary'].keys() == suites['release']['summary'].keys(), 'release coverage')
    for evidence in (suites['release'], suites['pointer'], data['functional'], data['endurance']):
        check(evidence['archiveSHA256'] == digest, 'archive mismatch')
    check(len(data['releaseThermal']) == 10 and all(t['ac'] and not t['status'] for t in data['releaseThermal']), 'release thermal')
    checks = data['functional']['checks']
    expected = {'mirror','extend','switch','refresh','self-test','disconnect-test','reconnect-test','desktop','ime','audio','browser-test','partial'}
    check(set(checks) == expected, 'functional checks')
    for name, proof in checks.items():
        check(proof['status'] == 0 and proof['exits'] == [0,0,0], name)
        if name in ('extend','mirror','switch','refresh'):
            target = {'refresh':'game','switch':'quality'}.get(name,'balanced')
            check(proof['restored'] == PROFILES[target] and proof['sameClient'], name+' restore')
        if name in ('extend','mirror'):
            check(proof['firstGreen'] == [name == 'mirror', True], name+' initial output')
    soak = data['endurance']
    check(soak['status'] == 0 and soak['exits'] == [0,0,0] and soak['pixels'] == 88 and soak['audioCycles'] == 11, 'endurance')
    check([r[0] for r in soak['fd']] == list(range(1,89)) and min(min(r[1:]) for r in soak['fd']) > 3, 'descriptor samples')
    check(soak['sameProcesses'] and all(t > 0 for t in soak['suspendSeconds']), 'session continuity')
    check(data['production']['status'] == 'ready' and data['production']['noLabProcesses'], 'cleanup')
    if dist:
        archive = dist/'Omaroid-Surface-Lab-arm64.tar.gz'
        check(hashlib.sha256(archive.read_bytes()).hexdigest() == digest, 'archive hash')
        check(hashlib.sha256((dist/'Omaroid-Surface-debug.apk').read_bytes()).hexdigest() == release['apkSHA256'], 'APK hash')
        with tarfile.open(archive) as kit:
            files = {m.name: hashlib.sha256(kit.extractfile(m).read()).hexdigest() for m in kit if m.isfile()}
        check(files == release['files'], 'archive contents')
    print('Release timings, functional checks, endurance and cleanup verified')


def verify(path, dist=None):
    data = json.loads((path/'result.json').read_text())
    raw = (path/'samples.json').read_bytes()
    check(hashlib.sha256(raw).hexdigest() == data['samplesSHA256'], 'sample hash')
    samples = json.loads(raw)
    for suite in data['measurements']:
        check(suite['summary'] == summarize(suite['rows']), 'mismatched summary')
        for row in suite['rows']:
            mode = row['mode']
            profile = mode.split(':')[-1] if ':' in mode else 'balanced'
            check(row['output'] == PROFILES[profile], 'geometry or refresh')
            if mode in ('game', 'game-shm'):
                check(row['passed'] and row['path'] == ('wsi' if mode == 'game' else 'shm'), 'wrong game renderer')
                check(row['size'] == [1200,800] and row['gpuWait'] >= row['frames'] and row['draws'] >= row['frames'], 'game GPU path')
                check(row['frames'] == row['verified'] > 0 and row['changes'] >= 4 and row['markerImages'] >= row['transitions'] >= 3, 'game work')
                check('Adreno' in row['device'] and row['elapsedNs'] >= 6000000000 and row['score'] > 0, 'game evidence')
                same(row['clientHz'], row['frames'] * 1e9 / row['elapsedNs'])
            else:
                verify_series(row, samples.pop(f"{suite['id']}/{row['round']}/{mode}"))
        print(suite['id'], len(suite['rows']), 'runs;', sum(r['passed'] for r in suite['rows']), 'strict passes')
    check(not samples, 'unmatched timestamps')
    expected = {'benchmark' if p == 'balanced' else 'benchmark:'+p for p in PROFILES}
    check(set(data['measurements'][0]['summary']) == expected | {'input-test','mouse-test','pad-test','game','game-shm'}, 'matrix')
    check(len(data['thermal']) == 10 and all(t['ac'] and t['status'] == 0 for t in data['thermal']), 'thermal snapshots')
    verify_release(data, dist)


if __name__ == '__main__':
    verify(Path(sys.argv[1]), Path(sys.argv[2]) if len(sys.argv) == 3 else None)
