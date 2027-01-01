"""Test the stream and Chromium canvas using FFmpeg, never app_process or a hardware claim."""
import http.client
import importlib.util
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import urllib.parse

OUT = Path(__file__).resolve().parents[3] / 'build/player08'
DIST = OUT / 'dist'


def emit(start):
    output = sys.stdout.buffer
    output.write(b'host.ffmpeg 1280 720 2400000\n')
    cmd = ['ffmpeg', '-nostdin', '-loglevel', 'error', '-i', str(DIST / 'trial08.mp4'),
           '-pix_fmt', 'yuv420p', '-f', 'rawvideo', '-']
    with subprocess.Popen(cmd, stdout=subprocess.PIPE) as child:
        for n in range(60):
            frame = child.stdout.read(1280 * 720 * 3 // 2)
            assert len(frame) == 1280 * 720 * 3 // 2
            if n * 40000 >= start:
                output.write(struct.pack('>q', n * 40000))
                output.write(frame)
        assert child.wait() == 0
        output.write(struct.pack('>q', -60))


def serve():
    spec = importlib.util.spec_from_file_location('player08', DIST / 'player08.py')
    player = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(player)
    player.decoder = lambda path, start: subprocess.Popen(
        [sys.executable, '-B', __file__, str(start)], stdout=subprocess.PIPE)
    player.serve(DIST / 'trial08.mp4', True, 20)


def check():
    with tempfile.TemporaryDirectory(dir=OUT / 'tmp') as tmp:
        env = dict(os.environ, HOME=tmp, TMPDIR=tmp, XDG_CONFIG_HOME=tmp, XDG_CACHE_HOME=tmp)
        cmd = [sys.executable, '-B', __file__, 'serve']
        with subprocess.Popen(cmd, stdout=subprocess.PIPE, text=True, env=env) as server:
            try:
                url = server.stdout.readline().strip()
                parsed = urllib.parse.urlsplit(url)
                assert parsed.hostname == '127.0.0.1'
                for action, headers, code in [('frames/1/0', {}, 403), ('', {'Host':'example.org'}, 404)]:
                    client = http.client.HTTPConnection(parsed.netloc, timeout=3)
                    client.request('GET', parsed.path + action, headers=headers)
                    assert client.getresponse().status == code
                    client.close()
                cmd = ['chromium', '--headless', '--disable-gpu', '--no-first-run', '--disable-background-networking',
                       '--disable-dev-shm-usage', '--user-data-dir=' + tmp + '/profile', url]
                with subprocess.Popen(cmd, env=env, stderr=(OUT / 'chromium.log').open('wb')) as browser:
                    try:
                        result, _ = server.communicate(timeout=25)
                        assert server.returncode == 0 and 'decoder=host.ffmpeg size=1280x720 decoded=60 displayed=60' in result, result
                    finally:
                        browser.terminate()
                        browser.wait(timeout=10)
            finally:
                if server.poll() is None:
                    server.kill()
    print('Host PASS: FFmpeg → I420 stream → Chromium 60 canvas draws + motion check, invalid Host/key denied. No Android decoder tested.')


if __name__ == '__main__':
    if len(sys.argv) == 1:
        check()
    elif sys.argv[1] == 'serve':
        serve()
    else:
        emit(int(sys.argv[1]))
