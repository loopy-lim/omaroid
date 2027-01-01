import hashlib
import json
import os
from pathlib import Path
import sys
import tarfile


SCROLL = b'''let wheels=0, scrollEvents=0;
info.positions=[];
function confirmScroll(){
  if (step>=60 && step<90 && wheels===step-59 && scrollEvents && scrollY>previous) {
    previous=scrollY;
    info.positions.push(previous);
    scrollEvents=0;
    info.events[2]++;
    update();
  }
}
window.addEventListener('wheel',e=>{
  if (e.isTrusted && step>=60 && step<90 && e.deltaY>0) {wheels++;confirmScroll()}
}, {passive:true});
window.addEventListener('scroll',e=>{
  if (e.isTrusted && step>=60 && step<90) {scrollEvents++;confirmScroll()}
});
'''


def instrument(data):
    html = data['work.html']
    start = html.index(b"window.addEventListener('wheel'")
    end = html.index(b'function webgl()',start)
    data['work.html'] = html[:start] + SCROLL + html[end:]
    browser = data['browser.py']
    start = browser.index(b"args = ['chromium'")
    end = browser.index(b"'--user-data-dir='",start)
    browser = browser[:start] + b"args = ['bash','/run/ao/apps.sh','browser'," + browser[end:]
    start = browser.index(b"mode = os.environ['OMAROID_LAB']")
    end = browser.index(b"with (RT/'chrome.log')", start)
    data['browser.py'] = browser[:start] + browser[end:]
    data['exercise.py'] = data['exercise.py'].replace(b"    if result['events']", b"    points = result['positions']\n    if len(points)!=30 or not all(b>a for a,b in zip([0]+points,points)):\n        raise ValueError('scroll did not move')\n    if result['events']")


def stage_files(archive, assets, digest):
    source = Path(__file__).resolve().parent
    data = {}
    with archive.open('rb') as raw:
        if hashlib.file_digest(raw,'sha256').hexdigest()!=digest:
            raise ValueError('archive mismatch')
        raw.seek(0)
        with tarfile.open(fileobj=raw) as bundle:
            for member in bundle:
                if member.isfile() and Path(member.name).name!='SHA256SUMS':
                    data[Path(member.name).name] = bundle.extractfile(member).read()
    for root,names in ((source, ('exercise.py','build.py','browser.py','work.html')),
                       (source.parent/'game', ('game.c','relay.comp')), (assets, ('work.jar','movie.webm'))):
        for name in names:
            data[name] = (root/name).read_bytes()
    instrument(data)
    data['check-display.sh'] = data['check-display.sh'].replace(b'case $OMAROID_LAB in',
        b'case $OMAROID_LAB in\n    idle) python3 -I -B /run/ao/browser.py; exit 0 ;;')
    launch = data['launch.py']
    key = b'    if browser or player:\n        flags' if b'if browser or player:' in launch else b'    if browser:\n        flags'
    if launch.count(key)!=1:
        raise ValueError('unrecognized launcher')
    data['launch.py'] = launch.replace(key, key.replace(b':\n', b" or benchmark == 'idle':\n"))
    return data


if __name__ == '__main__':
    receipt, archive, assets, dest = map(Path,sys.argv[1:])
    evidence = json.loads(receipt.read_text())
    digest = hashlib.file_digest(archive.open('rb'),'sha256').hexdigest()
    profile, = [p for p in evidence['browsers'].values() if p['archive']==digest]
    data = stage_files(archive,assets,digest)
    if {n:hashlib.sha256(b).hexdigest() for n,b in data.items()} != profile['pins']:
        raise ValueError('different trial assets')
    dest.mkdir(mode=0o700)
    for name,payload in data.items():
        with os.fdopen(os.open(dest/name, os.O_CREAT | os.O_WRONLY | os.O_EXCL, 0o500), 'wb') as f:
            f.write(payload)
