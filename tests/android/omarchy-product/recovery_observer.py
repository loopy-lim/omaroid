"""Read-only recovery oracle, launched through the owned Foot in its PRoot tree."""
import json
import os
from pathlib import Path
import re
import signal
import sys
import time

sys.path.insert(0, '/usr/share/loopy/omarchy-bridge')
from hyprland_actions import Hyprland

name, old_pid = sys.argv[1], int(sys.argv[2])
assert re.fullmatch(r'product-watchdog-[0-9]{2}', name)
runtime = Path(os.environ['XDG_RUNTIME_DIR'])
assert re.fullmatch(r'/run/loopy/o[0-9a-f]{8}', str(runtime))
token = os.environ['LOOPY_SESSION']
assert re.fullmatch(r'[0-9a-f-]{36}', token)
root = Path('/run/loopy')
signal.signal(signal.SIGHUP, signal.SIG_IGN)  # Foot closes its PTY when the old compositor exits.


def publish(suffix, record):
    target = root / (name + suffix)
    temporary = target.with_suffix('.new')
    temporary.write_text(json.dumps(record))
    temporary.rename(target)


try:
    old = runtime / 'hypr' / os.environ['HYPRLAND_INSTANCE_SIGNATURE']
    assert int((old / 'hyprland.lock').read_text().splitlines()[0]) == old_pid
    Hyprland(old / '.socket.sock').query('clients')
    publish('-observer-started.json', {'pid': os.getpid(), 'old_pid': old_pid, 'token': token, 'same_tree_ipc': True})
    end = time.monotonic() + 90
    last = {}
    while time.monotonic() < end:
        for candidate in sorted((runtime / 'hypr').iterdir()):
            if candidate == old or not re.fullmatch(r'[0-9a-f]{7,64}_[0-9]{1,20}_[0-9]{1,20}', candidate.name):
                continue
            try:
                pid = int((candidate / 'hyprland.lock').read_text().splitlines()[0])
                if pid == old_pid or Path('/proc', str(pid)).stat().st_uid != os.getuid():
                    continue
                assert ('LOOPY_SESSION=' + token).encode() in Path('/proc', str(pid), 'environ').read_bytes().split(b'\0')
                clients = Hyprland(candidate / '.socket.sock').query('clients')
                last = {'pid': pid, 'signature': candidate.name, 'clients': clients}
                publish('-observer-current.json', last)
                if any(v.get('class') == 'hyprland-dialog' and v.get('mapped') for v in clients):
                    monitors = Hyprland(candidate / '.socket.sock').query('monitors')
                    publish('-observer-result.json', {'status': 'passed', **last, 'monitors': monitors})
                    sys.exit(0)
            except (OSError, ValueError, AssertionError) as error:
                last = {'error_type': type(error).__name__, 'detail': str(error)[:256]}
        time.sleep(.2)
    raise RuntimeError('Original recovery dialog did not map within the owned observation deadline: ' + json.dumps(last))
except Exception as error:
    publish('-observer-result.json', {'status': 'failed', 'error': str(error)[:1024]})
    raise
