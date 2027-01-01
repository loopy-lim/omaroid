"""One fixed local clip; no file, URL or decoder options accepted from the browser."""
from http.server import BaseHTTPRequestHandler, HTTPServer
import os
from pathlib import Path
import secrets
import subprocess
import time


ROOT = Path(__file__).resolve().parent
PAGE = b'''<!doctype html><meta charset=utf-8><title>Video02 - ready</title>
<style>*{margin:0} canvas{display:block;width:100vw;height:100vh}</style>
<canvas width=320 height=192></canvas><script>
async function play() {
  const request = {headers:{'X-Video02':'1'},cache:'no-store'};
  const response = await fetch('frames', request);
  if (!response.ok) throw Error('decode');
  const bytes = new Uint8ClampedArray(await response.arrayBuffer());
  const ctx = document.querySelector('canvas').getContext('2d', {willReadFrequently:true});
  const stride = 320*192*4;
  if (bytes.length !== 50*stride) throw Error('truncated clip');
  for (let n=0; n<50; n++) {
    await new Promise(requestAnimationFrame);
    ctx.putImageData(new ImageData(bytes.subarray(n*stride,(n+1)*stride),320,192),0,0);
    for (let x=0; x<4; x++) {
      const pixel = ctx.getImageData(40+80*x,96,1,1).data;
      const channel = (Math.floor(n/Math.pow(3,x))+x)%3;
      if (pixel[channel]<207 || pixel[(channel+1)%3]>48 || pixel[(channel+2)%3]>48) throw Error('pixel');
    }
    await new Promise(resolve=>setTimeout(resolve,n===0?500:40));
  }
  document.title='Video02 - 50 verified';
  await fetch('done', request);
}
play().catch(()=>document.title='Video02 - failed');
</script>'''


class Clip(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(3)

    def do_GET(self):
        lab = self.server
        if self.headers.get('Host') != lab.authority or not self.path.startswith(lab.prefix):
            self.send_error(404)
            return
        action = self.path[len(lab.prefix):]
        if action and (self.headers.get('X-Video02') != '1' or self.headers.get('Sec-Fetch-Site') != 'same-origin'):
            self.send_error(403)
            return
        if action == '':
            payload = PAGE
        elif action == 'frames' and not lab.decoded:
            env = dict(os.environ, CLASSPATH=str(ROOT / 'video02.jar'))
            for name in ('LD_PRELOAD', 'LD_LIBRARY_PATH'):
                env.pop(name, None)
            cmd = ['/system/bin/app_process', '/system/bin', 'Video02', str(ROOT / 'libvideo02.so'), str(ROOT / 'video02.mp4'), '--rgba']
            result = subprocess.run(cmd, env=env, timeout=15, capture_output=True, check=True)
            if len(result.stdout) != 320 * 192 * 4 * 50 or b'VIDEO02 PASS frames=50 samples=600 EOS=true' not in result.stderr:
                raise RuntimeError('invalid MediaCodec output')
            print(result.stderr.decode(), flush=True)
            lab.decoded = True
            payload = result.stdout
        elif action == 'done' and lab.decoded:
            lab.done = True
            payload = b'OK'
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Type', 'text/html' if not action else 'application/octet-stream')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.send_header('Content-Security-Policy', "default-src 'none'; frame-ancestors 'none'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'")
        self.send_header('Content-Length', str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


if __name__ == '__main__':
    with HTTPServer(('127.0.0.1', 0), Clip) as server:
        server.timeout = 1
        server.prefix = '/' + secrets.token_hex(24) + '/'
        server.authority = f'127.0.0.1:{server.server_port}'
        server.decoded = server.done = False
        print('http://' + server.authority + server.prefix, flush=True)
        deadline = time.monotonic() + 40
        while not server.done and time.monotonic() < deadline:
            server.handle_request()
        if not server.done:
            raise SystemExit('no browser acknowledgement')
        print('BROWSER02 PASS canvas=50 samples=200')
