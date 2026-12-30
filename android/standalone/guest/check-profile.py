import http.server
import os
import secrets
import signal
import subprocess
import sys
import time


browser = sys.argv[1]
value = secrets.token_hex(16)
store = f'''
document.cookie = 'probe={value}; Path=/; Max-Age=3600; SameSite=Strict';
localStorage.setItem('probe', '{value}');
'''


class Page(http.server.BaseHTTPRequestHandler):
    timeout = 5

    def do_GET(self):
        if self.path == '/'+self.server.step:
            js = store if self.server.step == 'save' else ''
            color = '#00aa77' if js else '#ed7733'
            body = f'''<!doctype html><body><h1>Omaroid</h1><script>
{js}
fetch('/{self.server.step}/' + localStorage.getItem('probe')).then(response => {{
    if (response.ok) document.body.style.background = '{color}';
}});
</script>'''.encode()
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif self.path == f'/{self.server.step}/{value}' and self.headers.get('Cookie') == 'probe='+value:
            self.send_response(204)
            self.end_headers()
            self.server.confirmed = True
        else:
            self.send_error(404)


with http.server.ThreadingHTTPServer(('127.0.0.1', 0), Page) as server:
    server.timeout = .25
    for step in ('save', 'restore'):
        server.step = step
        server.confirmed = False
        url = f'http://127.0.0.1:{server.server_port}/{step}'
        start = time.monotonic()
        process = subprocess.Popen([browser, '--persist', url], start_new_session=True)
        try:
            while not server.confirmed:
                if process.poll() is not None or time.monotonic()-start > 300:
                    raise RuntimeError(browser+' failed to '+step)
                server.handle_request()
            if process.wait(timeout=85) != 0:
                raise RuntimeError(browser+' did not exit normally')
            print('PROFILE_OK', browser, step, flush=True)
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait(timeout=5)
