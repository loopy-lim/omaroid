import http.server
import os
import secrets
import signal
import subprocess
import sys
import time


browser = sys.argv[1]
key = secrets.token_hex(12)
page = f'''<!doctype html><meta charset=utf-8><h1>Omaroid</h1><script>
const name = navigator.userAgent.includes('Firefox/') ? 'firefox' : 'chromium';
document.title = document.querySelector('h1').textContent = name + (6 * 7);
let clicked = false;
document.addEventListener('click', event => {{ clicked = event.isTrusted; }});
document.addEventListener('keydown', event => {{
    if (clicked && event.isTrusted && event.key === 'k') {{
        document.body.style.background = '#ed7733';
        fetch('/{key}/' + document.title);
    }}
}});
document.body.style.background = '#00aa77';
</script>'''.encode()


class Page(http.server.BaseHTTPRequestHandler):
    timeout = 3

    def do_GET(self):
        if self.path == '/'+key:
            if self.server.requested is None:
                self.server.requested = time.monotonic()
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(page)))
            self.end_headers()
            self.wfile.write(page)
        elif self.path == '/'+key+'/'+browser+'42':
            self.send_response(204)
            self.end_headers()
            self.server.complete = time.monotonic()
        else:
            self.send_error(404)


with http.server.ThreadingHTTPServer(('127.0.0.1', 0), Page) as server:
    server.timeout = 1
    server.complete = server.requested = None
    url = f'http://127.0.0.1:{server.server_port}/{key}'
    started = time.monotonic()
    process = subprocess.Popen([browser, url], start_new_session=True)
    try:
        deadline = time.monotonic()+255
        while not server.complete:
            if process.poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(browser+' did not confirm click and keyboard input')
            server.handle_request()
        try:
            status = process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            process.terminate()
            if process.wait(timeout=10) != 143:
                raise RuntimeError(browser+' did not stop cleanly')
        else:
            raise RuntimeError(f'{browser} exited early: {status}')
    finally:
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait(timeout=10)
    if server.requested is None:
        raise RuntimeError(browser+' did not load the test page')
    print('LINUX_BROWSER_OK', browser, 'requestMs', round(1000*(server.requested-started)),
          'inputMs', round(1000*(server.complete-started)), flush=True)
