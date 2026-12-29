import json
import statistics


def series(lines, tag):
    result = []
    for line in lines:
        name, frame, stamp = line.split()
        if name != tag or int(frame) != 60 + len(result):
            raise ValueError('unexpected sample')
        result.append(int(stamp))
    if len(result) != 361 or not result[0] or not result[-1]:
        raise ValueError('missing timing endpoints')
    return result


def summarize(client, sink, mode='full'):
    idle, header, *sent = client.splitlines()
    tag, duration, idle_guest, idle_host, _ = idle.split()
    name, width, height, hz, compositor, presenter, load = header.split()
    if tag != 'IDLE' or int(duration) < 1_950_000_000 or min(int(hz), int(compositor), int(presenter), int(load)) <= 0:
        raise ValueError('invalid CPU sample')
    state, *received = sink.splitlines()
    label, errors, duplicates, observer = state.split()
    if name != 'MOTION' or label != 'SINK' or int(errors):
        raise ValueError('invalid frame content')
    start, finish = series(sent, 'S'), series(received[:361], 'R')
    keys = series(received[361:], 'K') if len(received) > 361 else []
    times = [t for t in finish if t]
    latency = [(b - a) / 1e6 for a, b in zip(start, finish) if b]
    if min(latency) <= 0 or any(t != sorted(set(t)) for t in (start, times)):
        raise ValueError('invalid clock or frame order')
    elapsed = (start[-1] - start[0]) / 1e9
    summary = dict(size=[int(width), int(height)], seconds=elapsed, frames=len(times),
                   missing=361 - len(times), duplicates=int(duplicates), invalid=int(errors),
                   observedHz=(len(times) - 1) * 1e9 / (finish[-1] - finish[0]),
                   medianMs=statistics.median(latency), p95Ms=statistics.quantiles(latency, n=100, method='inclusive')[94],
                   ticks=[int(compositor), int(presenter)], clockTicks=int(hz),
                   idleNs=int(duration), idleTicks=[int(idle_guest), int(idle_host)],
                   corePercent=[100 * int(v) / int(hz) / elapsed for v in (compositor, presenter)],
                   generatorCorePercent=100 * int(load) / 1e9 / elapsed,
                   observerCorePercent=100 * int(observer) / 1e9 / elapsed)
    if keys:
        if any(not 0 < key < stamp or (i and key < finish[i-1]) for i, (key, stamp) in enumerate(zip(keys, start))):
            raise ValueError('invalid key interval')
        key_latency = [(b - a) / 1e6 for a, b in zip(keys, finish)]
        summary.update(keyMedianMs=statistics.median(key_latency),
                       keyP95Ms=statistics.quantiles(key_latency, n=100, method='inclusive')[94])
        if mode in ('mouse', 'pad'):
            summary[mode + 'MedianMs'] = summary.pop('keyMedianMs')
            summary[mode + 'P95Ms'] = summary.pop('keyP95Ms')
        print('KEYS', json.dumps(keys, separators=(',', ':')), flush=True)
    elif mode in ('input', 'mouse', 'pad'):
        raise ValueError('missing input timestamps')
    print('RESULT', json.dumps(summary), flush=True)
    print('SAMPLES', json.dumps([start, finish], separators=(',', ':')), flush=True)
    if summary['missing'] or summary['duplicates']:
        raise ValueError('missing or duplicate displayed frames')
