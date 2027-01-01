import argparse
import os
from pathlib import Path
import re
import runpy
import select
import sys
import tempfile
import time


TASKS = ('probe', 'reconnect', 'player', 'shortcut', 'desktop', 'audio', 'ime', 'game', 'extend', 'mirror')


def read_result(fd, timeout):
    end = time.monotonic()+timeout
    log = bytearray()
    while len(log) < 32768:
        left = end-time.monotonic()
        if left <= 0 or not select.select([fd], [], [], left)[0]:
            raise TimeoutError('instrumentation did not finish')
        chunk = os.read(fd, 4096)
        if not chunk:
            return log.decode().replace('\r','')
        log.extend(chunk)
    raise ValueError('instrumentation result too large')


class Instrumentation:
    pid = None
    returncode = None

    def __init__(self, uid, task):
        self.uid = uid
        self.task = task

    def communicate(self, timeout):
        log = read_result(sys.stdin.fileno(), timeout)
        for key, value in [('peer',str(os.getuid())), ('uid',str(self.uid)), ('outcome','PASS '+self.task)]:
            if re.findall(r'^INSTRUMENTATION_RESULT: '+key+'=(.*)$', log, re.M) != [value]:
                raise RuntimeError('missing instrumentation proof: '+key)
        if not re.search(r'^INSTRUMENTATION_CODE: -1$',log,re.M):
            raise RuntimeError('unexpected test result')
        self.returncode = 0
        return log,None


def exercise(kit, task, instance):
    if instance < 10000 or instance >= 2**30 or task not in TASKS:
        raise ValueError('invalid test input')
    launcher = runpy.run_path(str(kit/'launch.py'))
    uid = launcher['LIVE']['installed_uid']()
    host = Instrumentation(uid, task)
    home = launcher['PREFIX'].parent/'home'
    devkit = runpy.run_path(str(kit/'setup-devkit.py'))['devkit'](home) if task=='desktop' else None
    with tempfile.TemporaryDirectory(dir=home,prefix='.surface-test-') as temp:
        launcher['run'](Path(temp), uid, instance, host, benchmark=None if task in ('probe','reconnect') else task,
                        replacement=task=='reconnect', layout=task if task in ('extend','mirror') else 'single',
                        sound=task in ('audio','desktop'), devkit=devkit)


if __name__=='__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('kit',type=Path)
    parser.add_argument('task')
    parser.add_argument('instance',type=int)
    args = parser.parse_args()
    exercise(args.kit.resolve(),args.task,args.instance)
