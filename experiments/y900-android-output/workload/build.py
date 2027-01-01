import hashlib
import json
import os
from pathlib import Path
import resource
import struct
import subprocess
import time


ROOT = Path(__file__).resolve().parent
PREFIX = Path(os.environ['PREFIX'])
SYS = PREFIX / 'var/lib/proot-distro/containers/omaroid/rootfs'
LIB = SYS / 'usr/lib'
XML = SYS / 'usr/share/wayland-protocols/stable/xdg-shell/xdg-shell.xml'


def build(directory, clean):
    def tool(command, *args):
        subprocess.run([PREFIX / 'bin' / command, *args], cwd=directory, check=True, timeout=15,
                       stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL)

    def cpu():
        s = resource.getrusage(resource.RUSAGE_CHILDREN)
        return s.ru_utime + s.ru_stime

    timings = {}
    start_cpu = cpu()
    start = last = time.monotonic_ns()

    def mark(name):
        nonlocal last
        stamp = time.monotonic_ns()
        timings[name] = stamp-last
        last = stamp

    if clean:
        directory.mkdir(mode=0o700)
        for name in ('vulkan', 'vk_video'):
            (directory / name).symlink_to(PREFIX / 'include' / name)
        tool('wayland-scanner', 'client-header', XML, 'xdg-shell.h')
        tool('wayland-scanner', 'private-code', XML, 'xdg-shell.c')
        mark('wayland')
        tool('glslangValidator', '-V', ROOT / 'relay.comp', '-o', 'relay.spv')
        words = struct.iter_unpack('<I', (directory / 'relay.spv').read_bytes())
        (directory / 'relay.h').write_text('static const uint32_t shader[] = {\n' + ''.join(f'{v:#x},\n' for v, in words) + '};\n')
        mark('shader')
    else:
        (directory / 'game.o').unlink()
        (directory / 'game').unlink()
    flags = ['--target=aarch64-linux-gnu', '--sysroot=' + str(SYS), '-O3', '-fPIE', '-I.', '-isystem', str(SYS/'usr/include')]
    if clean:
        tool('clang', *flags, '-c', 'xdg-shell.c', '-o', 'xdg-shell.o')
        mark('stubs')
    tool('clang', *flags, '-c', ROOT / 'game.c', '-o', 'game.o')
    mark('game')
    tool('ld.lld', '-pie', '--dynamic-linker=/lib/ld-linux-aarch64.so.1', '-o', 'game', LIB/'Scrt1.o',
         'game.o', 'xdg-shell.o', LIB/'libwayland-client.so.0', LIB/'libvulkan.so.1', LIB/'libc.so.6')
    mark('link')
    used = cpu() - start_cpu
    binary = (directory / 'game').read_bytes()
    if not binary.startswith(b'\x7fELF\x02\x01') or binary[18:20] != b'\xb7\0' or b'libvulkan.so.1' not in binary:
        raise ValueError('not an ARM64 Vulkan binary')
    print('BUILD', json.dumps(dict(clean=clean, start=start, end=last, steps=timings, childCpu=used,
                                   size=len(binary), sha256=hashlib.sha256(binary).hexdigest())), flush=True)


if __name__ == '__main__':
    import tempfile
    with tempfile.TemporaryDirectory(dir=ROOT) as temp:
        for clean in (True, False):
            build(Path(temp) / 'obj', clean)
