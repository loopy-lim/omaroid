import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile


def require(condition, label):
    if not condition:
        raise ValueError(label)


def digest(stream):
    return hashlib.file_digest(stream, 'sha256').hexdigest()


def verify(data, apk):
    with apk.open('rb') as stream:
        require(digest(stream)==data['installedSha256']==data['apkSha256'], 'installed APK')
    require(data['device']=='TB522FU' and data['selinux']=='Enforcing', 'device')
    require(data['uid']==10349 and data['termuxUid']==10323 and data['surfaceUid']==10346, 'identity')
    require(data['testRemoved'] is True and data['priorDesktopReady'] is True and data['panelVerified'] is False
            and data['physicalInputVerified'] is False and data['speakerAudibilityVerified'] is False
            and data['audioTestMuted'] is True and data['keyguard'] is True, 'cleanup or scope')
    names={r[3] for r in data['observedProcesses'] if r[2]=='u0_a349'}
    require({'org.omaroid.desktop','libstart.so','libproot.so','Hyprland','quickshell','ime','foot','pulseaudio'} <= names,'process identity')
    require(apk.stat().st_size==data['apkBytes'],'APK size')
    with zipfile.ZipFile(apk) as z:
        require(b'com.termux' not in z.read('classes.dex'), 'Termux reference')
        required={'libproot.so','libloader.so','libstart.so','libsurface.so','libandroid-shmem.so'}
        require({p.split('/')[-1] for p in z.namelist() if p.startswith('lib/arm64-v8a/')}==required,'native runtime')
        for layer in ['arch','tools','surface']:
            pin=z.read(f'assets/{layer}.pin').decode().strip()
            require(pin==data['layers'][layer],layer+' pin')
            with z.open(f'assets/{layer}.gz') as stream:
                require(digest(stream)==pin.split()[0],layer+' content')
    verify_checks(data)


def verify_checks(data):
    expected='install activity upgrade probe ime reconnect build audio game session web activity'.split()
    require([r['passed'] for r in data['checks']]==expected,'check coverage')
    for row in data['checks']:
        task=row['passed']
        require(row['package']=='org.omaroid.desktop' and row['uid']==str(data['uid']) and row['instrumentation']==-1 and row['residual']==[],task+' status')
        if task=='install':
            require(row['installer']=='cancel,retry,reuse,prune,links',task)
        elif task in {'activity','upgrade'}:
            require(row['launcher']=='ready' and row['windowFocus']=='false' and row['persistentTheme']=='true',task)
            if task=='upgrade':
                require(row['homeRetained']=='true' and row['images']=='1',task)
        elif task=='web':
            require(row['provider']=='159.0.8154.107',task)
        else:
            require(row['exit']=='0' and int(row['frames'])>0,task+' output')
            proof='\n'.join(row['proof'])
            if task=='session':
                require(row['stage']=='1' and 'ready 100' in proof,task)
                continue
            require('ARCH aarch64 1000' in proof and 'OMAROID_SHELL_OK' in proof,task+' shell')
            if task in {'probe','reconnect'}:
                require(row['stage']=='2' and 'frame.done=123 callback-only=120' in proof,task)
            elif task=='ime':
                require(row['stage']=='1' and 'PASS ime-check preedit=1 commit=1' in proof,task)
            elif task=='audio':
                pcm=re.findall(r'PCM burst=(\d+) nonzero=(\d+) playbackHead=(\d+)',proof)
                require('AUDIO_OK' in proof and proof.count('SUSPENDED')==2 and [r[0] for r in pcm]==['1','2']
                        and all(int(n)>=4096 and int(head)>=8192 for _,n,head in pcm),task)
            elif task=='build':
                require('frame-stats: 4 fixtures passed' in proof and 'DEVKIT08_OK' in proof,task)
            elif task=='game':
                game=re.search(r'GAME path=wsi size=1200x800 frames=([1-9]\d*) elapsed_ns=\d+ verified=(\d+) changes=(\d+)',proof)
                require('GAME device=Adreno (TM) 830' in proof and game and game[1]==game[2] and int(game[3])>=4,task)
    require(data['checks'][1]['images']=='1' and data['checks'][-1]['images']=='1','image generations')


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('receipt',type=Path)
    parser.add_argument('apk',type=Path)
    args=parser.parse_args()
    verify(json.loads(args.receipt.read_text()),args.apk)
    print('12 standalone checks; locked device, no physical panel or listening claim')
