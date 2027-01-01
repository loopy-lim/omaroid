import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile

from session import TASKS


def require(ok, field):
    if not ok:
        raise ValueError(field)


def verify(record, kit=None):
    sessions = record['sessions']
    require(len(sessions) == len(TASKS) and set(sessions) == set(TASKS), 'test inventory')
    require(record['apkUid'] != record['termuxUid'] and min(record['apkUid'], record['termuxUid']) >= 10000, 'app identity')
    for name, lines in sessions.items():
        def has(line):
            require(lines.count(line) == 1, name+': '+line)

        def field(key):
            prefix = 'INSTRUMENTATION_RESULT: '+key+'='
            value, = [line[len(prefix):] for line in lines if line.startswith(prefix)]
            return value

        has('Session exit (Hyprland, D-Bus, PRoot): 0 0 0')
        has('INSTRUMENTATION_CODE: -1')
        has('STATUS '+name+' 0 0')
        require(field('outcome') == 'PASS '+name and int(field('frames')) > 0 and int(field('pid')) > 0, name)
        require(int(field('uid')) == record['apkUid'] and int(field('peer')) == record['termuxUid'], name+' UID')
        require(any(re.fullmatch(r'Hyprland: KGSL, surface backend, DMA-BUF descriptors: [1-9]\d*', s) for s in lines), name+' GPU')
        if name == 'player':
            has('MEDIA08 hardware=true decoder=c2.qti.avc.decoder decoded=60 sent=60')
            has('PLAYER08 PASS hardware=true decoder=c2.qti.avc.decoder size=1280x720 decoded=60 displayed=60')
            require(field('markers') == 'BROWSER SURFACE first=0 last=59 distinct=60' and int(field('frames')) >= 60, 'video sequence')
            continue
        has('OUTPUT balanced 1920 1280 120.0 1.6')
        if name in ('probe', 'reconnect'):
            require(field('proof') == 'PASS green -> restored green -> orange', 'Surface recovery')
            has('frame.done=123 callback-only=120 size=1158x732: expect orange')
            has("ANDROID-1, Omarchy bar/background, F8 and pointer verified {'x': 300, 'y': 200} 1.6")
            if name == 'reconnect':
                has('Surface disconnected. Reopen the same Surface Lab app to resume.')
                require(field('before') == 'green', 'presenter loss')
        else:
            require(field('proof') == 'PASS LAB '+name, name+' proof')
        if name == 'shortcut':
            has('Browser: firefox [1158, 732] Shortcut OK — Mozilla Firefox')
        elif name == 'desktop':
            has('DEVKIT08_OK')
            has('frame-stats: 4 fixtures passed')
            require(any(s in lines for s in ("Desktop clients ['surface-terminal', 'code']", "Desktop clients ['code', 'surface-terminal']")), 'Wayland apps')
        elif name == 'ime':
            has('PASS ime-check preedit=1 commit=1')
        elif name == 'audio':
            has('SLES PCM ok')
        elif name in ('extend','mirror'):
            has('RESTORED balanced 1920 1280 120.0 same client')
            require(field('primaryGreen') == str(name=='mirror').lower(), 'layout')
        elif name == 'game':
            has('GAME device=Adreno (TM) 830v1')
            frames, elapsed, verified = map(int,re.search(r'GAME path=wsi size=1200x800 frames=(\d+) elapsed_ns=(\d+) verified=(\d+)', '\n'.join(lines)).groups())
            require(frames == verified > 0 and elapsed >= 6_000_000_000 and int(field('changes')) >= 4, 'game')
    require(record['doctor']['status'] == 'ready' and record['doctor']['graphicsProfile'] == 'y900-idle'
            and all(record['doctor'][k] for k in ('xReady','hyprlandReady','audioReady','shellReady','androidSettingsReady'))
            and record['cleanup'] == 'experiment pids [] test dirs 0' and record['testApkRemoved'], 'cleanup')
    if kit:
        for filename in ('Omaroid-Surface-debug.apk','Omaroid-Surface-Lab-arm64.tar.gz','devkit08.tar.zst'):
            with (kit/filename).open('rb') as f:
                require(hashlib.file_digest(f,'sha256').hexdigest() == record['sha256'][filename], filename)
        with tarfile.open(kit/'Omaroid-Surface-Lab-arm64.tar.gz') as archive:
            pin = archive.extractfile('surface-lab/host.sha256').read().decode().strip()
            require(pin == record['sha256']['Omaroid-Surface-debug.apk'], 'paired kit')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('receipt',type=Path)
    parser.add_argument('kit',type=Path,nargs='?')
    args = parser.parse_args()
    verify(json.loads(args.receipt.read_text()),args.kit)
    print('10 cross-UID sessions verified: ImageReader only; original desktop ready')
