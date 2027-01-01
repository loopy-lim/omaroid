#!/usr/bin/env python3
"""Build a Firefox overlay for solo/base.tar (SHA-256 bf780a350d83ea16a9dacc97a4623021b91f13073f59f627be793fcc1b29f3c2)."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
OUT = ROOT / 'build/solo-browser'
CACHE = OUT / 'packages'
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / 'tools'))
from prepare_omarchy_remote import verify_signatures


def pack():
    os.umask(0o022)
    packages = json.loads((HERE / 'packages.json').read_text())
    CACHE.mkdir(parents=True, exist_ok=True)
    tempfile.tempdir = str(OUT)
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        for package in packages:
            path = CACHE / package['filename']
            if not path.exists():
                url = f"https://ca.us.mirror.archlinuxarm.org/aarch64/{package['repo']}/{path.name}"
                partial = work / path.name
                subprocess.run(['curl', '-fsS', '--retry', '2', '--max-time', '180', url, '-o', partial], check=True)
                partial.rename(path)
        receipts = verify_signatures(packages, CACHE, ROOT / 'third_party/omarchy-remote-signing-key.asc')
        stage = work / 'stage'
        stage.mkdir()
        for package in packages:
            members = ['usr'] if package['name'] == 'firefox' else ['usr/lib/*.so']
            subprocess.run(['bsdtar', '-xf', CACHE / package['filename'], '-C', stage, *members], check=True)
        lib = stage / 'usr/lib'
        private = lib / 'firefox/nss'
        private.mkdir()
        for file in lib.glob('*.so'):
            if file.name == 'libnssckbi.so':
                file.unlink()
                (private / file.name).symlink_to('../../pkcs11/p11-kit-trust.so')
            else:
                file.rename(private / file.name)
        wrapper = stage / 'usr/bin/firefox'
        wrapper.write_text('#!/bin/sh\nexport LD_LIBRARY_PATH=/usr/lib/firefox/nss${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}\nexec /usr/lib/firefox/firefox "$@"\n')
        archive = OUT / 'firefox.tar'
        subprocess.run(['tar', '--format=ustar', '--sort=name', '--owner=0', '--group=0', '--mtime=@0',
                        '-cf', work / archive.name, '-C', stage, 'usr'], check=True)
        (work / archive.name).replace(archive)
        with archive.open('rb') as stream:
            digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        (OUT / 'verified.json').write_text(json.dumps(receipts, indent=2) + '\n')
        (OUT / 'firefox.tar.sha256').write_text(f'{digest}  {archive.name}\n')
        print(digest, archive, archive.stat().st_size)


if __name__ == '__main__':
    pack()
