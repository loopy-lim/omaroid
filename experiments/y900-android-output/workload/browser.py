import json
import os
from pathlib import Path
import select
import subprocess
import time


URL = 'file:///run/ao/work.html'
RT = Path(os.environ['XDG_RUNTIME_DIR'])
channel, sender = os.pipe()
reader, reply = os.pipe()
packet = bytearray()
serial = 0
decoders = {}


def call(method, params=None, session=None):
    global serial
    serial += 1
    message = dict(id=serial, method=method, params=params or {})
    if session:
        message['sessionId'] = session
    payload = json.dumps(message).encode() + b'\0'
    if os.write(sender, payload) != len(payload):
        raise RuntimeError('short command')
    deadline = time.monotonic() + 9
    while True:
        while 0 not in packet:
            if not select.select([reader], [], [], max(0, deadline-time.monotonic()))[0]:
                raise TimeoutError(method)
            chunk = os.read(reader, 65536)
            if not chunk or len(packet) > 2000000:
                raise RuntimeError('browser pipe closed or oversized')
            packet.extend(chunk)
        stop = packet.index(0)
        event = json.loads(packet[:stop])
        del packet[:stop+1]
        if event.get('method') == 'Media.playerPropertiesChanged':
            for prop in event['params']['properties']:
                if prop['name'] in ('kVideoDecoderName', 'kIsPlatformVideoDecoder'):
                    decoders.setdefault(prop['name'], []).append(prop['value'])
        if event.get('id') == serial:
            if 'error' in event:
                raise RuntimeError(event['error'])
            return event['result']


def probe(launch):
    for _ in range(100):
        pages = call('Target.getTargets')['targetInfos']
        page = next((p for p in pages if p['url'] == URL and p['type'] == 'page' and p['title'] == 'Loaded'), None)
        if page:
            break
        time.sleep(.05)
    else:
        raise RuntimeError('local page not loaded')
    session = call('Target.attachToTarget', {'targetId':page['targetId'], 'flatten':True})['sessionId']
    call('Media.enable', session=session)
    call('Runtime.evaluate', {'expression':'void start()'}, session)
    for _ in range(220):
        if call('Runtime.evaluate', {'expression':'document.title'}, session)['result']['value'] == 'Interactive':
            break
        time.sleep(.075)
    else:
        raise RuntimeError('media timeout')
    gpu = call('SystemInfo.getInfo')['gpu']
    processes = call('SystemInfo.getProcessInfo')['processInfo']
    pids = [int(p['id']) for p in processes if p['type']=='GPU']
    descriptors = []
    for pid in pids:
        for fd in Path(f'/proc/{pid}/fd').glob('*'):
            try:
                descriptors.append(os.readlink(fd))
            except OSError:
                pass
    state = dict(launch=launch, version=call('Browser.getVersion')['product'], gpu=gpu['featureStatus'],
                 gpuExits=(RT/'chrome.log').read_bytes().count(b'GPU process exited unexpectedly'),
                 renderer=gpu.get('auxAttributes',{}).get('glRenderer'), media=decoders,
                 gpuProcesses=len(pids), kgsl=descriptors.count('/dev/kgsl-3d0'))
    (RT/'ready').touch()
    for _ in range(180):
        if (RT/'finished').is_file():
            break
        time.sleep(.08)
    state.update(call('Runtime.evaluate', {'expression':'({...info,step})','returnByValue':True}, session)['result']['value'])
    clients = json.loads(subprocess.check_output(['hyprctl','-j','clients']))
    client, = [c for c in clients if c['mapped'] and not c['xwayland'] and 'chrom' in c['class'].lower()]
    state['size'] = client['size']
    state['gpuExits'] = (RT/'chrome.log').read_bytes().count(b'GPU process exited unexpectedly')
    state['finalRenderer'] = call('SystemInfo.getInfo')['gpu'].get('auxAttributes',{}).get('glRenderer')
    state['browserCpu'] = [dict(type=p['type'], seconds=p['cpuTime']) for p in call('SystemInfo.getProcessInfo')['processInfo']]
    (RT/'browser.json').write_text(json.dumps(state))
    if state.get('events') != [30]*3 or not state.get('textOK') or state.get('scrollY',0) <= 0:
        raise RuntimeError('incomplete browser input')
    call('Browser.close')


args = ['chromium','--ozone-platform=wayland','--ozone-platform-hint=wayland','--user-data-dir='+str(RT/'profile'),
        '--no-first-run','--disable-dev-shm-usage','--disable-background-networking','--disable-extensions',
        '--disable-sync','--disable-component-update','--disable-default-apps','--disable-translate',
        '--host-resolver-rules=MAP * ~NOTFOUND','--remote-debugging-pipe','--app='+URL]
mode = os.environ['OMAROID_LAB']
if mode in ('vulkan','offscreen','vulkan-busy'):
    args.extend(['--use-gl=angle','--use-angle=vulkan','--enable-features=Vulkan,VulkanFromANGLE,DefaultANGLEVulkan'])
    if mode == 'offscreen':
        args.append('--disable-vulkan-surface')
with (RT/'chrome.log').open('wb') as log:
    stamp = time.monotonic_ns()
    with subprocess.Popen(['/bin/bash','-c',f'exec 3<&{channel} 4>&{reply}; exec "$@"','browser',*args],
                          pass_fds=(channel,reply), stdout=log, stderr=log) as browser:
        os.close(channel)
        os.close(reply)
        try:
            probe(stamp)
            if browser.wait(timeout=5):
                raise RuntimeError('browser exit')
        except Exception as error:
            (RT/'error').write_text(str(error)[:160])
            if browser.poll() is None:
                browser.terminate()
            raise
