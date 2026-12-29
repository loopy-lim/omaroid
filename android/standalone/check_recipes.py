import argparse
import gzip
from pathlib import Path
import struct
import zipfile

from check import require
from check_lite import verify_channel
from pack import keep
from recipes import BUNDLE, BUNDLE_SHA, MIRROR, UPSTREAM


def inspect(data, part, count, total):
    def read(fmt):
        return struct.unpack(fmt, data.read(struct.calcsize(fmt)))

    names, sources, links = set(), {}, set()
    previous = None
    for _ in range(count):
        kind, length, size = read('>cHI')
        name = data.read(length).decode()
        require(0 < length <= 4096 and size < 512*1024*1024 and name not in names and '\0' not in name
                and not {'', '.', '..', '.ready'}.intersection(name.split('/')), 'image path')
        require(part != 'arch' or keep(name), 'excluded system file: '+name)
        names.add(name)
        total -= size
        if kind == b'd':
            require(size == 0, 'directory data')
        elif kind in (b'X', b'F'):
            offset, = read('>q')
            if offset < 0:
                offset = ~offset
                n, = read('>H')
                url = data.read(n).decode('ascii')
                sha, length, start = read('>32sqq')
                require(0 <= start < length <= 2_000_000_000 and url not in sources, 'source bounds')
                if part == 'arch':
                    require(url == UPSTREAM+BUNDLE and sha.hex() == BUNDLE_SHA, 'system origin')
                else:
                    require(url.startswith(MIRROR) and url.endswith('.pkg.tar.xz') and start == 0, 'package origin')
                sources[url] = length
                previous = None
            require(sources and offset <= 1 << 34 and (previous is None or previous == (offset, size)
                    or offset >= sum(previous)), 'external references')
            previous = (offset, size)
        else:
            require(kind == b'l' or (part != 'arch' and kind in (b'f', b'x')), 'inline entry')
            content = data.read(size)
            require(len(content) == size, 'truncated entry')
            if kind == b'l':
                links.add(name)
                require(0 < size <= 4096 and b'\0' not in content, 'link')
    for name in names:
        require(not links.intersection(str(p) for p in Path(name).parents), 'link as parent')
    require(total == 0 and data.read(2) == b'!' and sources, 'recipe footer')
    return sum(sources.values())


def verify(apk, folder, tag):
    with zipfile.ZipFile(apk) as archive:
        key = archive.read('assets/channel.der')
        require([n for n in archive.namelist() if n.startswith('assets/')] == ['assets/channel.der'], 'APK assets')
    version, sizes = verify_channel(folder, key, tag=tag)
    for line in (folder/'channel.txt').read_text().splitlines()[3:]:
        part, sha, count, total, _ = line.split()
        with gzip.open(folder/(sha+'.gz')) as stream:
            sizes[part] += inspect(stream, part, int(count), int(total))
    return version, sizes


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('apk', type=Path)
    parser.add_argument('folder', type=Path)
    parser.add_argument('tag')
    args = parser.parse_args()
    print(verify(args.apk, args.folder, args.tag))
