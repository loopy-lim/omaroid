import hashlib
import json
from pathlib import Path
from statistics import median, quantiles
import sys

from stage import HERE, PIN, editor, files


ORDER = ['game', 'idle', 'vulkan', 'vulkan-busy']
NAMES = ['key', 'click', 'wheel']


def require(condition, message):
    if not condition:
        raise ValueError(message)


def stats(values):
    return [round(f(values), 3) for f in (median, min, max)]


def browser(data, vulkan):
    require(data['version'] == 'Chrome/151.0.7922.137' and data['size'] == [1158,732], 'browser configuration')
    require(data['events'] == [30]*3 and data['step'] == 90 and data['finished'] and data['textOK'] and
            data['rows'] == 1500 and data['scrollY'] > 0 and not data['errors'], 'DOM work')
    require(data['finalRenderer'] == data['renderer'], 'renderer changed during input')
    gl = data['gl']
    require(data['gpu']['gpu_compositing'] == 'disabled_software' and data['gpu']['video_decode'] == 'disabled_software', 'GPU status')
    if vulkan:
        require(data['kgsl'] > 0 and data['gpuExits'] == 0 and data['gpu']['vulkan'] == 'enabled_on' and
                data['gpu']['webgl'] == 'enabled_readback' and gl['available'] and gl['version'].startswith('WebGL 2') and
                'Adreno (TM) 830' in gl['renderer'] and 'Vulkan' in gl['renderer'] and gl['error'] == 0 and
                gl['pixel'] == [64,191,32,255], 'WebGL execution')
    else:
        require(not gl['available'] and data['gpuExits'] > 0 and data['renderer'] == 'Disabled', 'default GPU fallback')
    require(data['media']['kVideoDecoderName'] == ['VpxVideoDecoder','FFmpegVideoDecoder'] and
            data['media']['kIsPlatformVideoDecoder'] == ['false','false'], 'decoder identity')
    require(len(data['videos']) == 2, 'media count')
    for video, expected in zip(data['videos'], [('movie.webm',1280,720,60),('video02.mp4',320,192,50)]):
        require(tuple(video[k] for k in ('file','width','height','total')) == expected and
                video['seconds'] == 2 and 0 <= video['dropped'] <= video['total'], 'media playback')
    seq = data['samples']
    require(len(seq) == 90 and 0 < data['launch'] < data['paint'] < seq[0][0] and
            all(start < end and (not i or start > seq[i-1][1]) for i,(start,end) in enumerate(seq)), 'timing chronology')
    result = {'paintMs':(data['paint']-data['launch'])/1e6, 'gpuExits':data['gpuExits']}
    for i,name in enumerate(NAMES):
        elapsed = [(b-a)/1e6 for a,b in seq[i*30:i*30+30]]
        result[name+'Ms'] = median(elapsed)
        result[name+'P95Ms'] = quantiles(elapsed, n=100, method='inclusive')[94]
        result[name+'MaxMs'] = max(elapsed)
    return result


def check(data):
    require(data['archive'] == PIN and len(data['rounds']) == 5, 'source archive or repetition count')
    for path in [HERE/name for name in ('exercise.py','build.py','browser.py','work.html')] + [HERE.parent/'game'/name for name in ('game.c','relay.comp')]:
        require(hashlib.sha256(path.read_bytes()).hexdigest() == data['staged'][path.name], 'stale workload: '+path.name)
    binary = data['binary']
    require(len(bytes.fromhex(binary)) == 32, 'binary hash')
    results = {name:[] for name in ORDER}
    for i,block in enumerate(data['rounds']):
        require([r['mode'] for r in block['runs']] == ORDER[::(-1 if i%2 else 1)], 'ordering')
        for s in ('pre','post'):
            require(block[s]['ac'] and block[s]['thermal'] == 0 and block[s]['availableKb']>=750000, 'preconditions')
        for run in block['runs']:
            mode = run['mode']
            require(run['exit'] == [0,0,0] and run['status'] == 0 and run['dmaBufs'] >= 3, 'session exit or GPU descriptors')
            builds = run['builds']
            require(bool(builds) == (mode in ('game','vulkan-busy')), 'unexpected build workload')
            for k,b in enumerate(builds):
                steps = b['steps']
                require(b['sha256']==binary and b['size']==58768 and b['childCpu']>0 and b['clean']==(k==0) and
                        set(steps)==({'wayland','shader','stubs','game','link'} if not k else {'game','link'}) and
                        min(steps.values())>0 and sum(steps.values())==b['end']-b['start'] and
                        (not k or b['start']>=builds[k-1]['end']), 'build output or timeline')
            if mode == 'game':
                game = run['game']
                require(len(builds)==2 and game['path']=='wsi' and 'Adreno (TM) 830' in game['device'] and
                        game['size']=='1200x800' and game['frames']==game['verified'] and game['frames']>0 and
                        game['elapsed_ns']>=6_000_000_000 and game['changes']>=5 and game['transitions']>=4, 'game execution')
                values = dict(cleanMs=sum(builds[0]['steps'].values())/1e6, rebuildMs=sum(builds[1]['steps'].values())/1e6,
                              framesPerSec=game['frames']*1e9/game['elapsed_ns'])
            else:
                page = run['browser']
                values = browser(page, mode!='idle')
                require(run['observed']==[page['paint'],90,90], 'observer evidence')
                if builds:
                    lo,hi = page['samples'][0][0],page['samples'][-1][-1]
                    overlap = sum(max(0,min(b['end'],hi)-max(b['start'],lo)) for b in builds)
                    require(len(builds)>1 and overlap >= .95*(hi-lo), 'insufficient overlap')
                    values.update(overlapPct=100*overlap/(hi-lo), builds=len(builds))
            results[mode].append(values)
    summary = {}
    for mode,runs in results.items():
        row = {name:stats([r[name] for r in runs]) for name in runs[0]}
        if mode != 'game':
            pages = [r['browser'] for b in data['rounds'] for r in b['runs'] if r['mode']==mode]
            for j,codec in enumerate(('vp9','avc')):
                row[codec+'Dropped'] = [p['videos'][j]['dropped'] for p in pages]
        summary[mode] = row
    runs = data['editor']['runs']
    require(len(runs) == 5, 'editor runs')
    for name in ('edit.py', 'editor.py'):
        require(hashlib.sha256((HERE/name).read_bytes()).hexdigest()==data['editor']['staged'][name], 'editor source')
    for r in runs:
        require(r['exit']==[0,0,0] and r['status']==0 and r['dmaBufs']>=3 and r['frames']>0 and
                r['bytes']==7 and r['size']==[1158,732] and 0<r['launch']<r['focused']<r['save']<r['seen'], 'editor proof')
    summary['editor'] = dict(focusMs=stats([(r['focused']-r['launch'])/1e6 for r in runs]),
                             saveMs=stats([(r['seen']-r['save'])/1e6 for r in runs]))
    return summary


if __name__ == '__main__':
    data = json.loads(Path(sys.argv[1]).read_text())
    if len(sys.argv)>2:
        for stage, record in [(files,data), (editor,data['editor'])]:
            inputs = stage(*map(Path,sys.argv[2:]))
            require({n:hashlib.sha256(v).hexdigest() for n,v in inputs.items()}==record['staged'], 'staged inputs')
    result = check(data)
    require(result == data['summary'], 'summary mismatch')
    print(json.dumps(result, indent=2))
