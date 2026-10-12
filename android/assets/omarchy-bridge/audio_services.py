"""Private session audio; supervise only children started by this launcher."""
import json
import importlib.util
import os
from pathlib import Path
import signal
import re
import stat
import subprocess
import sys
import tempfile
import time

PROGRAMS = {name: '/usr/bin/' + name for name in
            ('pipewire', 'wireplumber', 'pipewire-pulse', 'pactl')}


def require_owned(directory):
    info = directory.lstat()
    fifo = (directory / 'audio.pcm').lstat()
    if (not stat.S_ISDIR(info.st_mode) or stat.S_IMODE(info.st_mode) != 0o700
            or info.st_uid != os.geteuid() or not stat.S_ISFIFO(fifo.st_mode)
            or stat.S_IMODE(fifo.st_mode) != 0o600 or fifo.st_uid != os.geteuid()):
        raise ValueError('Private current-session audio directory and FIFO required')


def publish(directory, state):
    with tempfile.NamedTemporaryFile(mode='w', dir=directory, prefix='.state-', delete=False) as output:
        temporary = Path(output.name)
        json.dump(state, output)
    try:
        temporary.replace(directory / 'state.json')
    finally:
        temporary.unlink(missing_ok=True)


def android_ready(directory):
    try:
        descriptor = os.open(directory / 'android-state.json', os.O_RDONLY | os.O_NOFOLLOW)
        try:
            info = os.fstat(descriptor)
            if (not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid()
                    or stat.S_IMODE(info.st_mode) != 0o600 or info.st_size > 256):
                return False
            value = json.loads(os.read(descriptor, 257))
            return isinstance(value, dict) and value.get('state') == 'ready'
        finally:
            os.close(descriptor)
    except (OSError, ValueError):
        return False


def stop(children):
    for child in reversed(children):
        if child.poll() is None:
            child.terminate()
    for child in reversed(children):
        try:
            child.wait(timeout=1)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait(timeout=1)


def microphone_endpoint(directory, environment, pactl):
    try:
        source = Path(__file__).with_name('microphone_source.py')
        spec = importlib.util.spec_from_file_location('loopy_owned_microphone_source', source)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module.Endpoint(directory, environment, pactl)
    except (OSError, ValueError, ImportError):
        return None


def serve(command, directory, environment, programs=PROGRAMS, readiness_seconds=5):
    directory = Path(directory)
    require_owned(directory)
    if not command or not command[0].startswith('/'):
        raise ValueError('Absolute original desktop command required')
    audio_env = dict(environment, XDG_CONFIG_HOME=str(directory / 'config'),
                     XDG_STATE_HOME=str(directory / 'state'), XDG_CACHE_HOME=str(directory / 'cache'))
    children = []
    desktop = None
    microphone = None
    state = {'ready': False, 'running': False, 'reason': 'starting'}
    publish(directory, state)
    try:
        try:
            for name in ('pipewire', 'wireplumber', 'pipewire-pulse'):
                children.append(subprocess.Popen([programs[name]], env=audio_env,
                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
            deadline = time.monotonic() + readiness_seconds
            while time.monotonic() < deadline and all(child.poll() is None for child in children):
                try:
                    result = subprocess.run([programs['pactl'], 'get-default-sink'], env=audio_env,
                        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                        timeout=min(.5, max(.05, deadline - time.monotonic())))
                    ready = result.returncode == 0 and result.stdout.strip() == b'loopy_android_sink'
                except subprocess.TimeoutExpired:
                    ready = False
                if ready:
                    state = {'ready': True, 'running': True, 'reason': 'ready'}
                    break
                time.sleep(.05)
            if not state['ready']:
                state['reason'] = 'audio-services-unavailable'
                stop(children)
                children.clear()
        except (OSError, subprocess.SubprocessError):
            state['reason'] = 'audio-services-start-failed'
            stop(children)
            children.clear()
        publish(directory, state)
        if state['running']:
            microphone = microphone_endpoint(directory, audio_env, programs['pactl'])
        desktop = subprocess.Popen(command, env=environment)
        while desktop.poll() is None:
            output_ready = android_ready(directory)
            if state['running'] and (not output_ready or any(child.poll() is not None for child in children)):
                state.update(running=False, reason='audio-service-exited' if output_ready else 'android-output-unavailable')
                publish(directory, state)
                if microphone is not None:
                    microphone.close()
                    microphone = None
                stop(children)
                children.clear()
            if microphone is not None:
                microphone.tick()
            time.sleep(.1)
        return desktop.returncode
    finally:
        if microphone is not None:
            microphone.close()
        stop(([desktop] if desktop is not None else []) + children)
        state['running'] = False
        publish(directory, state)


def main():
    os.umask(0o077)
    if len(sys.argv) < 3 or sys.argv[1] != '--':
        raise ValueError('Original desktop command required after --')
    directory = os.environ.get('LOOPY_AUDIO_DIR', '')
    if not re.fullmatch(r'/run/loopy/o[0-9a-f]{8}/audio', directory):
        raise ValueError('Current session audio path required')
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    return serve(sys.argv[2:], Path(directory), dict(os.environ))


if __name__ == '__main__':
    sys.exit(main())
