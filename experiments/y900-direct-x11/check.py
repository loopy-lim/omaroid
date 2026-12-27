"""Build against the Y900 Aquamarine tree and run on a new, authenticated Xvfb only."""

import argparse
import hashlib
import os
from pathlib import Path
import resource
import select
import shlex
import socket
import struct
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
SOURCES = {
    'src/allocator/SHM.cpp': '807566682b66bdc0c170dbd5b85fe7171c58f517073e22718226ea2b6cce5e4b',
    'src/allocator/Swapchain.cpp': '90e76065d0eacafb159ace194a685fb76229dab8078398b99a6cee0892cca50f',
    'include/aquamarine/buffer/Buffer.hpp': '5ad474090ce7241dcaae2b2bc8ebf6dae733314e878a151b55f4128f441f5015',
}


def build_probe(source, build, probe, env):
    for path, digest in SOURCES.items():
        if hashlib.sha256((source / path).read_bytes()).hexdigest() != digest:
            raise SystemExit(f'not the pinned Y900 source: {path}')
    cache = (build / 'CMakeCache.txt').read_text().splitlines()
    if f'CMAKE_HOME_DIRECTORY:INTERNAL={source}' not in cache:
        raise SystemExit('CMake source/build mismatch')
    library = (build / 'libaquamarine.so.13').resolve(strict=True)
    print('Aquamarine:', library, hashlib.sha256(library.read_bytes()).hexdigest(), flush=True)
    flags = subprocess.check_output(['pkg-config', '--cflags', '--libs', 'xcb-shm', 'xcb', 'hyprutils',
                                     'libdrm', 'pixman-1'], text=True, env=env)
    subprocess.run([env.get('CXX', 'c++'), '-std=c++23', '-Wall', '-Wextra', '-isystem', source / 'include',
                    HERE / 'shm_window.cpp', HERE / 'check.cpp', library, *shlex.split(flags), '-o', probe],
                   check=True, env=env)


def run_private(xvfb, probe, build, env):
    cookie = os.urandom(16)
    auth = probe.parent / 'Xauthority'
    fields = (b'', b'', b'MIT-MAGIC-COOKIE-1', cookie)
    auth.write_bytes(b'\xff\xff' + b''.join(struct.pack('!H', len(f)) + f for f in fields))
    with subprocess.Popen([xvfb, '-displayfd', '1', '-auth', auth, '-nolisten', 'tcp', '-noreset',
                           '-extension', 'GLX', '-screen', '0', '128x96x24'], stdout=subprocess.PIPE, env=env) as server:
        try:
            if not select.select([server.stdout], [], [], 8)[0]:
                raise TimeoutError('Xvfb startup')
            display = int(server.stdout.readline())
            with socket.socket(socket.AF_UNIX) as client:
                client.connect(f'/tmp/.X11-unix/X{display}')
                peer = client.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12)
                if struct.unpack('3i', peer)[0] != server.pid:
                    raise RuntimeError('unexpected X11 socket owner')
                subprocess.run([probe, str(client.fileno())], pass_fds=(client.fileno(),), input=cookie,
                               check=True, env=dict(env, LD_LIBRARY_PATH=str(build)), timeout=10)
        finally:
            server.terminate()
            try:
                server.wait(timeout=4)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('build', type=Path)
    parser.add_argument('--xvfb', default='Xvfb')
    args = parser.parse_args()
    scratch = HERE.parents[1] / 'build'
    scratch.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='direct-x11.', dir=scratch) as work:
        resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
        env = dict(os.environ, TMPDIR=work, LIBGL_ALWAYS_SOFTWARE='1')
        for name in ('DISPLAY', 'XAUTHORITY', 'WAYLAND_DISPLAY', 'WAYLAND_SOCKET', 'LD_PRELOAD'):
            env.pop(name, None)
        probe = Path(work) / 'check'
        build_probe(args.source.resolve(), args.build.resolve(), probe, env)
        run_private(args.xvfb, probe, args.build.resolve(), env)


if __name__ == '__main__':
    main()
