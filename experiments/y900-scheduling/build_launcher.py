#!/usr/bin/env python3
"""Run GNU make with fewer jobs than the allowed CPU count and a lower priority."""
import argparse
import json
import os
import re
import signal
import sys

NAME = 'y900-build-launcher'
JOBS = re.compile(r'-[bBdehikLmnNpqrRsStvw]*j[0-9]*|--jobs(?:=[0-9]+)?')
JOBSERVER_FD = re.compile(r'--jobserver-(?:auth|fds)=([0-9]{1,10}),([0-9]{1,10})')


def inherited_pair(word):
    match = JOBSERVER_FD.fullmatch(word)
    if match:
        pair = tuple(map(int, match.groups()))
        try:
            if all(os.get_inheritable(fd) for fd in pair):
                return pair
        except (OSError, OverflowError):
            pass
    return None


def parallelism(make_args):
    explicit, jobserver, fds = False, False, None
    for name in ('GNUMAKEFLAGS', 'MAKEFLAGS', None):
        words = os.environ.get(name, '').split() if name else make_args
        if name and words and not words[0].startswith('-') and '=' not in words[0]:
            words[0] = '-' + words[0]
        for word in words:
            if word == '--':
                break
            if JOBS.fullmatch(word):
                explicit = True
            elif word.startswith(('--jobserver-auth=', '--jobserver-fds=')):
                jobserver, fds = True, inherited_pair(word)
    return explicit, jobserver, fds


def main():
    parser = argparse.ArgumentParser(prog=NAME, allow_abbrev=False, description=__doc__)
    parser.add_argument('--reserve', type=int, default=1, metavar='N', help='subtract N from the allowed CPU count')
    parser.add_argument('--nice', type=int, default=10, metavar='N', help='increase nice by N (0 to 19)')
    parser.add_argument('--make', default='make', metavar='PATH', help='GNU make executable')
    parser.add_argument('--plan', action='store_true', help='print the decision as JSON without starting make')
    args, make_args = parser.parse_known_args()
    if '--' in make_args:
        make_args.remove('--')
    if args.reserve < 0 or not 0 <= args.nice <= 19:
        parser.error('expected --reserve >= 0 and --nice between 0 and 19')

    granted = len(os.sched_getaffinity(0))
    jobs = max(1, granted - args.reserve)
    explicit, jobserver, fds = parallelism(make_args)
    add_jobs = not (explicit or jobserver)
    command = [args.make, *([f'-j{jobs}'] if add_jobs else []), *make_args]
    if args.plan:
        print(json.dumps(dict(argv=command, granted_cpus=granted, reserve=args.reserve, jobs=jobs if add_jobs else None,
                              nice=args.nice, add_jobs=add_jobs, explicit_jobs=explicit,
                              jobserver=jobserver, jobserver_fds=fds)))
        return 0

    if jobserver or explicit:
        reason = ('jobserver가 이미 있어' if jobserver else '명시된 -j/--jobs가 있어') + ' -j를 추가하지 않음'
    elif granted <= args.reserve:
        reason = f'여유 {args.reserve}개를 지킬 수 없어 -j1 사용'
    else:
        reason = f'허용 CPU {granted}개 중 {args.reserve}개를 비워 -j{jobs} 사용'
    if fds:
        reason += f', jobserver fd {fds[0]},{fds[1]} 넘김'
    try:
        if args.nice:
            os.nice(args.nice)
    except OSError as error:
        print(f'{NAME}: nice +{args.nice} 적용 실패: {error}', file=sys.stderr)
        return 125
    print(f'{NAME}: {reason}, nice +{args.nice}', file=sys.stderr, flush=True)
    signal.signal(signal.SIGPIPE, signal.SIG_DFL)
    try:
        os.execvp(args.make, command)
    except FileNotFoundError:
        print(f'{NAME}: {args.make!r}을(를) 찾을 수 없음', file=sys.stderr)
        return 127
    except OSError as error:
        print(f'{NAME}: {args.make!r} 실행 실패: {error}', file=sys.stderr)
        return 126


if __name__ == '__main__':
    sys.exit(main())
