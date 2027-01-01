import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import tempfile


ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('launch',ROOT/'launch.py')
launcher = importlib.util.module_from_spec(spec)
spec.loader.exec_module(launcher)


def verify(mode, rt, output):
    saved, seen, frames = map(int, re.search(r'EDITOR save=(\d+) seen=(\d+) frames=(\d+)', output).groups())
    proof = json.loads((rt/'edit-proof').read_text())
    if not proof['launch'] < proof['focused'] < saved < seen or (rt/'surface-edit.txt').read_bytes()!=b'omaroid':
        raise RuntimeError('editor check failed')
    print('EDIT', json.dumps(dict(proof, save=saved, seen=seen, frames=frames)), flush=True)


launcher.LAB['CHECKS'] += ('edit',)
launcher.LAB['verify'] = verify
env = dict(os.environ, CLASSPATH=str(ROOT/'editor.jar')+':'+str(ROOT/'probe.jar'))
for name in ('LD_PRELOAD','LD_LIBRARY_PATH'):
    env.pop(name,None)
instance = secrets.randbits(30)
with tempfile.TemporaryDirectory(dir=launcher.PREFIX.parent/'home',prefix='.surface-test-') as d:
    args = ['/system/bin/app_process','/system/bin','org.omaroid.surface.EditorProbe',str(ROOT/'libsurface.so'),str(instance),d]
    with launcher.presenter(args,env) as host:
        launcher.run(Path(d),os.getuid(),instance,host,benchmark='edit')
