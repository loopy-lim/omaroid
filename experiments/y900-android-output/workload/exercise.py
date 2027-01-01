from concurrent.futures import ThreadPoolExecutor
import importlib.util
import json
import os
from pathlib import Path
import secrets
import statistics
import subprocess
import sys
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parent


def local(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / (name+'.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


launcher = local('launch')
compile_game = local('build').build


def workload(work, mode, stop, counts):
    rt = work/'rt'
    while not (rt/'ready').is_file():
        if stop.wait(.01):
            return
    obj = work/'obj'
    if mode not in ('busy', 'vulkan-busy'):
        (rt/'go').touch()
        return
    while not (rt/'finished').exists() and not stop.is_set():
        if not counts:
            (rt/'go').touch()
        compile_game(obj, not counts)
        counts.append(time.monotonic_ns())


def verify(mode, rt, output):
    result = json.loads((rt/'browser.json').read_text())
    stamp, *times = (rt/'timing').read_text().splitlines()
    samples = [list(map(int, line.split())) for line in times]
    if len(samples) != 90 or any(t<=s or (i and s<=samples[i-1][1]) for i,(s,t) in enumerate(samples)):
        raise ValueError('clock or sequence')
    if not result['launch'] < int(stamp) < samples[0][0]:
        raise ValueError('paint out of range')
    if result['events'] != [30]*3 or result['step'] != 90 or not result['textOK'] or not result['finished']:
        raise ValueError('incomplete DOM work')
    result.update(paint=int(stamp), samples=samples)
    print('BROWSER', json.dumps(result), flush=True)
    for offset, name in enumerate(('type','click','wheel')):
        values = [(b-a)/1e6 for a,b in samples[30*offset:30*offset+30]]
        print(name, statistics.median(values), statistics.quantiles(values,n=100,method='inclusive')[94], max(values))


def main(mode):
    if mode == 'game':
        with tempfile.TemporaryDirectory(dir=ROOT) as d:
            obj = Path(d)/'obj'
            compile_game(obj, True)
            first = (obj/'game').read_bytes()
            compile_game(obj, False)
            if (obj/'game').read_bytes() != first:
                raise RuntimeError('nonreproducible link')
            binary = ROOT/'device-game'
            with os.fdopen(os.open(binary, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o500), 'wb') as output:
                output.write(first)
            try:
                if binary.read_bytes() != first:
                    raise RuntimeError('staged build changed')
                subprocess.run([sys.executable,'-I','-B','launch.py','--lab','game'], check=True, timeout=58)
            finally:
                binary.unlink()
        return
    launcher.LAB['CHECKS'] += (mode,)
    launcher.LAB['verify'] = verify
    env = dict(os.environ, CLASSPATH=str(ROOT/'work.jar')+':'+str(ROOT/'probe.jar'))
    for k in ('LD_PRELOAD','LD_LIBRARY_PATH'):
        env.pop(k,None)
    instance = secrets.randbits(30)
    with tempfile.TemporaryDirectory(dir=launcher.PREFIX.parent / 'home',prefix='.surface-test-') as d:
        work = Path(d)
        rt = work/'rt'
        args = ['/system/bin/app_process','/system/bin','org.omaroid.surface.WorkProbe',str(ROOT/'libsurface.so'),str(instance),d]
        with launcher.presenter(args,env) as host, ThreadPoolExecutor(1) as pool:
            stop, counts = threading.Event(), []
            worker = pool.submit(workload,work,mode,stop,counts)
            try:
                launcher.run(work, os.getuid(), instance, host, benchmark=mode)
            except Exception:
                for name in ('error','browser.json','chrome.log','failed-line'):
                    if (rt/name).is_file():
                        print(name,(rt/name).read_text(errors='replace')[-1700:],flush=True)
                raise
            finally:
                stop.set()
                worker.result()
            if mode in ('busy','vulkan-busy') and len(counts)<2:
                raise RuntimeError('insufficient concurrent build work')


if __name__ == '__main__':
    if len(sys.argv) != 2 or sys.argv[1] not in ('idle','busy','vulkan','vulkan-busy','offscreen','game'):
        raise SystemExit('expected a browser workload or game')
    main(sys.argv[1])
