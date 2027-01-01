import argparse
import contextlib
import io
import json
from pathlib import Path
import statistics
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'experiments/y900-android-output'))
import motion


def sample(path, task):
    lines = path.read_text().splitlines()
    values = dict(row.removeprefix('INSTRUMENTATION_RESULT: ').split('=', 1) for row in lines
                  if row.startswith('INSTRUMENTATION_RESULT: '))
    if ('INSTRUMENTATION_CODE: -1' not in lines or 'failure' in values or values.get('passed') != task
            or values.get('exit') != '0' or int(values['appCpuMs']) <= 0):
        raise ValueError(f'failed instrumentation: {path}')
    report = io.StringIO()
    with contextlib.redirect_stdout(report):
        motion.summarize(values['sent'].replace('|', '\n'), values['received'].replace('|', '\n'), 'input')
    data = json.loads(next(line[7:] for line in report.getvalue().splitlines() if line.startswith('RESULT ')))
    if data['frames'] != 361 or data['size'] != [1158, 732]:
        raise ValueError(f'unexpected workload: {path}')
    sent, received = json.loads(next(line[8:] for line in report.getvalue().splitlines() if line.startswith('SAMPLES ')))
    data.update(package=values['package'], sink=values['sinkSize'], appCpuMs=int(values['appCpuMs']),
                startNs=sent[0], endNs=received[-1])
    return data


def compare(directory):
    runs = {task: [sample(directory / f'ab-{n}-{task}.log', task) for n in range(1, 6)]
            for task in ('input', 'input-display')}
    if len({row['package'] for group in runs.values() for row in group}) != 1:
        raise ValueError('different packages')
    previous = 0
    for pair in zip(runs['input'], runs['input-display']):
        for row in pair:
            if row['startNs'] <= previous:
                raise ValueError('duplicate, overlapping or out-of-order samples')
            previous = row['endNs']
    sizes = {task: {row['sink'] for row in group} for task, group in runs.items()}
    if sizes['input'] != {'1920x1280'} or len(sizes['input-display']) != 1 or sizes['input'] == sizes['input-display']:
        raise ValueError('unexpected or identical output sizes')
    summary = {}
    for task, group in runs.items():
        stats = {'sink': group[0]['sink']}
        for metric in ('keyMedianMs', 'keyP95Ms', 'observerCorePercent', 'appCpuMs'):
            values = [row[metric] for row in group]
            stats[metric] = dict(median=statistics.median(values), low=min(values), high=max(values))
        summary[task] = stats
    return {'summary': summary, 'runs': runs}


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('directory', type=Path)
    print(json.dumps(compare(parser.parse_args().directory), indent=2))
