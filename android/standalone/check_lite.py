import argparse
import base64
import contextlib
import io
import json
from pathlib import Path
import re
import statistics
import subprocess
import sys
import tempfile
import zipfile

from check import digest, require

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'experiments/y900-android-output'))
import motion

ORDER = ['activity', 'motion', 'input', 'build', 'game', 'fresh']


def verify_channel(folder, public, *, tag=None):
    signature, body = (folder/'channel.txt').read_bytes().split(b'\n', 1)
    with tempfile.TemporaryDirectory() as tmp:
        key, sig = Path(tmp)/'key.der', Path(tmp)/'signature'
        key.write_bytes(public)
        sig.write_bytes(base64.b64decode(signature, validate=True))
        subprocess.run(['openssl', 'dgst', '-sha256', '-keyform', 'DER', '-verify', key,
                        '-signature', sig], input=body, check=True, capture_output=True)
    magic, version, *rows = body.decode('ascii').split('\n')
    expected='omaroid-linux-arm64-v1' if tag is None else 'omaroid-linux-arm64-v2 '+tag
    require(magic==expected and re.fullmatch('[1-9][0-9]{0,8}', version), 'format')
    require(len(rows)==4 and not rows[-1], 'catalog length')
    sizes = {}
    files = {'channel.txt'}
    for name, row in zip(('arch', 'surface', 'tools'), rows):
        require(re.fullmatch(name+r' [a-f0-9]{64} [1-9]\d{0,5} [1-9]\d{0,9} [1-9]\d{0,9}', row), name)
        sha, _, _, size = row.split()[1:]
        layer = folder/(sha+'.gz')
        files.add(layer.name)
        require(not layer.is_symlink() and layer.stat().st_size==int(size)<=2000000000, name+' size')
        with layer.open('rb') as stream:
            require(digest(stream)==sha, name+' sha')
        sizes[name] = int(size)
    require({f.name for f in folder.iterdir()}==files, 'unexpected distribution file')
    return int(version), sizes


def measure(row):
    task, values, proof = row['task'], row['values'], '\n'.join(row['proof'])
    require(row['residual']=='' and row['instrumentation']==-1 and values['passed']==task
            and values['package']=='org.omaroid.desktop.lite' and values['uid']=='10351', task+' exit')
    require('Thermal Status: 0' in row['pre'] and int(re.search(r'MemAvailable:\s+(\d+)', row['pre'])[1])>800000, 'preflight')
    if task=='fresh':
        start, end = int(values['channel0']), int(values['desktop100'])
        total = int(values['installNs'])
        transfer = sum(int(values['download-'+k+'100'])-int(values['download-'+k+'0']) for k in ('arch','surface'))
        require(0<transfer<end-start<=total and 'download-tools0' not in values, task)
        return {'installSec':total/1e9, 'transferSec':transfer/1e9}
    if task=='activity':
        require(values['launcher']=='ready' and values['persistentTheme']=='true' and values['windowFocus']=='false' and int(values['readyNs'])>0, task)
        return {'readySec':int(values['readyNs'])/1e9}
    require('ARCH aarch64 1000' in proof and 'OMAROID_SHELL_OK' in proof and values['exit']=='0', task+' shell')
    if task=='game':
        game = re.search(r'GAME path=wsi size=1200x800 frames=([1-9]\d*) elapsed_ns=(\d+) verified=(\d+) changes=(\d+) score=[1-9]\d*', proof)
        require('GAME device=Adreno (TM) 830' in proof and game and game[1]==game[3]
                and int(game[2])>=6000000000 and int(game[4])>=4, task)
        return {'verifiedPerSec':int(game[3])*1e9/int(game[2])}
    if task=='build':
        require('frame-stats: 4 fixtures passed' in proof and 'DEVKIT08_OK' in proof, task)
        return {'buildSec':int(re.search(r'BUILD_NS ([1-9]\d*)', proof)[1])/1e9}
    require(task in ('motion','input'), 'unexpected task')
    out = io.StringIO()
    with contextlib.redirect_stdout(out):
        motion.summarize(values['sent'].replace('|','\n'), values['received'].replace('|','\n'), task)
    data = json.loads(re.search(r'^RESULT (.*)$', out.getvalue(), re.M)[1])
    require(data['size']==[1158,732] and data['frames']==361 and int(values['appCpuMs'])>0, task)
    if task=='input':
        return {'keyMs':data['keyMedianMs'], 'keyP95Ms':data['keyP95Ms']}
    observed = (data['frames']-1)/data['observedHz']
    return {'hz':data['observedHz'], 'commitMs':data['medianMs'], 'commitP95Ms':data['p95Ms'],
            'hyprCpu':data['corePercent'][0], 'appCpu':int(values['appCpuMs'])/(10*observed),
            'observerCpu':data['observerCorePercent']*data['seconds']/observed, 'generatorCpu':data['generatorCorePercent']}


def summarize(samples):
    require(len(samples)==30, 'five rounds')
    metrics = {}
    seen = set()
    for i, row in enumerate(samples):
        order = ORDER if (i//6)%2==0 else ORDER[::-1]
        require(row['round']==1+i//6 and row['task']==order[i%6], 'order')
        if row['task'] in ('motion','input'):
            seq = row['values']['sent']
            require(seq not in seen, 'repeated trial')
            seen.add(seq)
        for name, value in measure(row).items():
            metrics.setdefault(name, []).append(value)
    return {k:[min(v), statistics.median(v), max(v)] for k,v in metrics.items()}


def verify_http(row, expected):
    require([(x['name'], x['mode']) for x in row['http']]==expected, row['task']+' requests')
    require(all(x['start']==0 and x['sent']==x['size']>0 for x in row['http']), 'server bytes')


def verify_checks(checks, version, surface):
    tasks = 'reject rollback corrupt repair fallback activity refresh shape activity probe ime reconnect audio session web'.split()
    require([row['task'] for row in checks]==tasks, 'coverage')
    for row in checks:
        task, v = row['task'], row['values']
        proof = '\n'.join(row['proof'])
        require(v['uid']=='10351' and v['package']=='org.omaroid.desktop.lite' and v['passed']==task
                and row['instrumentation']==-1 and not row['residual'], task+' status')
        if task in ('reject','rollback','corrupt'):
            require(v['rejected']=='true', task)
        if task=='repair':
            require(v['repaired']=='true', task)
        if task=='fallback':
            require(int(v['retained'])<version and 'SignatureException: Layer digest' in proof, task)
        if task=='refresh':
            require(v['version']==str(version) and v['tools']=='true' and v['launcher']=='ready', task)
        if task=='shape':
            require(v['lines']=='1' and v['newline']=='false', task)
        if task=='activity':
            measure(row)
        if task in ('probe','ime','reconnect','audio','session'):
            require(v['exit']=='0' and int(v['frames'])>0, task+' frames')
            if task=='session':
                require(v['stage']=='1' and 'ready 100' in proof, task)
            else:
                require('OMAROID_SHELL_OK' in proof, task+' shell')
            if task in ('probe','reconnect'):
                require(v['stage']=='2' and 'frame.done=123 callback-only=120' in proof, task)
            if task=='ime':
                require(v['stage']=='1' and 'PASS ime-check preedit=1 commit=1' in proof, task)
            if task=='audio':
                bursts = re.findall(r'PCM burst=(\d+) nonzero=(\d+) playbackHead=(\d+)', proof)
                require('AUDIO_OK' in proof and proof.count('SUSPENDED')==2 and [r[0] for r in bursts]==['1','2']
                        and all(int(n)>=4096 and int(head)>=8192 for _,n,head in bursts), task)
        if task=='web':
            require(v['provider'], task)
        channel = [('channel.txt','ok')]
        expected = {'reject':[('channel.txt','bad')], 'rollback':channel*2,
                    'repair':channel+[(surface,'ok')]*4, 'refresh':channel+[(surface,'ok')],
                    'corrupt':[('channel.txt','corrupt'),(surface,'corrupt')],
                    'fallback':[('channel.txt','corrupt'),(surface,'corrupt')]}
        verify_http(row, expected.get(task, []))


def verify(root, package):
    data = json.loads((root/'result.json').read_text())
    apk = package/'Omaroid-Lite.apk'
    with apk.open('rb') as stream:
        require(digest(stream)==data['installedSha256']==data['apkSha256'] and apk.stat().st_size==data['apkBytes'], 'APK')
    with zipfile.ZipFile(apk) as z:
        require([p for p in z.namelist() if p.startswith('assets/')]==['assets/channel.der'], 'Lite payload')
        require(b'com.termux' not in z.read('classes.dex'), 'Termux reference')
        version, sizes = verify_channel(package/'channel', z.read('assets/channel.der'))
    require(data['version']==version and data['layers']==sizes, 'release')
    require(data['device']=='TB522FU' and data['uid']==10351 and data['keyguard'] and data['selinux']=='Enforcing' and data['priorDesktopReady']
            and data['testRemoved'] and not data['physicalInputVerified'] and not data['panelVerified'], 'scope')
    offline = data['offlineAfterDisconnect']
    require(offline['launcher']=='ready' and offline['persistentTheme']=='true' and offline['uid']=='10351'
            and offline['package']=='org.omaroid.desktop.lite' and offline['passed']=='activity', 'offline launcher')
    earlier = data['earlierPrototype']
    cut, resume = earlier['cut'], earlier['resume']
    require(cut['name']==resume['name'] and cut['sent']==resume['start']==8388608
            and resume['start']+resume['sent']==sizes['arch'] and earlier['tools']['sent']==sizes['tools'], 'earlier resume')
    rows = (package/'channel/channel.txt').read_text().splitlines()[3:]
    arch, surface, _ = [line.split()[1]+'.gz' for line in rows]
    verify_checks(data['checks'], version, surface)
    samples = json.loads((root/'samples.json').read_text())
    for row in samples:
        verify_http(row, [('channel.txt','ok'), (arch,'ok'), (surface,'ok')] if row['task']=='fresh' else [])
    require(data['minMedianMax']==summarize(samples), 'metrics')


if __name__=='__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('receipt', type=Path)
    parser.add_argument('package', type=Path)
    args = parser.parse_args()
    verify(args.receipt, args.package)
    print('Lite catalog, layer digests and 30 locked-device trials verified')
