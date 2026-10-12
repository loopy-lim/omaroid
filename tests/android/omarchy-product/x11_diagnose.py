"""Bounded real xkbcomp probe in the installed product's ordinary app UID."""
import json
import os
from pathlib import Path
import select
import shlex
import subprocess
import sys
import time

folder = Path(sys.argv[1])
assert folder.parent == Path('/run/loopy') and folder.name.startswith('x11-')
keymap = folder / 'input.xkb'
keymap.write_text('''xkb_keymap {
 xkb_keycodes { include "evdev+aliases(qwerty)" };
 xkb_types { include "complete" };
 xkb_compatibility { include "complete" };
 xkb_symbols { include "pc+us+inet(evdev)" };
 xkb_geometry { include "pc(pc105)" };
};
''')
report = {'uid': os.getuid(), 'physical_device': False, 'commands': [],
          'kernel_version': Path('/proc/version').read_text(),
          'uname_release': os.uname().release, 'uname_version': os.uname().version}
assert report['uname_release'] in report['kernel_version'] and report['uname_version'] in report['kernel_version']
for command in [
    ['/usr/bin/libreoffice', '--version'],
    ['/usr/bin/Xwayland', '-version'],
    ['/usr/bin/xkbcomp', '-w', '10', '-xkm', str(keymap), str(folder / 'compiled.xkm')],
]:
    result = subprocess.run(command, capture_output=True, text=True, timeout=20)
    report['commands'].append({'command': command, 'exit': result.returncode,
        'stdout': result.stdout[:8192], 'stderr': result.stderr[:16384]})
output = folder / 'compiled.xkm'
report['compiled_bytes'] = output.stat().st_size if output.exists() else 0
report['status'] = 'passed' if all(c['exit'] == 0 for c in report['commands']) and report['compiled_bytes'] > 256 else 'failed'
shell_command = shlex.join(['/usr/bin/xkbcomp', '-w', '1', '-R/usr/share/X11/xkb', '-xkm', '-', str(folder / 'shell.xkm')])
credential_child = '''import json,os,sys
print(json.dumps({'uid':os.getuid(),'gid':os.getgid(),'euid':os.geteuid(),'egid':os.getegid()}),flush=True)
os.setgid(os.getgid())
print('SAME_GID_OK',flush=True)
os.setuid(os.getuid())
print('SAME_UID_OK',flush=True)
os.execl('/bin/sh','sh','-c',sys.argv[1])
'''
comparisons = []
for label, command in [('shell_stdin', ['/bin/sh', '-c', shell_command]),
        ('same_ids_then_shell', ['/usr/bin/python', '-c', credential_child, shell_command])]:
    result = subprocess.run(command, input=keymap.read_text(), capture_output=True, text=True, timeout=20)
    comparisons.append({'label': label, 'exit': result.returncode, 'stdout': result.stdout[:4096], 'stderr': result.stderr[:8192]})
report['launch_comparisons'] = comparisons
identity_script = '''import json,os,sys
u,g=os.getresuid(),os.getresgid()
assert len(set(u))==1 and len(set(g))==1 and u[0]>=10000 and g[0]>=10000
name=sys.argv[1]
args={'setuid':(u[0],),'setgid':(g[0],),'setresuid':u,'setresgid':g}[name]
if len(sys.argv)>2: args=(int(sys.argv[2]),)
r={'call':name,'before_uid':u,'before_gid':g}
try: getattr(os,name)(*args); r['ok']=True
except OSError as e: r.update(ok=False,errno=e.errno,error=str(e))
r.update(after_uid=os.getresuid(),after_gid=os.getresgid())
r['kernel_identity']=[v for v in open('/proc/self/status').read().splitlines() if v.startswith(('Uid:','Gid:'))]
r['kernel_ids_unchanged']=all([int(x) for x in line.split()[1:]] == [u[0] if line.startswith('Uid:') else g[0]]*4 for line in r['kernel_identity']) and len(r['kernel_identity'])==2
print(json.dumps(r))
'''
report['same_identity_calls'] = []
for call in ('setuid', 'setgid', 'setresuid', 'setresgid'):
    result = subprocess.run(['/usr/bin/python', '-c', identity_script, call], capture_output=True, text=True, timeout=10)
    report['same_identity_calls'].append({'exit': result.returncode, 'stdout': result.stdout[:2048], 'stderr': result.stderr[:2048]})
report['identity_change_rejections'] = []
for call, target in [('setuid', 0), ('setgid', 0), ('setuid', os.getuid() + 1), ('setgid', os.getgid() + 1)]:
    result = subprocess.run(['/usr/bin/python', '-c', identity_script, call, str(target)], capture_output=True, text=True, timeout=10)
    record = json.loads(result.stdout)
    record['target'] = target
    report['identity_change_rejections'].append(record)
same = [json.loads(v['stdout']) for v in report['same_identity_calls']]
unchanged = all(v['before_uid'] == v['after_uid'] and v['before_gid'] == v['after_gid'] and v['kernel_ids_unchanged']
    for v in same + report['identity_change_rejections'])
if not (all(v['ok'] for v in same) and all(not v['ok'] for v in report['identity_change_rejections']) and unchanged):
    report.update(status='failed', identity_regression='same IDs must succeed, different IDs must fail, all kernel IDs must remain unchanged')
tagged = subprocess.run([str(folder / 'tagged-sigsys-current')], capture_output=True, text=True, timeout=20)
report['tagged_sigsys'] = {'exit': tagged.returncode, 'stdout': tagged.stdout[:8192], 'stderr': tagged.stderr[:8192]}
if tagged.returncode != 0 or tagged.stdout.count(': PASS') != 4:
    report.update(status='failed', signal_regression='existing four tagged and base-policy signal cases must pass')
if len(sys.argv) > 2 and sys.argv[2] == 'session':
    report['parent_wayland_display'] = os.environ.get('WAYLAND_DISPLAY')
    report['existing_x_display'] = os.environ.get('DISPLAY')
    original = subprocess.run(['/usr/bin/xprop', '-root'], capture_output=True, text=True, timeout=10)
    report['original_x11_query'] = {'exit': original.returncode, 'stdout': original.stdout[:8192], 'stderr': original.stderr[:4096]}
    if original.returncode != 0:
        report.update(status='failed', original_x11_error='Original Hyprland-managed Xwayland must accept a real X11 connection')
    read, write = os.pipe()
    command = ['/usr/bin/Xwayland', '-verbose', '3', '-rootless', '-nolisten', 'tcp', '-displayfd', str(write), '-terminate', '1']
    with (folder / 'xwayland.log').open('wb') as log:
        process = subprocess.Popen(command, pass_fds=(write,), stdout=log, stderr=log)
        os.close(write)
        server = {'command': command, 'pid': process.pid}
        try:
            end = time.monotonic() + 30
            display = b''
            while time.monotonic() < end and process.poll() is None:
                if select.select([read], [], [], .1)[0]:
                    display += os.read(read, 32)
                    if b'\n' in display: break
            server['display_number'] = display.decode(errors='replace').strip()
            server['exit_before_query'] = process.poll()
            if not display.strip().isdigit():
                raise AssertionError('Xwayland did not publish a ready X display')
            query = subprocess.run(['/usr/bin/xprop', '-display', ':' + display.decode().strip(), '-root'],
                capture_output=True, text=True, timeout=10)
            server['query'] = {'exit': query.returncode, 'stdout': query.stdout[:4096], 'stderr': query.stderr[:4096]}
            assert query.returncode == 0, 'Real X11 root property query failed'
        except Exception as error:
            report.update(status='failed', error=str(error))
        finally:
            os.close(read)
            if process.poll() is None:
                process.terminate()
                try: process.wait(timeout=3)
                except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=3)
            server['exit_after_cleanup'] = process.returncode
            server['log'] = (folder / 'xwayland.log').read_text(errors='replace')[:16384]
            report['server'] = server
(folder / 'result.json').write_text(json.dumps(report, indent=2))
print(json.dumps({'status': report['status'], 'compiled_bytes': report['compiled_bytes']}))
sys.exit(0 if report['status'] == 'passed' else 1)
