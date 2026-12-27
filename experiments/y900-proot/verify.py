"""Linux/glibc host checks: python3 -B verify.py BASELINE PATCHED (set TMPDIR)."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile


PROBE = r'''
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

__attribute__((constructor)) static void tracer_only(void) {
    unsetenv("LD_PRELOAD");
}

int lstat64(const char *path, struct stat64 *buf) {
    int (*real)(const char *, struct stat64 *) = dlsym(RTLD_NEXT, "lstat64");
    if (strcmp(path, getenv("CHECK_PATH")) == 0) {
        int saved = errno;
        write(2, "PROBE_LSTAT\n", 12);
        errno = saved;
    }
    return real(path, buf);
}
'''

GUEST = r'''
import errno, os, stat

def fails(code, func, *args):
    try:
        func(*args)
    except OSError as exc:
        assert exc.errno == code, (args, exc)
    else:
        raise AssertionError(args)

assert 'LD_PRELOAD' not in os.environ
assert os.readlink('marker') == 'real'
assert stat.S_ISLNK(os.lstat('marker').st_mode)
assert stat.S_ISDIR(os.lstat('marker/').st_mode)
assert open('marker/./data').read() == 'bound'
assert open('abs/data').read() == 'bound'
assert os.path.samefile('marker/..', '.')
assert os.readlink('dangling') == 'absent'
assert stat.S_ISLNK(os.lstat('dangling').st_mode)
fails(errno.ENOENT, os.stat, 'dangling')
fails(errno.ENOENT, os.lstat, 'absent')
fails(errno.ENOENT, os.readlink, 'missing/data')
fails(errno.ENOTDIR, os.lstat, 'real/data/child')
fails(errno.ENOTDIR, os.lstat, 'real/data/')
fails(errno.EINVAL, os.readlink, 'real/data')
fails(errno.ELOOP, os.stat, 'loop')
fails(errno.ELOOP, os.open, 'marker', os.O_RDONLY | os.O_NOFOLLOW)
assert os.readlink('loop') == 'loop'
fd = os.open('real', os.O_RDONLY | os.O_DIRECTORY)
assert os.readlink('../marker', dir_fd=fd) == 'real'
assert os.path.samefile('/proc/self/fd/%d' % fd, 'real')
os.close(fd)
os.symlink('real', 'changing')
assert open('changing/data').read() == 'bound'
os.unlink('changing')
fails(errno.ENOENT, os.lstat, 'changing')
os.symlink('absent', 'changing')
assert os.readlink('changing') == 'absent'
fails(errno.ENOENT, os.stat, 'changing')
os.unlink('changing')
print('guest-ok')
'''


def check(root, base, patched):
    lib = root / 'probe.so'
    subprocess.run(['/usr/bin/gcc', '-shared', '-fPIC', '-x', 'c', '-', '-ldl', '-o', lib],
                   input=PROBE, text=True, check=True)
    host, mount = root / 'host', root / 'mount'
    mount.mkdir()
    (host / 'real').mkdir(parents=True)
    (host / 'real/data').write_text('bound')
    for name, dest in [('marker', 'real'), ('abs', mount / 'real'),
                       ('dangling', 'absent'), ('loop', 'loop')]:
        (host / name).symlink_to(dest)
    for f2fs in ('0', '1'):
        reference = None
        for binary, flag in [(base, None), (patched, None), (patched, '0'),
                             (patched, 'yes'), (patched, '1')]:
            env = dict(os.environ, PROOT_TMP_DIR=str(root), PROOT_EXITKILL='1',
                       PROOT_F2FS_WORKAROUND=f2fs, LD_PRELOAD=str(lib), CHECK_PATH=str(host / 'marker'))
            env.pop('PROOT_Y900_FAST_PATHS', None)
            if flag is not None:
                env['PROOT_Y900_FAST_PATHS'] = flag
            result = subprocess.run([binary, '-r', '/', '-b', f'{host}:{mount}', '-w', mount,
                                     '/usr/bin/python3', '-IB', '-c', GUEST],
                                    env=env, text=True, capture_output=True, timeout=30)
            if result.returncode or result.stdout != 'guest-ok\n':
                raise RuntimeError((binary, flag, result.returncode, result.stdout, result.stderr))
            probes = result.stderr.count('PROBE_LSTAT\n')
            if reference is None:
                reference = probes
            if flag == '1':
                if not 0 < probes < reference:
                    raise RuntimeError(('no tracer reduction', probes, reference))
                print(f'F2FS={f2fs}: guest OK; marker tracer lstat64 {reference} -> {probes}')
            else:
                if probes != reference:
                    raise RuntimeError(('unexpected default', flag, probes, reference))


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp), *map(Path.resolve, map(Path, sys.argv[1:])))
