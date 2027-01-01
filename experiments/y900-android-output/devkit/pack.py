import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
OUT = ROOT / 'build/devkit08'
CACHE = OUT / 'packages'
sys.path.insert(0, str(ROOT / 'tools'))
from prepare_omarchy_remote import verify_signatures


def pack():
    packages = json.loads((HERE / 'packages.json').read_text())
    CACHE.mkdir(parents=True, exist_ok=True)
    for p in packages:
        path = CACHE / p['filename']
        if not path.exists():
            url = f"https://ca.us.mirror.archlinuxarm.org/aarch64/{p['repo']}/{path.name}"
            tmp = path.with_suffix('.partial')
            subprocess.run(['curl', '-fsS', '--retry', '2', '--max-time', '180', url, '-o', tmp], check=True)
            tmp.replace(path)
    tempfile.tempdir = str(OUT)
    receipts = verify_signatures(packages, CACHE, ROOT / 'third_party/omarchy-remote-signing-key.asc')
    with tempfile.TemporaryDirectory() as work:
        stage = Path(work) / 'stage'
        stage.mkdir()
        for p in packages:
            subprocess.run(['bsdtar', '-xf', CACHE / p['filename'], '-C', stage, 'usr'], check=True)
        kit = Path(work) / 'devkit08'
        (kit / 'usr/bin').mkdir(parents=True)
        (kit / 'usr/lib').mkdir()
        for name in 'gcc g++ cc c++ ar ranlib as ld ld.bfd readelf clang clang-23 clang++ lld ld.lld ld64.lld lld-link wasm-ld rustc cargo make node'.split():
            os.rename(stage / 'usr/bin' / name, kit / 'usr/bin' / name)
        (kit / 'usr/bin/aarch64-linux-gnu-gcc').symlink_to('gcc')
        for name in ('lib/gcc', 'lib/clang', 'lib/rustlib', 'include/c++', 'share/licenses'):
            target = kit / 'usr' / name
            target.parent.mkdir(exist_ok=True)
            os.rename(stage / 'usr' / name, target)
        for lib in (stage / 'usr/lib').glob('*.so*'):
            if lib.name.startswith(('libclang.so', 'libLTO.', 'libRemarks.', 'LLVMgold.', 'libgprofng.')):
                continue
            os.rename(lib, kit / 'usr/lib' / lib.name)
        (kit / 'usr/lib/rustlib/aarch64-unknown-linux-gnu/bin/rust-objcopy').unlink()
        for link in kit.rglob('*'):
            if link.is_symlink() and (os.path.isabs(os.readlink(link)) or not link.resolve(strict=True).is_relative_to(kit)):
                raise ValueError(link)
        (kit / 'project').mkdir()
        for source in ('Makefile', 'total.c', 'late.c', 'main.rs', 'check.js'):
            shutil.copyfile(HERE / 'project' / source, kit / 'project' / source)
        shutil.copyfile(HERE / 'run.sh', kit / 'run.sh')
        (kit / 'verified.json').write_text(json.dumps(receipts, indent=2) + '\n')
        archive = OUT / 'devkit08.tar.zst'
        subprocess.run(['tar', '--hard-dereference', '--sort=name', '--owner=0', '--group=0', '--mtime=@0', '-I', 'zstd -T4 -8',
                        '-cf', archive, '-C', work, kit.name], check=True)
        with archive.open('rb') as f:
            digest = hashlib.file_digest(f, 'sha256').hexdigest()
        (OUT / (archive.name + '.sha256')).write_text(f'{digest}  {archive.name}\n')
        print(digest, archive, archive.stat().st_size)


if __name__ == '__main__':
    pack()
