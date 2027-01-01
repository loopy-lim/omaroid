"""Stage only the locally pinned Surface Lab 07 archive with disposable workload hooks."""
import hashlib
import os
from pathlib import Path
import sys
import tarfile


HERE = Path(__file__).resolve().parent
PIN = '887af145e68cef1c3fcd6a69cd545d9ede4e2e29a86776df972d0b5f10988828'


def files(archive, assets):
    with archive.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != PIN:
            raise ValueError('expected the verified Lab 07 archive')
        stream.seek(0)
        with tarfile.open(fileobj=stream) as kit:
            data = {Path(m.name).name:kit.extractfile(m).read() for m in kit if m.isfile()}
    del data['SHA256SUMS']
    for root, names in ((HERE, ('exercise.py','build.py','browser.py','work.html')),
                        (HERE.parent/'game', ('relay.comp','game.c')), (assets, ('work.jar','movie.webm'))):
        for name in names:
            data[name] = (root/name).read_bytes()
    data['check-display.sh'] = data['check-display.sh'].replace(
        b'case $OMAROID_LAB in', b'case $OMAROID_LAB in\n    idle|busy|vulkan|vulkan-busy|offscreen) python3 -I -B /run/ao/browser.py; exit 0 ;;'
    ).replace(b'/run/ao/game "${args[@]}"', b'/run/ao/device-game "${args[@]}"')
    data['launch.py'] = data['launch.py'].replace(b'    if browser:\n        flags =',
        b"    if browser or benchmark in ('idle','busy','vulkan','vulkan-busy','offscreen'):\n        flags =")
    if b'/run/ao/device-game' not in data['check-display.sh'] or b'vulkan-busy' not in data['launch.py']:
        raise ValueError('workload hooks missing')
    return data


def editor(archive, assets):
    data = files(archive, assets)
    data['editor.jar'] = (assets/'editor.jar').read_bytes()
    for name in ('edit.py','editor.py'):
        data[name] = (HERE/name).read_bytes()
    data['check-display.sh'] = data['check-display.sh'].replace(
        b'case $OMAROID_LAB in', b'case $OMAROID_LAB in\n    edit) python3 -I -B /run/ao/edit.py; exit 0 ;;')
    return data


if __name__ == '__main__':
    archive, assets, dest = map(Path, sys.argv[1:])
    contents = editor(archive, assets)
    dest.mkdir(mode=0o700)
    for name, data in contents.items():
        with os.fdopen(os.open(dest/name, os.O_CREAT | os.O_WRONLY | os.O_EXCL, 0o500), 'wb') as target:
            target.write(data)
