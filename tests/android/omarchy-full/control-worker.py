"""Owned public Android fixture transport inside the actual compositor's PRoot tree.

PRoot shortens long UNIX paths using bindings shared only within one tree.
This test worker executes real hyprctl and original Quickshell; it is not a
production command bridge and supplies no fake compositor or shell responses.
"""
import json
import os
from pathlib import Path
import subprocess
import time

runtime = Path(os.environ['XDG_RUNTIME_DIR'])
signature = os.environ['HYPRLAND_INSTANCE_SIGNATURE']
control = runtime / 'hypr' / signature / '.socket.sock'
events = runtime / 'hypr' / signature / '.socket2.sock'
if not control.is_socket() or not events.is_socket():
    raise RuntimeError('Both real guest Hyprland IPC sockets must be accessible')


def publish(path, record):
    temporary = path.with_suffix(path.suffix + '.new')
    temporary.write_text(json.dumps(record))
    temporary.replace(path)


def step(active, state, **fields):
    record = dict(active, state=state, **fields)
    publish(runtime / 'worker-active.json', record)
    print(json.dumps(record), flush=True)


def run_query(argv, active, timeout_ms):
    # subprocess.run waits indefinitely after killing a timed-out POSIX child.
    # Keep that reap bounded and observable in the actual PRoot child tree.
    step(active, 'spawning')
    child = subprocess.Popen(argv, stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    child_fields = {'child_pid': child.pid}
    step(active, 'communicating', **child_fields)
    result = {}
    try:
        remaining = max(.001, timeout_ms / 1000 - (time.monotonic() - active['started_monotonic']))
        stdout, stderr = child.communicate(timeout=remaining)
        result = {'exit_code': child.returncode, 'stdout': stdout[:1048576].decode(errors='replace'),
                  'stderr': stderr[:1048576].decode(errors='replace'), 'timed_out': False,
                  'truncated': max(len(stdout), len(stderr)) > 1048576, 'child_pid': child.pid}
    except subprocess.TimeoutExpired as error:
        step(active, 'killing-timed-out-child', **child_fields)
        child.kill()
        step(active, 'reaping-timed-out-child', **child_fields)
        reaped = True
        try: child.wait(timeout=2)
        except subprocess.TimeoutExpired: reaped = False
        result = {'exit_code': -1, 'stdout': (error.stdout or b'')[:1048576].decode(errors='replace'),
                  'stderr': str(error), 'timed_out': True, 'truncated': False,
                  'child_pid': child.pid, 'child_reaped': reaped}
    except BaseException:
        child.kill()
        try: child.wait(timeout=2)
        except subprocess.TimeoutExpired: pass
        raise
    finally:
        child.stdout.close(); child.stderr.close()
    return result


publish(runtime / 'worker-ready.json', {'signature': signature, 'uid': os.getuid(),
                                       'pid': os.getpid(),
                                       'control_socket': True, 'event_socket': True})
children = []
while True:
    for request in sorted(runtime.glob('query-*.json')):
        reply = request.with_suffix('.response')
        if reply.exists():
            continue
        result = {}
        started = time.monotonic()
        try:
            try:
                size = request.stat().st_size
                text = request.read_text() if size <= 65536 else ''
            except FileNotFoundError:
                # Java removes a consumed request before its reply; a directory
                # snapshot can still contain that name. Do not recreate a reply.
                continue
            if size > 65536:
                raise ValueError('Bounded public fixture request')
            record = json.loads(text)
            timeout_ms = record.get('timeout_ms', 10000)
            if type(timeout_ms) is not int or not 1000 <= timeout_ms <= 45000:
                raise ValueError('Bounded fixture observation timeout')
            argv = record['command']
            if (not isinstance(argv, list) or not argv or len(argv) > 128
                    or any(not isinstance(value, str) or len(value) > 8192 for value in argv)
                    or argv[0] not in ('/usr/bin/env', '/usr/bin/hyprctl', '/usr/bin/quickshell')):
                raise ValueError('Expected only owned public fixture control programs')
            active = {'request': request.name, 'worker_pid': os.getpid(), 'uid': os.getuid(),
                      'command': argv, 'started_monotonic': started, 'timeout_ms': timeout_ms}
            step(active, 'executing')
            if record.get('spawn'):
                child = subprocess.Popen(argv, stdin=subprocess.DEVNULL,
                                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                children.append(child)
                result = {'exit_code': 0, 'stdout': str(child.pid), 'stderr': '', 'timed_out': False, 'truncated': False}
            else:
                result = run_query(argv, active, timeout_ms)
        except Exception as error:
            result = {'exit_code': -1, 'stdout': '', 'stderr': str(error),
                      'timed_out': isinstance(error, subprocess.TimeoutExpired), 'truncated': False}
        result['elapsed_ms'] = round((time.monotonic() - started) * 1000)
        publish(runtime / 'worker-active.json', {'request': request.name, 'worker_pid': os.getpid(),
                                                'uid': os.getuid(), 'state': 'completed', 'result': result})
        print(json.dumps({'request': request.name, 'state': 'completed',
                          'exit_code': result['exit_code'], 'elapsed_ms': result['elapsed_ms'],
                          'timed_out': result['timed_out']}), flush=True)
        publish(reply, result)
    time.sleep(.01)
