from contextlib import contextmanager, nullcontext
import fcntl
import os
from pathlib import Path
import re
import secrets
import select
import struct
import subprocess
import sys
import time
from urllib.parse import urlsplit


def destination(args):
    if not args:
        return 'about:blank', 0
    if len(args) != 1 or len(args[0].encode()) > 4096 or re.search(r'[\x00-\x20\x7f\\]', args[0]):
        raise ValueError
    url = args[0]
    parsed = urlsplit(url)
    if not parsed.hostname or parsed.username is not None:
        raise ValueError
    port = parsed.port
    if parsed.scheme == 'https' and port in (None, 443):
        return 'https:'+url.split(':', 1)[1], 0
    if parsed.scheme == 'http' and re.fullmatch(r'(?:localhost|127\.0\.0\.1):[0-9]+', parsed.netloc):
        if port and 1024 <= port <= 65535 and port != 18972:
            return 'http:'+url.split(':', 1)[1], port
    raise ValueError


def settings(cookie, browser, port, url):
    def field(data):
        return struct.pack('>H', len(data)) + data
    if len(cookie) != 16:
        raise ValueError('Invalid X11 cookie')
    auth = b'\xff\xff' + field(b'') + field(b'0') + field(b'MIT-MAGIC-COOKIE-1') + field(cookie)
    request = f'{browser}\n{port}\n{url}\n'.encode()
    return auth.ljust(512, b'\0') + request.ljust(4608, b'\0')


PROFILE_BYTES = 512 * 1024 * 1024


@contextmanager
def profile(root, browser, scope, *, clear=False):
    if browser not in ('firefox', 'chromium') or scope not in ('web', 'local'):
        raise ValueError('잘못된 프로필입니다.')
    parent = Path(os.environ['XDG_RUNTIME_DIR']) if os.environ.get('OMAROID_CHECK') else Path(root).parent
    directory = parent/'profiles'
    directory.mkdir(mode=0o700, exist_ok=True)
    if directory.is_symlink():
        raise ValueError('프로필 디렉터리를 확인하세요.')
    disk = directory/f'{browser}-{scope}.img'
    with os.fdopen(os.open(disk.with_suffix('.lock'), os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), 'r+b') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            sys.exit('이 프로필을 사용하는 브라우저를 먼저 닫으세요.')
        pending = disk.with_suffix('.part')
        pending.unlink(missing_ok=True)
        if clear:
            disk.unlink(missing_ok=True)
            yield None
            return
        if disk.is_symlink():
            raise ValueError('프로필 디스크를 확인하세요.')
        if not disk.exists():
            try:
                with pending.open('xb') as stream:
                    os.posix_fallocate(stream.fileno(), 0, PROFILE_BYTES)
                subprocess.run(['/usr/bin/mke2fs', '-q', '-F', '-t', 'ext4', '-m', '0', '-E', 'nodiscard', pending], check=True)
                pending.rename(disk)
            finally:
                pending.unlink(missing_ok=True)
        if not disk.is_file() or disk.stat().st_size != PROFILE_BYTES:
            raise ValueError('프로필 디스크가 손상되어 열지 않았습니다.')
        os.set_inheritable(lock.fileno(), True)
        yield disk


def request(directory, url):
    token = secrets.token_hex(12).encode()
    message = token+b' '+url.encode()+b'\n'
    with os.fdopen(os.open(directory/'url.out', os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW), 'rb', buffering=0) as reply:
        with os.fdopen(os.open(directory/'url.in', os.O_WRONLY | os.O_NONBLOCK | os.O_NOFOLLOW), 'wb', buffering=0) as pipe:
            if len(message) > os.fpathconf(pipe.fileno(), 'PC_PIPE_BUF'):
                raise ValueError('재사용할 주소가 너무 깁니다.')
            if pipe.write(message) != len(message):
                raise OSError('브라우저 요청을 전달하지 못했습니다.')
        deadline = time.monotonic()+30
        data = b''
        while select.select([reply], [], [], max(0, deadline-time.monotonic()))[0]:
            chunk = reply.read(1024)
            if not chunk:
                break
            data += chunk
            while b'\n' in data:
                line, data = data.split(b'\n', 1)
                if line == token+b' OK':
                    return
                if line == token+b' BUSY':
                    raise OSError('브라우저 시작 중입니다. 첫 페이지가 열린 뒤 다시 시도하세요.')
                if line == token+b' ERROR':
                    raise OSError('브라우저가 새 탭 요청을 거부했습니다.')
            if len(data) > 1024 or time.monotonic() >= deadline:
                break
    raise OSError('브라우저가 새 탭 요청을 확인하지 않았습니다.')


def session(root, browser, args, port, url, persist):
    runtime = Path(os.environ['XDG_RUNTIME_DIR'])
    name = f'{Path(root).name}-{browser}-{port}-{int(persist)}'
    with (runtime/name).open('a+') as owner:
        try:
            fcntl.flock(owner, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            owner.seek(0)
            work = owner.read()
            if not re.fullmatch(r'x11\.[A-Za-z0-9]{8}', work):
                sys.exit('브라우저 시작 중입니다. 첫 페이지가 열린 뒤 다시 시도하세요.')
            directory = runtime/work
            with (directory/'send.lock').open('a') as sender:
                try:
                    fcntl.flock(sender, fcntl.LOCK_EX | fcntl.LOCK_NB)
                except BlockingIOError:
                    sys.exit('다른 탭을 여는 중입니다. 잠시 후 다시 시도하세요.')
                request(directory, url)
                print(f'{browser}: 실행 중인 VM에 새 탭을 요청했습니다.')
                return
        owner.truncate(0)
        os.set_inheritable(owner.fileno(), True)
        script = Path(__file__)
        x11 = script.with_name('x11.sh')
        os.execv(x11, [str(x11), '/usr/bin/python3', '-IB', script, '--owner', runtime/name, root, browser, *args])


def main(root, browser, *args, reuse=False, owner=None):
    if browser not in ('firefox', 'chromium'):
        sys.exit('잘못된 브라우저입니다.')
    if not reuse and len(args) == 2 and args[0] == '--clear-profile' and args[1] in ('local', 'web'):
        with profile(root, browser, args[1], clear=True):
            print(f'{browser}: {args[1]} 프로필 삭제 완료')
        return
    persist = args[:1] == ('--persist',)
    try:
        url, port = destination(args[1:] if persist else args)
    except ValueError:
        sys.exit(f'사용법: {browser} [--reuse] [--persist] [https://주소 또는 http://127.0.0.1:포트/경로]')
    if reuse:
        return session(root, browser, args, port, url, persist)
    scope = 'local' if port else 'web'
    with profile(root, browser, scope) if persist else nullcontext() as disk:
        launch(root, browser, url, port, disk, owner)


def launch(root, browser, url, port, disk, owner):
    display = os.environ['DISPLAY']
    if not re.fullmatch(r':[0-9]+', display):
        sys.exit('잘못된 브라우저 또는 화면입니다.')
    record = subprocess.check_output(['xauth', 'list', display], text=True).split()
    config = Path(os.environ['XAUTHORITY']).with_name('browser.cfg')
    with config.open('xb') as stream:
        stream.write(settings(bytes.fromhex(record[-1]), browser, port, url))
    net = 'user,id=net,ipv6=off,restrict=on,guestfwd=tcp:10.0.2.42:6000-cmd:/usr/bin/socat - UNIX-CONNECT:/tmp/.X11-unix/X'+display[1:]
    if port:
        net += f',guestfwd=tcp:10.0.2.43:{port}-cmd:/usr/bin/socat - TCP4:127.0.0.1:{port}'
    else:
        net += ',guestfwd=tcp:10.0.2.43:8443-cmd:/usr/bin/python3 -IB /run/ao/browser-connect.py'
    os.chdir(root)
    drives = []
    serial = 'stdio'
    if disk:
        log = config.with_name('profile.log')
        log.touch(exist_ok=False)
        serial = f'file:{log}'
        drives = ['-drive', f'if=virtio,format=raw,file={disk}']
        print(f'{browser}: {disk.stem} 프로필 사용 중 · 브라우저 메뉴에서 종료하세요.', flush=True)
    else:
        print(f'{browser}: 일회용 세션 · 로그인과 설정을 유지하려면 --persist를 사용하세요.', flush=True)
    if owner:
        for name in ('url.in', 'url.out'):
            os.mkfifo(config.with_name(name), 0o600)
        drives += ['-chardev', f'pipe,id=urls,path={config.with_name("url")}', '-device', 'virtio-serial-pci',
                   '-device', 'virtserialport,chardev=urls,name=omaroid.urls']
        owner.write_text(config.parent.name)
    threads, cores = ('single', '1') if browser == 'firefox' else ('multi', '2')
    os.execv('usr/bin/qemu-system-aarch64', [
        'qemu-system-aarch64', '-machine', 'virt,gic-version=3', '-cpu', 'cortex-a76', '-accel', 'tcg,thread='+threads,
        '-smp', cores, '-m', '2048', '-nodefaults', '-monitor', 'none', '-display', 'none', '-no-reboot',
        '-serial', serial, '-kernel', 'boot/Image', '-drive', 'if=virtio,format=raw,file=browser.img,readonly=on',
        '-drive', f'if=virtio,format=raw,file={config},readonly=on',
        *drives, '-append', 'console=ttyAMA0 panic=1 loglevel=3 root=/dev/vda ro init=/init'+(' persist=1' if disk else '')+(' reuse=1' if owner else ''),
        '-netdev', net, '-device', 'virtio-net-pci,netdev=net,romfile=',
    ])


if __name__ == '__main__':
    try:
        if sys.argv[1] == '--session':
            main(*sys.argv[2:], reuse=True)
        elif sys.argv[1] == '--owner':
            main(*sys.argv[3:], owner=Path(sys.argv[2]))
        else:
            main(*sys.argv[1:])
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
