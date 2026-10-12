"""Publish explicit audio resume to the private current Android desktop session."""
import os
import re
import stat
import sys


def owned_regular(directory, name, limit=65):
    info = os.stat(name, dir_fd=directory, follow_symlinks=False)
    if (not stat.S_ISREG(info.st_mode) or stat.S_IMODE(info.st_mode) != 0o600
            or info.st_uid != os.geteuid() or info.st_size > limit):
        raise ValueError('Private bounded current-session audio file required')
    return info


def resume(directory, token):
    if not isinstance(token, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,64}', token):
        raise ValueError('Current audio session token required')
    expected = (token + '\n').encode('ascii')
    directory = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC)
    temporary = '.resume-' + os.urandom(8).hex() + '.new'
    try:
        info = os.fstat(directory)
        if not stat.S_ISDIR(info.st_mode) or stat.S_IMODE(info.st_mode) != 0o700 or info.st_uid != os.geteuid():
            raise ValueError('Private current-session audio directory required')
        before = owned_regular(directory, 'session')
        descriptor = os.open('session', os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC,
                             dir_fd=directory)
        with os.fdopen(descriptor, 'rb') as source:
            current = os.fstat(source.fileno())
            if (not stat.S_ISREG(current.st_mode) or stat.S_IMODE(current.st_mode) != 0o600
                    or current.st_uid != os.geteuid() or current.st_size > 65
                    or (current.st_dev, current.st_ino) != (before.st_dev, before.st_ino)
                    or source.read(66) != expected):
                raise ValueError('Current audio session differs')
        try:
            owned_regular(directory, 'resume-request')
        except FileNotFoundError:
            pass
        descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC,
                             0o600, dir_fd=directory)
        with os.fdopen(descriptor, 'wb') as output:
            os.fchmod(output.fileno(), 0o600)
            output.write(expected)
        os.rename(temporary, 'resume-request', src_dir_fd=directory, dst_dir_fd=directory)
        return True
    finally:
        try:
            os.unlink(temporary, dir_fd=directory)
        except FileNotFoundError:
            pass
        os.close(directory)


def main():
    directory = os.environ.get('LOOPY_AUDIO_DIR', '')
    if sys.argv[1:] != ['--resume'] or not re.fullmatch(r'/run/loopy/o[0-9a-f]{8}/audio', directory):
        raise ValueError('Explicit current-session audio resume required')
    resume(directory, os.environ.get('LOOPY_SESSION', ''))
    return 0


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (OSError, ValueError):
        sys.exit('Linux sound resume unavailable')
