import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys
import tarfile

import pack

BUNDLE = 'omarchy-android-aarch64-0.1.1.bundle.tar'
BUNDLE_SHA = '7e9f1cd67533bc0d3988b5cb3831aef52f1527dd90391d9d868ed9345021cdb2'
UPSTREAM = 'https://github.com/BlackFireAlex/omarchy-android/releases/download/v0.1.1/'
MIRROR = 'https://ca.us.mirror.archlinuxarm.org/aarch64/'


def packages(manifest, cache):
    sys.path.insert(0, str(pack.ROOT/'tools'))
    from prepare_omarchy_remote import verify_signatures
    entries = json.loads(manifest.read_text())
    verify_signatures(entries, cache, pack.ROOT/'third_party/omarchy-remote-signing-key.asc')
    locations = {}
    for item in entries:
        path = pack.checked(cache/item['filename'], item['sha256'])
        source = (MIRROR+item['repo']+'/'+path.name, item['sha256'], path.stat().st_size, 0)
        with tarfile.open(path, 'r|xz') as archive:
            for member in archive:
                if member.isfile() and member.name.startswith('usr/'):
                    with archive.extractfile(member) as stream:
                        digest = hashlib.file_digest(stream, 'sha256').digest()
                    locations[digest] = (source, member.offset_data)
    return locations


class Recipe(pack.Image):
    def __init__(self, stream, part, out):
        super().__init__(stream)
        self.part = part
        self.references = []
        if part=='arch':
            path = pack.checked(pack.ROOT/'build/deliverables'/BUNDLE, BUNDLE_SHA)
            with tarfile.open(path) as archive:
                self.bundle = (UPSTREAM+BUNDLE, BUNDLE_SHA, path.stat().st_size, archive.getmember('./rootfs.tar.xz').offset_data)
        elif part=='tools':
            self.files = packages(pack.ROOT/'experiments/y900-android-output/devkit/packages.json', pack.ROOT/'build/devkit08/packages')
        elif part=='surface':
            self.files = packages(Path(__file__).with_name('audio.json'), out/'pulse')
        else:
            raise ValueError(part)

    def regular(self, name, item, archive):
        if self.part=='arch':
            location = self.bundle, item.offset_data
        elif self.part=='tools' and name.startswith('opt/omaroid-devkit/usr/'):
            with archive.extractfile(item) as stream:
                location = self.files[hashlib.file_digest(stream, 'sha256').digest()]
        elif self.part=='surface':
            with archive.extractfile(item) as stream:
                self.add(name,stream.read(),bool(item.mode & 0o111))
            return
        else:
            return super().regular(name, item, archive)
        self.references.append((*location, name, item.size, bool(item.mode & 0o111)))

    def add(self, name, data, executable=False):
        if name.startswith('pulse/'):
            location = self.files[hashlib.sha256(data).digest()]
            self.references.append((*location, name, len(data), executable))
        else:
            if data.startswith(b'\x7fELF'):
                prefix = (str(pack.ROOT)+'/').encode()
                data = data.replace(prefix, b'/src/omaroid/'.ljust(len(prefix), b'/'))
            super().add(name, data, executable)

    def finish(self):
        previous = None
        total = 0
        for source, offset, name, size, executable in sorted(self.references):
            self.entry(name, b'X' if executable else b'F', size)
            self.stream.write(struct.pack('>q', offset if source==previous else ~offset))
            if source!=previous:
                url, sha, length, start = source
                encoded = url.encode('ascii')
                self.stream.write(struct.pack('>H',len(encoded))+encoded+bytes.fromhex(sha)+struct.pack('>qq',length,start))
                previous = source
                total += length
        if not total:
            raise ValueError('missing upstream')
        print(self.part, 'upstream bytes', total, 'references', len(self.references))
        super().finish()


if __name__=='__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('out', type=Path)
    parser.add_argument('parts', nargs='+', choices=('arch','tools','surface'))
    args = parser.parse_args()
    for part in args.parts:
        pack.pack(part, args.out, lambda stream: Recipe(stream, part, args.out))
