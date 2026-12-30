import argparse
import gzip
import hashlib
import json
import lzma
import os
import sys
from pathlib import Path, PurePosixPath
import shutil
import struct
import subprocess
import tarfile


ROOT = Path(__file__).resolve().parents[2]
LAB = ROOT/'build/deliverables/surface-lab-09'
ARCH = 'bf780a350d83ea16a9dacc97a4623021b91f13073f59f627be793fcc1b29f3c2'
TOOLS = 'a606471db8d344def903949c1dab84966dbbca4d27cfe4e91b3fc429c556ff7d'
SURFACE = '4c260a89f79171fc01af550b7173801a6663bd7672d6ea8d627f15f70e262348'


def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()


def checked(path, wanted):
    if digest(path) != wanted:
        raise ValueError(f'wrong input: {path}')
    return path


def base_tar(out):
    path = out/'base.tar'
    if not path.exists():
        bundle = checked(ROOT/'build/deliverables/omarchy-android-aarch64-0.1.1.bundle.tar',
                         '7e9f1cd67533bc0d3988b5cb3831aef52f1527dd90391d9d868ed9345021cdb2')
        compressed = out/'base.xz'
        with tarfile.open(bundle) as archive, compressed.open('wb') as target:
            shutil.copyfileobj(archive.extractfile('./rootfs.tar.xz'), target)
        checked(compressed,'dbee00c0cb41f6b213c153ff4dc1c0898ba99dd0543ac13cef1601820366e2c5')
        tmp = out/'base.tar.part'
        with lzma.open(compressed) as source, tmp.open('wb') as target:
            shutil.copyfileobj(source, target)
        checked(tmp,ARCH).replace(path)
    return checked(path,ARCH)


def keep(name):
    if name=='home/omarchy':
        return True
    if name.startswith(('home/', 'root/', 'etc/pacman.d/gnupg/', 'etc/ssh/ssh_host_', 'etc/ssl/private/',
                        'var/cache/', 'var/log/', 'usr/share/doc/', 'usr/share/man/',
                        'usr/share/info/', 'usr/share/gtk-doc/', 'usr/lib/chromium/',
                        'usr/share/hypr/wall', 'opt/omarchy-android/hyprland/share/hypr/wall')):
        return False
    if name in ('etc/shadow','etc/shadow-','etc/gshadow','etc/gshadow-','var/lib/systemd/random-seed',
                'usr/bin/chromedriver','usr/bin/chromium','etc/profile.d/electron.sh','etc/resolv.conf','etc/machine-id'):
        return False
    if name.startswith('usr/share/locale/') and not name.split('/')[3].startswith(('en','ko','locale.alias')):
        return False
    if name.startswith('usr/share/fonts/noto-cjk/') and not name.endswith(('SansCJK-Regular.ttc','SansCJK-Bold.ttc')):
        return False
    return not name.endswith(('.pyc','.pyo'))


class Image:
    def __init__(self, stream):
        self.stream = stream
        self.names = set()
        self.links = {}
        self.bytes = 0

    def entry(self, name, kind, size=0):
        p = PurePosixPath(name)
        if '\0' in name or len(name.encode())>4096 or name=='.ready' or p.is_absolute() or not p.parts or '..' in p.parts or str(p)!=name or name in self.names or not 0 <= size < 512*1024*1024:
            raise ValueError(name)
        self.names.add(name)
        data = name.encode()
        self.stream.write(struct.pack('>cHI', kind,len(data),size)+data)
        self.bytes += size

    def tree(self, path, select):
        with tarfile.open(path, 'r:*') as archive:
            files = {}
            for item in archive:
                files[item.name] = item
                name = select(item.name.removeprefix('./'))
                if not name or name == '.':
                    continue
                if item.isdir():
                    self.entry(name,b'd')
                elif item.issym():
                    if name in self.links or not 0 < len(item.linkname.encode()) <= 4096:
                        raise ValueError(name)
                    self.links[name] = item.linkname.encode()
                else:
                    if item.islnk():
                        item = files[item.linkname]
                    if not item.isfile():
                        raise ValueError(name)
                    self.regular(name, item, archive)

    def regular(self, name, item, archive):
        self.entry(name,b'x' if item.mode & 0o111 else b'f',item.size)
        with archive.extractfile(item) as source:
            shutil.copyfileobj(source,self.stream,1024*1024)

    def add(self, name, data, executable=False):
        self.entry(name,b'x' if executable else b'f',len(data))
        self.stream.write(data)

    def finish(self):
        for name,data in self.links.items():
            self.entry(name,b'l',len(data))
            self.stream.write(data)
        for name in self.names:
            if any(str(p) in self.links for p in PurePosixPath(name).parents):
                raise ValueError('path through symbolic link: '+name)
        self.stream.write(b'!')


def sound(image, out):
    sys.path.insert(0,str(ROOT/'tools'))
    from prepare_omarchy_remote import verify_signatures
    cache = out/'pulse'
    cache.mkdir(exist_ok=True)
    packages = json.loads(Path(__file__).with_name('audio.json').read_text())
    for pkg in packages:
        path = cache/pkg['filename']
        if not path.exists():
            url = f"https://ca.us.mirror.archlinuxarm.org/aarch64/{pkg['repo']}/{path.name}"
            subprocess.run(['curl','-fsS','--retry','2','--max-time','120',url,'-o',path.with_suffix('.partial')],check=True)
            path.with_suffix('.partial').replace(path)
    verify_signatures(packages,cache,ROOT/'third_party/omarchy-remote-signing-key.asc')
    modules = {'module-pipe-sink.so','module-suspend-on-idle.so','module-native-protocol-unix.so','libprotocol-native.so'}
    libraries = {'libtdb.so.1.4.16':'libtdb.so.1','libpulse.so.0.24.3':'libpulse.so.0',
                 'libpulsecommon-17.0.so':'libpulsecommon-17.0.so','libpulsecore-17.0.so':'libpulsecore-17.0.so'}
    added = set()
    for pkg in packages:
        with tarfile.open(cache/pkg['filename']) as archive:
            for entry in archive:
                name = Path(entry.name).name
                if entry.isfile() and (name in modules or name in libraries or entry.name=='usr/bin/pulseaudio'):
                    added.add(libraries.get(name,name))
                    image.add('pulse/'+libraries.get(name,name),archive.extractfile(entry).read(),True)
    if not modules | set(libraries.values()) | {'pulseaudio'} <= added:
        raise ValueError('incomplete audio runtime')


def inkscape_ui(out):
    sdk = Path(os.environ.get('ANDROID_HOME', Path.home()/'Android/Sdk'))
    ndk = Path(os.environ.get('ANDROID_NDK_HOME', sdk/'ndk/29.0.14206865'))
    clang = ndk/'toolchains/llvm/prebuilt/linux-x86_64/bin/clang'
    library = out/'inkscape-ui.so'
    subprocess.run([clang, '--target=aarch64-linux-gnu', '-ffreestanding', '-nostdlib', '-fuse-ld=lld', '-shared', '-fPIC',
                    '-Wall', '-Werror', '-O2', '-Wl,-z,relro,-z,now', Path(__file__).with_name('inkscape-ui.c'),
                    '-o', library], check=True)
    return library.read_bytes()


def pack(component, out, factory=Image):
    assets = out/'assets'
    assets.mkdir(exist_ok=True,parents=True)
    dest = assets/(component+'.gz')
    tmp = dest.with_suffix('.part')
    with tmp.open('wb') as f, gzip.GzipFile(filename='', fileobj=f,mode='wb',mtime=0,compresslevel=5) as stream:
        image = factory(stream)
        if component=='arch':
            image.tree(base_tar(out), lambda n: n if keep(n) else None)
        elif component=='tools':
            tools = checked(LAB/'devkit08.tar.zst',TOOLS)
            subprocess.run(['zstd','-qdf',tools,'-o',out/'tools.tar'],check=True)
            image.tree(out/'tools.tar',lambda n:n.replace('devkit08','opt/omaroid-devkit',1))
        elif component=='firefox':
            overlay = checked(ROOT/'build/solo-browser/firefox.tar','0529f951322974128cd40eeea9198f008d6d59e017af7635431cae066af04c3d')
            image.tree(overlay,lambda n: n if n.startswith('usr/') else None)
        elif component=='surface':
            wanted = {'Hyprland','guest','ime','ime-check','game','bus.conf'}
            image.tree(checked(LAB/'Omaroid-Surface-Lab-arm64.tar.gz',SURFACE),lambda n:Path(n).name if Path(n).name in wanted else None)
            if image.names != wanted:
                raise ValueError('incomplete desktop')
            backend = 'libaquamarine-y900-surf-01.so.13'
            binary = checked(out/'backend'/backend,'cd1391bfd39138086a40d5cd123bd200e64f34e40169fbb03f31b14c893f8666')
            image.add(backend,binary.read_bytes(),True)
            sound(image,out)
            image.add('inkscape-ui.so',inkscape_ui(out),True)
            image.add('omarchy_remote_icons.py',(ROOT/'tools/omarchy_remote_icons.py').read_bytes())
            guest = Path(__file__).parent/'guest'
            for path in sorted(guest.iterdir()):
                if path.is_file():
                    executable = path.suffix=='.sh' or path.name.startswith('omaroid-') or path.name in ('omarchy-proot-audio','code')
                    image.add(path.name,path.read_bytes(),executable)
            for path in sorted((guest/'applications').iterdir()):
                image.add('share/applications/'+path.name,path.read_bytes())
        else:
            raise ValueError(component)
        image.finish()
    tmp.replace(dest)
    receipt = f'{digest(dest)} {len(image.names)} {image.bytes}'
    dest.with_suffix('.pin').write_text(receipt+'\n')
    print(component, dest.stat().st_size, receipt, flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('components',nargs='+')
    parser.add_argument('--out',type=Path,default=ROOT/'build/solo')
    options=parser.parse_args()
    for component in options.components:
        pack(component, options.out)
