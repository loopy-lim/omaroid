"""Single-page, single-file MediaCodec player. Run from Termux, not proot."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import threading
import time

ROOT = Path(__file__).resolve().parent


def decoder(path, start):
    env = dict(os.environ, CLASSPATH=str(ROOT / 'player08.jar'))
    for key in ('LD_PRELOAD', 'LD_LIBRARY_PATH'):
        env.pop(key, None)
    return subprocess.Popen(['/system/bin/app_process', '/system/bin', 'Player08', str(path), str(start)],
                            env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE)


class Player(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(10)

    def respond(self, payload=None, html=False):
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8' if html else 'application/octet-stream')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.send_header('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'")
        if payload is not None:
            self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        if payload is not None:
            self.wfile.write(payload)

    def do_GET(self):
        server = self.server
        if self.headers.get('Host') != server.authority or not self.path.startswith(server.prefix):
            return self.send_error(404)
        action = self.path[len(server.prefix):]
        if not action:
            with server.lock:
                if server.opened:
                    return self.send_error(410)
                server.opened = True
            page = (ROOT / 'player08.html').read_bytes()
            return self.respond(page.replace(b'__SESSION__', server.key.encode()).replace(b'__TRIAL__', str(server.trial).lower().encode()), True)
        if self.headers.get('Sec-Fetch-Site') != 'same-origin' or self.headers.get('X-Player08') != server.key:
            return self.send_error(403)
        request = re.fullmatch(r'frames/([0-9]{1,8})/([0-9]{1,12})', action)
        if request:
            serial, start = map(int, request.groups())
            with server.lock:
                if server.done.is_set() or serial <= server.serial or (server.trial and (start or serial != 1)):
                    return self.send_error(409)
                server.serial = serial
                server.result = None
                if server.proc is not None:
                    server.proc.kill()
                server.proc = proc = decoder(server.path, start)
            try:
                with proc:
                    try:
                        self.stream(proc, serial)
                    finally:
                        if proc.poll() is None:
                            proc.kill()
            except (ConnectionError, TimeoutError):
                pass
            return
        ack = re.fullmatch(r'done/([0-9]{1,8})/([0-9]{1,9})', action)
        if ack:
            serial, displayed = map(int, ack.groups())
            with server.lock:
                if serial != server.serial or not server.result or displayed != server.result[3]:
                    return self.send_error(409)
                name, w, h, count, decoded = server.result
                server.result = None
                self.respond(b'OK')
                print(f'PLAYER08 PASS hardware=true decoder={name} size={w}x{h} decoded={decoded} displayed={displayed}', flush=True)
                if server.trial:
                    server.done.set()
            return
        self.send_error(404)

    def stream(self, proc, serial):
        header = proc.stdout.readline(256)
        match = re.fullmatch(rb'([a-zA-Z0-9._-]+) ([0-9]+) ([0-9]+) ([0-9]+)\n', header)
        if not match:
            return self.send_error(502)
        name = match[1].decode()
        w, h = map(int, match.groups()[1:3])
        if not 0 < w * h <= 1920 * 1080 or (w | h) % 2:
            return self.send_error(502)
        self.connection.settimeout(None)
        self.respond()
        self.wfile.write(header)
        pixels = bytearray(w * h * 3 // 2)
        count = 0
        while True:
            stamp = proc.stdout.read(8)
            if len(stamp) != 8:
                return
            pts = int.from_bytes(stamp, 'big', signed=True)
            if pts < 0:
                decoded = -pts
                break
            if proc.stdout.readinto(pixels) != len(pixels):
                return
            self.wfile.write(stamp)
            self.wfile.write(pixels)
            count += 1
        if proc.wait(timeout=5) or decoded < count or not count:
            return
        server = self.server
        if server.trial and (w, h, count, decoded) != (1280, 720, 60, 60):
            return
        with server.lock:
            if serial != server.serial:
                return
            server.result = (name, w, h, count, decoded)
        self.wfile.write(b'\xff' * 8)


def serve(path, trial, timeout):
    with ThreadingHTTPServer(('127.0.0.1', 0), Player) as server:
        server.timeout = 0.25
        server.path, server.trial = path, trial
        server.authority = f'127.0.0.1:{server.server_port}'
        server.prefix = '/' + secrets.token_hex(24) + '/'
        server.key = secrets.token_hex(24)
        server.lock = threading.Lock()
        server.done = threading.Event()
        server.serial = 0
        server.proc = server.result = None
        server.opened = False
        deadline = time.monotonic() + timeout
        print('http://' + server.authority + server.prefix, flush=True)
        try:
            while not server.done.is_set() and time.monotonic() < deadline:
                server.handle_request()
            if trial and not server.done.is_set():
                raise SystemExit('PLAYER08 timeout waiting for browser acknowledgement')
        finally:
            with server.lock:
                server.done.set()
                if server.proc is not None:
                    server.proc.kill()
                    server.proc.wait()


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('file', nargs='?', type=Path)
    parser.add_argument('--trial', action='store_true')
    parser.add_argument('--timeout', type=int)
    args = parser.parse_args()
    if args.trial == bool(args.file):
        parser.error('choose --trial or a trusted local AVC MP4')
    path = ROOT / 'trial08.mp4' if args.trial else args.file.resolve()
    if not path.is_file() or path.suffix.lower() != '.mp4':
        parser.error('expected a regular local .mp4 file')
    if args.timeout is not None and not 1 <= args.timeout <= 86400:
        parser.error('timeout must be 1..86400 seconds')
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    serve(path, args.trial, args.timeout or (90 if args.trial else 7200))
