import fcntl
import hashlib
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile


SHA = 'a606471db8d344def903949c1dab84966dbbca4d27cfe4e91b3fc429c556ff7d'


def location(home):
    return home / ('.surface-dev-' + SHA[:12])


def devkit(home):
    parent = location(home)
    info = parent.lstat()
    if not stat.S_ISDIR(info.st_mode) or stat.S_IMODE(info.st_mode)!=0o700 or info.st_uid!=os.getuid():
        raise PermissionError('unsafe devkit directory')
    path = parent/'devkit08'
    for entry, kind in ((parent/'receipt', stat.S_ISREG), (path, stat.S_ISDIR), (path/'run.sh', stat.S_ISREG)):
        info = entry.lstat()
        if not kind(info.st_mode) or info.st_mode & 0o022 or info.st_uid!=os.getuid():
            raise PermissionError('unsafe devkit entry')
    if (parent/'receipt').read_text()!=SHA:
        raise ValueError('wrong devkit revision')
    return path


def install(home, source):
    dest = location(home)
    lock = os.open(home, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if os.path.lexists(dest):
            raise FileExistsError(dest)
        with tempfile.TemporaryDirectory(dir=home, prefix='.surface-install-') as temp:
            stage = Path(temp)
            with source.open('rb') as archive, tempfile.TemporaryFile(dir=stage) as copy:
                digest = hashlib.sha256()
                while chunk := archive.read(1024*1024):
                    digest.update(chunk)
                    copy.write(chunk)
                if digest.hexdigest() != SHA:
                    raise ValueError('unrecognized devkit archive')
                copy.seek(0)
                subprocess.run(['/data/data/com.termux/files/usr/bin/tar','--no-same-owner','--zstd','-xf','-'],
                               cwd=stage, stdin=copy, check=True)
            with os.fdopen(os.open(stage/'receipt', os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o400), 'w') as marker:
                marker.write(SHA)
            stage.rename(dest)
        return devkit(home)
    finally:
        os.close(lock)


if __name__ == '__main__':
    print(install(Path('/data/data/com.termux/files/home'), Path(sys.argv[1])))
