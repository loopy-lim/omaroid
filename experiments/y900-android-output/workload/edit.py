import json
import os
from pathlib import Path
import subprocess
import time


rt = Path(os.environ['XDG_RUNTIME_DIR'])
doc = rt/'surface-edit.txt'
doc.touch(exist_ok=False)
config = Path.home()/'.local/share/code/User'
config.mkdir(parents=True)
(config/'settings.json').write_text(json.dumps({'workbench.startupEditor':'none', 'files.autoSave':'off',
    'telemetry.telemetryLevel':'off', 'update.mode':'none', 'extensions.autoCheckUpdates':False,
    'extensions.autoUpdate':False, 'workbench.tips.enabled':False, 'window.titleBarStyle':'custom'}))
with (rt/'editor.log').open('wb') as log:
    launch = time.monotonic_ns()
    app = subprocess.Popen(['bash','/run/ao/apps.sh','code','--new-window','--no-first-run',
                            '--disable-background-networking','--disable-extensions','--disable-sync',
                            '--disable-updates','--disable-telemetry','--host-resolver-rules=MAP * ~NOTFOUND',
                            str(doc)], stdout=log, stderr=log)
    for _ in range(90):
        client = json.loads(subprocess.check_output(['hyprctl','-j','activewindow']))
        if client.get('class','').lower() == 'code' and client['mapped'] and not client['xwayland'] and doc.name in client['title']:
            break
        time.sleep(.12)
    else:
        raise RuntimeError('editor did not focus document')
    mapped = time.monotonic_ns()
    time.sleep(1)
    (rt/'edit-ready').touch()
    for _ in range(120):
        if (rt/'edit-done').is_file():
            break
        time.sleep(.04)
    if doc.read_bytes()!=b'omaroid':
        raise RuntimeError('edited bytes missing')
    (rt/'edit-proof').write_text(json.dumps(dict(launch=launch, focused=mapped, size=client['size'], bytes=doc.stat().st_size)))
