import hashlib
import json
from pathlib import Path
import runpy
from statistics import median, quantiles
import sys
import tarfile


HERE = Path(__file__).resolve().parent
ARCHIVE = 'Omaroid-Surface-Lab-arm64.tar.gz'
APK = 'Omaroid-Surface-debug.apk'
DEV = 'devkit08.tar.zst'
MODES = 'shortcut player-test desktop player-test reconnect-test browser-test player-test ime audio player-test switch self-test player-test'.split()


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def stats(values):
    values = list(values)
    require(len(values)==5, 'expected five repetitions')
    return [round(f(values), 3) for f in (median,min,max)]


def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def verify(data, release=None, assets=None):
    hashes = data['files']
    require(hashes[DEV]==runpy.run_path(str(HERE/'devkit/setup.py'))['SHA'], 'wrong devkit')
    require(data['browsers']['new']['archive']==hashes[ARCHIVE], 'different browser kit')
    if release:
        for name in (ARCHIVE, APK, DEV):
            require(digest(release/name)==hashes[name], 'artifact hash: '+name)
        with tarfile.open(release/ARCHIVE) as kit:
            require(kit.extractfile('surface-lab/host.sha256').read().decode().strip()==hashes[APK], 'embedded APK hash')
            app = kit.extractfile('surface-lab/apps.sh').read()
            require(hashlib.sha256(app).hexdigest()==data['browsers']['new']['pins']['apps.sh'], 'different browser launcher')
    trials = data['tests']
    require([t['mode'] for t in trials]==MODES and all(t['status']==0 and t['exit']==[0,0,0] for t in trials), 'functional checks')
    require(data['shortcut']=='firefox' and data['devkitSmoke'] and data['cleanup']['status']=='ready' and
            data['cleanup']['graphicsProfile']=='y900-idle' and data['noLeftovers'], 'session or cleanup evidence')
    intervals = []
    for trial in trials:
        if trial['mode']=='player-test':
            require(trial['markers']==[0,59,60] and trial['decoder']=='c2.qti.avc.decoder' and
                    trial['size']==[1280,720] and trial['decoded']==trial['drawn']==60 and trial['ns']>0, 'media path')
            intervals.append(trial['ns']/1e9)
    result = {'videoSeconds':stats(intervals)}
    builds = data['builds']
    for label in ('buildConditions','browserConditions'):
        require(len(data[label])==10 and all(s['ac'] and s['thermal']==0 and s['availableKb']>=750000 for s in data[label]), 'device conditions')
    for b in builds:
        require(b['mixedOk'] and b['mixedSeconds']>0 and b['tools']==['16.1.1','23.1.7','1.101.0','1.101.0','22.24.0','4.4.1'], 'mixed build')
        clean,incremental = b['zstd']
        require(not clean['rebuild'] and incremental['rebuild'] and clean['objects']==41 and incremental['objects']==1 and
                clean['sha256']==incremental['sha256'] and all(x['ns']>0 and x['raw']==423971 and x['encoded']==92430 for x in b['zstd']), 'zstd work')
    result.update(mixedSeconds=stats(b['mixedSeconds'] for b in builds),
                  cleanSeconds=stats(b['zstd'][0]['ns']/1e9 for b in builds),
                  incrementalSeconds=stats(b['zstd'][1]['ns']/1e9 for b in builds))
    groups = data['browsers']
    require([groups['old']['runs'][i]['start'] < groups['new']['runs'][i]['start'] for i in range(5)]==[True,False,True,False,True], 'unpaired ordering')
    for name in ('old','new'):
        group = groups[name]
        if assets and release:
            archive = (release if name=='new' else release.parent/'surface-lab-07')/ARCHIVE
            files = runpy.run_path(str(HERE/'workload/response.py'))['stage_files'](archive,assets,group['archive'])
            require({n:hashlib.sha256(v).hexdigest() for n,v in files.items()}==group['pins'], 'trial input hashes')
        rows = []
        for page in group['runs']:
            require(page['events']==[30]*3 and page['finished'] and page['textOK'] and page['markers']==[page['paint'],90,90] and
                    not page['errors'] and page['size']==[1158,732] and page['exit']==[0,0,0] and page['status']==0, 'browser path')
            positions = page['positions']
            require(len(positions)==30 and all(b>a for a,b in zip([0]+positions,positions)), 'scroll not moving')
            require(page['gpu']['gpu_compositing']=='disabled_software' and page['renderer']==page['finalRenderer'], 'composition status')
            if name=='new':
                gl = page['gl']
                require(gl['available'] and 'WebGL 2' in gl['version'] and 'Adreno (TM) 830' in gl['renderer'] and
                        'Vulkan' in gl['renderer'] and gl['pixel']==[64,191,32,255] and gl['error']==0 and page['kgsl']>0 and
                        page['gpuExits']==0, 'browser acceleration')
            else:
                require(not page['gl']['available'] and page['gpuExits']==3, 'old browser fallback')
            seq = page['samples']
            require(len(seq)==90 and 0<page['launch']<page['paint']<seq[0][0] and
                    all(a<b and (not i or a>seq[i-1][1]) for i,(a,b) in enumerate(seq)), 'input chronology')
            row = dict(paintMs=(page['paint']-page['launch'])/1e6)
            for i,event in enumerate(('key','click','wheel')):
                times = [(b-a)/1e6 for a,b in seq[30*i:30*(i+1)]]
                row[event+'Ms'] = median(times)
                row[event+'P95Ms'] = quantiles(times,n=100,method='inclusive')[94]
            rows.append(row)
        result[name] = {k:stats(row[k] for row in rows) for k in rows[0]}
    return result


if __name__=='__main__':
    receipt = json.loads(Path(sys.argv[1]).read_text())
    calculated = verify(receipt, *map(Path,sys.argv[2:]))
    require(calculated==receipt['summary'], 'reported summary mismatch')
    print(json.dumps(calculated))
