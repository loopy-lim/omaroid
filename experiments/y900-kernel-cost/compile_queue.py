"""Linux host experiment: one PRoot event loop versus four on the same C build."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import resource
import shutil
import statistics
import subprocess
import tempfile
import time


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(src, root, profile_only, compare_paths=False):
    proot = src / 'proot'
    env = dict(HOME=str(root), PATH='/usr/bin:/bin', LC_ALL='C', TMPDIR=str(root),
               PROOT_TMP_DIR=str(root), PROOT_EXITKILL='1')
    files = [p.relative_to(src) for group in ('extension/fake_id0', 'execve', 'path')
             for p in (src / group).glob('*.c')]
    files.sort(key=lambda p: (-(src / p).stat().st_size, str(p)))
    if len(files) != 32 or not all(re.fullmatch(r'[a-z0-9_/-]+\.c', str(p)) for p in files):
        raise ValueError('Expected 32 PRoot translation units')
    for path in [*files, Path('syscall/sysnums.list'), *(p.relative_to(src) for p in src.rglob('*.h'))]:
        (root / path).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src / path, root / path)
    targets = [str(path.with_suffix('.o')) for path in files]
    groups = [targets[i::4] for i in range(4)]
    make = ['/usr/bin/make', '-s', '-f', 'Build.mk']
    trace = [str(proot), '-r', '/']
    commands = {
        'native8': [[*make, '-j8', *targets]],
        'one2': [[*trace, *make, '-j2', *targets]],
        'one8': [[*trace, *make, '-j8', *targets]],
        'shared': [[*trace, '/bin/sh', './lanes.sh']],
        'split': [[*trace, *make, '-j2', *group] for group in groups],
    }
    for key in ('native8', 'one2', 'one8'):
        commands[key + '-flag'] = [[*commands[key][0], 'EXTRA=-fno-canonical-system-headers']]
    pairs = [('one8', 'one8-flag'), ('shared', 'split'), ('one2', 'one2-flag'), ('native8', 'native8-flag')]
    if compare_paths:
        commands = {'original': [[str(src.parent / 'baseline'), '-r', '/', *make, '-j8', *targets]],
                    'off': commands['one8'], 'on': commands['one8'], 'native8': commands['native8']}
        pairs = [('off', 'on'), ('original', 'native8')]
    (root / 'Build.mk').write_text('%.o: %.c\n\t/usr/bin/gcc -D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -I. -O2 $(EXTRA) -Wno-deprecated-declarations -Wno-stringop-overflow -MD -c $< -o $@\n')
    (root / 'lanes.sh').write_text(''.join(' '.join([*make, '-j2', *lane]) + f' & p{i}=$!\n'
                                          for i, lane in enumerate(groups)) +
                                   'err=0\n' + ''.join(f'wait "$p{i}" || err=1\n' for i in range(4)) + 'exit "$err"\n')
    reference = None

    def build(case, profile=False):
        nonlocal reference
        for name in targets:
            for path in (root / name, (root / name).with_suffix('.d')):
                path.unlink(missing_ok=True)
        samples = {}
        with tempfile.TemporaryFile(dir=root) as log:
            settings = env if case not in ('off', 'on') else dict(env, PROOT_Y900_FAST_PATHS=str(int(case == 'on')))
            usage = resource.getrusage(resource.RUSAGE_CHILDREN)
            start = time.monotonic_ns()
            children = [subprocess.Popen(cmd, cwd=root, env=settings, stdout=log, stderr=log) for cmd in commands[case]]
            if profile:
                while any(child.poll() is None for child in children):
                    for child in children:
                        try:
                            samples[child.pid] = int(Path(f'/proc/{child.pid}/schedstat').read_text().split()[0])
                        except (FileNotFoundError, ProcessLookupError):
                            pass
                    time.sleep(.003)
            codes = [child.wait() for child in children]
            elapsed = time.monotonic_ns() - start
            after = resource.getrusage(resource.RUSAGE_CHILDREN)
            if any(codes) or log.tell():
                log.seek(0)
                raise RuntimeError((case, codes, log.read(2000)))
        objects = [root / name for name in targets]
        if any(not p.stat().st_size or not p.with_suffix('.d').stat().st_size for p in objects):
            raise ValueError('Missing output')
        checksum = hashlib.sha256(''.join(digest(p) + digest(p.with_suffix('.d')) for p in objects).encode()).hexdigest()
        if reference is None:
            reference = checksum
        if reference != checksum:
            raise ValueError('Different object code: ' + case)
        results = dict(ms=round(elapsed / 1e6, 3), voluntary=after.ru_nvcsw - usage.ru_nvcsw,
                       cpuMs=round(1000 * (after.ru_utime + after.ru_stime - usage.ru_utime - usage.ru_stime), 3))
        if profile:
            results['leaderCpuMs'] = [round(ns / 1e6, 3) for ns in samples.values()]
        return results

    profiles = {key: build(key, True) for key in commands}
    if profile_only:
        return profiles
    rows = []
    load = os.getloadavg()
    for i in range(8):
        shift = (i // 2 if compare_paths else i) % len(pairs)
        order = pairs[shift:] + pairs[:shift]
        rows.append({key: build(key) for pair in order for key in (pair if i % 2 == 0 else reversed(pair))})
    summary = {}
    for key in commands:
        times = [row[key]['ms'] for row in rows]
        summary[key] = dict(medianMs=statistics.median(times), rangeMs=[min(times), max(times)],
                            medianCpuMs=statistics.median(row[key]['cpuMs'] for row in rows))
    metadata = dict(baseline=digest(src.parent / 'baseline'), load=load) if compare_paths else {}
    return dict(**metadata, kernel=platform.release(), arch=platform.machine(), cpus=sorted(os.sched_getaffinity(0)),
                gcc=subprocess.check_output(['/usr/bin/gcc', '-dumpfullversion'], text=True).strip(),
                objectAndDepDigest=reference, proot=digest(proot), objects=targets, profile=profiles, rows=rows, summary=summary)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--src', required=True, type=Path)
    parser.add_argument('--profile-only', action='store_true')
    parser.add_argument('--compare-paths', action='store_true', help='compare the y900-proot build against its baseline')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='om-compile-') as work:
        print(json.dumps(run(args.src.resolve(strict=True), Path(work), args.profile_only, args.compare_paths), indent=2))
