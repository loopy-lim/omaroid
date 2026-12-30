import http.server
import os
import secrets
import signal
import subprocess
import sys
import time


browser = sys.argv[1]
reuse = sys.argv[2:] == ['reuse']
marker = secrets.token_hex(12)
page = f'''<!doctype html><meta charset=utf-8><h1>Omaroid</h1><script>
const name = navigator.userAgent.includes('Firefox/') ? 'firefox' : 'chromium';
document.title = document.querySelector('h1').textContent = name + (6 * 7);
let clicked = false;
document.addEventListener('click', event => {{ clicked = event.isTrusted; }});
document.addEventListener('keydown', event => {{
    if (clicked && event.isTrusted && event.key === 'k') {{
        document.body.style.background = '#ed7733';
        fetch(location.pathname + '/' + document.title);
    }}
}});
if (location.pathname.endsWith('/first')) localStorage.marker = '{marker}';
if (!{str(reuse).lower()} || (localStorage.marker === '{marker}' && matchMedia('(prefers-reduced-motion: reduce)').matches))
    document.body.style.background = '#00aa77';
</script>'''.encode()


class Page(http.server.BaseHTTPRequestHandler):
    timeout = 3

    def do_GET(self):
        if self.path == self.server.path:
            if self.server.requested is None:
                self.server.requested = time.monotonic()
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(page)))
            self.end_headers()
            self.wfile.write(page)
        elif self.path == self.server.path+'/'+browser+'42':
            self.send_response(204)
            self.end_headers()
            self.server.complete = time.monotonic()
        else:
            self.send_error(404)


with http.server.ThreadingHTTPServer(('127.0.0.1', 0), Page) as server:
    server.timeout = .25
    process = sender = None
    results = []
    deadline = time.monotonic()+255
    try:
        for step in (['first', 'again'] if reuse else ['first']):
            server.complete = server.requested = None
            server.path = '/'+secrets.token_hex(12)+'/'+step
            url = f'http://127.0.0.1:{server.server_port}{server.path}'
            command = [browser, '--reuse', url] if reuse else [browser, url]
            started = time.monotonic()
            if step == 'first':
                process = subprocess.Popen(command, start_new_session=True)
            else:
                sender = subprocess.Popen(command, start_new_session=True)
            while not server.complete:
                if process.poll() is not None or time.monotonic() > deadline or sender and sender.poll() not in (None, 0):
                    raise RuntimeError(browser+' did not confirm click and keyboard input: '+step)
                server.handle_request()
            if server.requested is None:
                raise RuntimeError(browser+' did not load the test page')
            if sender and sender.wait(timeout=32) != 0:
                raise RuntimeError(browser+' did not reuse the VM')
            results.append((round(1000*(server.requested-started)), round(1000*(server.complete-started))))
            if reuse and step == 'first':
                time.sleep(3)
        try:
            status = process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            process.terminate()
            if process.wait(timeout=10) != 143:
                raise RuntimeError(browser+' did not stop cleanly')
        else:
            raise RuntimeError(f'{browser} exited early: {status}')
    finally:
        for child in (sender, process):
            if child and child.poll() is None:
                os.killpg(child.pid, signal.SIGKILL)
                child.wait(timeout=10)
    for label, (request, input_ms) in zip(('LINUX_BROWSER_OK', 'REUSE_OK'), results):
        print(label, browser, 'requestMs', request, 'inputMs', input_ms, flush=True)
