"""Install missing profile entry points and upgrade unmodified shipped stubs."""
from pathlib import Path
import os
import stat
import tempfile


SHELL = Path('/usr/share/omaroid/shell')


def upgrade_stub(target, data):
    previous = data.replace(b'/usr/share/omaroid/', b'/usr/share/loopy/')
    before = target.lstat()
    if not stat.S_ISREG(before.st_mode) or before.st_uid != os.getuid() or not before.st_mode & stat.S_IRUSR \
            or before.st_nlink != 1 or before.st_size != len(previous):
        return
    with os.fdopen(os.open(target, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), 'rb') as current:
        if os.fstat(current.fileno()) != before or current.read(len(previous) + 1) != previous:
            return
        with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as output:
            temporary = Path(output.name)
            try:
                output.write(data)
                output.flush()
                os.fsync(output.fileno())
                after = target.lstat()
                if os.path.samestat(before, after) and before.st_ctime_ns == after.st_ctime_ns:
                    os.replace(temporary, target)
            finally:
                temporary.unlink(missing_ok=True)


def install(home=Path.home(), source=SHELL):
    home, source = Path(home), Path(source)
    if home.is_symlink() or any(parent.is_symlink() for parent in home.parents):
        raise ValueError('Shell HOME must not cross symlinks')
    entries = {'.zshrc': f'source {SHELL}/zshrc\n'.encode(),
               '.tmux.conf': f'source-file {SHELL}/tmux.conf\n'.encode()}
    home.mkdir(parents=True, exist_ok=True)
    for name, data in entries.items():
        target = home / name
        if not (source / ('zshrc' if name == '.zshrc' else 'tmux.conf')).is_file(): continue
        try:
            descriptor = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
        except FileExistsError:
            upgrade_stub(target, data)
            continue
        with os.fdopen(descriptor, 'wb') as output: output.write(data)
