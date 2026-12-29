import argparse
import base64
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from pack import checked


def release(out, number, key, target, *, tag=None):
    if tag and not re.fullmatch(r'v[0-9]+\.[0-9]+\.[0-9]+', tag):
        raise ValueError('invalid tag')
    if not 1 <= number <= 999999999:
        raise ValueError('release number')
    if target.exists() or key.stat().st_mode & 0o077:
        raise ValueError('use an unpublished directory and a private key with mode 0600')
    target.parent.mkdir(parents=True,exist_ok=True)
    public=subprocess.check_output(['openssl','pkey','-in',key,'-pubout','-outform','DER'])
    pin=out/'channel.der'
    if pin.exists() and pin.read_bytes()!=public:
        raise ValueError('channel key changed')
    pin.write_bytes(public)
    with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
        stage=Path(tmp)
        lines=['omaroid-linux-arm64-v2 '+tag if tag else 'omaroid-linux-arm64-v1',str(number)]
        for name in ('arch','surface','tools'):
            src=out/'assets'/name
            layer=src.with_suffix('.gz')
            row=src.with_suffix('.pin').read_text().strip()
            if not re.fullmatch(r'[0-9a-f]{64} [1-9]\d{0,5} [1-9]\d{0,9}',row):
                raise ValueError(name)
            digest=row.split()[0]
            file=stage/(digest+'.gz')
            shutil.copyfile(layer,file)
            checked(file,digest)
            lines.append(f'{name} {row} {file.stat().st_size}')
        payload=('\n'.join(lines)+'\n').encode('ascii')
        signature=subprocess.check_output(['openssl','dgst','-sha256','-sign',key],input=payload)
        (stage/'channel.txt').write_bytes(base64.b64encode(signature)+b'\n'+payload)
        stage.rename(target)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('out',type=Path)
    parser.add_argument('number',type=int)
    parser.add_argument('key',type=Path)
    parser.add_argument('target',type=Path)
    parser.add_argument('--tag')
    args=parser.parse_args()
    release(args.out,args.number,args.key,args.target,tag=args.tag)
