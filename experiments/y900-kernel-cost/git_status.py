"""Compare warm tracked-file status under PRoot with and without Linux FSMonitor."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import resource
import shutil
import statistics
import subprocess
import tempfile
import time


MODES = ('scan', 'monitor', 'native')


def experiment(root, git, proot):
    repo = root / 'src'
    repo.mkdir()
    if len(os.fsencode(repo / '.git/fsmonitor--daemon.ipc')) >= 108:
        raise ValueError('Use a shorter private TMPDIR for the PRoot Unix socket')
    env = {k: v for k, v in os.environ.items() if not k.startswith(('GIT_', 'PROOT_'))}
    env.update(HOME=str(root), XDG_CONFIG_HOME=str(root), GIT_CONFIG_NOSYSTEM='1',
               GIT_CONFIG_GLOBAL='/dev/null', GIT_CEILING_DIRECTORIES=str(root), LC_ALL='C',
               PROOT_EXITKILL='1', PROOT_TMP_DIR=str(root))

    def run(*args, environ=env):
        result = subprocess.run(args, cwd=repo, env=environ, capture_output=True, timeout=30)
        if result.returncode or result.stderr:
            raise RuntimeError((args, result.returncode, result.stderr[:512]))
        return result.stdout

    version = run(git, 'version', '--build-options').decode()
    run(git, 'init', '-q', '--template=', '-b', 'main')
    paths = [f'pkg{i // 64:02d}/file{i:04d}.c' for i in range(4096)]
    initial_mtime = int(time.time()) - 60
    for i, name in enumerate(paths):
        path = repo / name
        if i % 64 == 0:
            path.parent.mkdir()
        path.write_text(f'int var{i};\n')
        os.utime(path, (initial_mtime, initial_mtime))
    run(git, 'add', '--', '.')
    for mode in MODES:
        shutil.copyfile(repo / '.git/index', repo / f'.git/index-{mode}')

    def status(mode, changed=None, profile=False):
        settings = dict(env, GIT_INDEX_FILE=str(repo / f'.git/index-{mode}'))
        trace = root / f'{mode}.jsonl'
        if profile:
            settings['GIT_TRACE2_EVENT'] = str(trace)
        flag = 'true' if mode == 'monitor' else 'false'
        cmd = [git, '-c', f'core.fsmonitor={flag}', 'status', '--porcelain=v1', '-uno', '-z']
        if mode != 'native':
            cmd = [proot, '-r', '/', *cmd]
        before = resource.getrusage(resource.RUSAGE_CHILDREN)
        start = time.monotonic_ns()
        output = run(*cmd, environ=settings)
        elapsed = time.monotonic_ns() - start
        after = resource.getrusage(resource.RUSAGE_CHILDREN)
        expected = b''.join((('AM ' if name == changed else 'A  ') + name + '\0').encode() for name in paths)
        if output != expected:
            raise ValueError(f'{mode}: incorrect status for {changed}')
        if profile:
            events = [json.loads(line) for line in trace.read_text().splitlines()]
            counters = {event['key']: int(event['value']) for event in events if event['event'] == 'data'
                        and event['key'] in ('preload/sum_lstat', 'refresh/sum_lstat', 'query/response-length')}
            if mode == 'monitor' and not counters.get('query/response-length'):
                raise ValueError('No FSMonitor response in Git Trace2')
            return counters
        return dict(ms=elapsed / 1e6, voluntary=after.ru_nvcsw - before.ru_nvcsw,
                    sha256=hashlib.sha256(output).hexdigest())

    rows = []
    subprocess.run([git, 'fsmonitor--daemon', 'start'], cwd=repo, env=env, check=True, timeout=15)
    try:
        for mode in MODES * 2:
            status(mode)
        for i in range(8):
            index = i * 577
            name = paths[index]
            stage = root / 'edit'
            stage.write_text('int modified;\n')
            stage.replace(repo / name)
            if i == 0:
                profile = {mode: status(mode, name, profile=True) for mode in MODES}
            else:
                shift = (i - 1) % len(MODES)
                rows.append({mode: status(mode, name) for mode in MODES[shift:] + MODES[:shift]})
            (repo / name).write_text(f'int var{index};\n')
        for mode in MODES:
            status(mode)
    finally:
        run(git, 'fsmonitor--daemon', 'stop')
    summary = {}
    for mode in MODES:
        times = [row[mode]['ms'] for row in rows]
        summary[mode] = dict(medianMs=statistics.median(times), rangeMs=[min(times), max(times)],
                             medianVoluntary=statistics.median(row[mode]['voluntary'] for row in rows))
    return dict(kernel=platform.release(), arch=platform.machine(), git=version, files=len(paths),
                prootSHA256=hashlib.sha256(proot.read_bytes()).hexdigest(), profile=profile, rows=rows, summary=summary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--proot', type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='om-fsm-') as directory:
        report = experiment(Path(directory).resolve(), shutil.which('git'), args.proot.resolve(strict=True))
    print(json.dumps(report, indent=2))
