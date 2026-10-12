#!/usr/bin/env python3
"""Compile public shell data using the APK's actual Alpine zsh in an owned VM.

run-as keeps the app UID, but this compilation is not an instrumentation or
physical-device performance result. No user rc, history or environment is read.
"""
import argparse
from datetime import datetime, timezone
import gzip
import hashlib
import io
import json
from pathlib import Path
import shlex
import subprocess
import tarfile
import time

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'dev.loopy.desktop'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--adb', default=str(Path.home() / 'Library/Android/sdk/platform-tools/adb'))
    args = parser.parse_args()
    if not args.serial.startswith('emulator-'):
        raise ValueError('Owned emulator required')
    output = args.output.resolve()
    if not output.is_relative_to(ROOT) or output.exists():
        raise ValueError('New workspace evidence directory required')
    output.mkdir(parents=True)
    base = [args.adb, '-s', args.serial]

    def adb(arguments, data=None, timeout=30):
        value = subprocess.run(base + arguments, input=data, capture_output=True, timeout=timeout)
        if value.returncode:
            raise ValueError(value.stderr.decode('utf-8', 'replace')[:2048])
        return value.stdout

    def app(arguments, data=None):
        return adb(['shell', '-T', shlex.join(['run-as', PACKAGE, *arguments])], data)

    if adb(['shell', 'getprop', 'ro.kernel.qemu']).strip() != b'1':
        raise ValueError('VM identity required')
    source = ROOT / 'build/desktop/rootfs.tar.gz'
    with source.open('rb') as stream:
        image_hash = hashlib.file_digest(stream, 'sha256').hexdigest()
    files = '/data/user/0/' + PACKAGE + '/files'
    image = files + '/rootfs-' + image_hash[:16]
    if app(['cat', image + '/.loopy-ready']).decode() != image_hash:
        raise ValueError('Installed APK Alpine image differs')
    code = adb(['shell', 'pm', 'path', PACKAGE]).decode().strip().removeprefix('package:').removesuffix('/base.apk')
    library = code + '/lib/arm64'
    uid = int(app(['id', '-u']))
    if uid < 10000:
        raise ValueError('Ordinary app UID required')
    guest_home = files + '/shell-compile-' + output.name
    app(['mkdir', guest_home])
    originals = json.loads((ROOT / 'android/assets/arch-profile.provenance.json').read_text())['original_regular_files']
    payload = {}
    for name, expected in originals.items():
        data = adb(['exec-out', 'run-as', PACKAGE, 'cat', image + '/' + name])
        if digest(data) != expected:
            raise ValueError('Public source differs: ' + name)
        payload[name] = data
    # Only the completion map generated in the disposable public cold-start
    # fixture is accepted; never use the actual user's cache or history.
    completion = app(['cat', files + '/entry-shell-probe-20261007-03/.cache/zsh/zcompdump-5.9'])
    if not completion.startswith(b'#files:') or b'version: 5.9\n' not in completion[:128]:
        raise ValueError('Actual Alpine 5.9 completion map required')
    payload['usr/share/loopy/shell/alpine/zcompdump-5.9'] = completion
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode='w') as archive:
        for name, value in sorted(payload.items()):
            member = tarfile.TarInfo(name); member.size = len(value); member.mode = 0o644
            archive.addfile(member, io.BytesIO(value))
    app(['/system/bin/sh', '-c', 'cat > ' + shlex.quote(guest_home + '/inputs.tar')], data.getvalue())
    app(['mkdir', guest_home + '/payload'])
    environment = ['PROOT_LOADER=' + library + '/libproot_loader.so', 'PROOT_TMP_DIR=' + files + '/proot-tmp',
                   'PROOT_NO_SECCOMP=1', 'PROOT_ASSUME_NEW_SECCOMP=1']
    arguments = [library + '/libloopy_runtime.so', library + '/libproot.so', '-r', image, '-L',
                 '--link2symlink', '--kill-on-exit', '-w', '/root', '--bind=/dev', '--bind=/proc',
                 '--bind=' + guest_home + ':/root']

    def guest(command, binds=()):
        command = ['run-as', PACKAGE, '/system/bin/sh', '-c',
                   'export ' + shlex.join(environment) + '; exec ' + shlex.join(arguments + list(binds)
                   + ['/usr/bin/env', '-i', 'HOME=/root', 'PATH=/usr/bin:/bin', 'LANG=C.UTF-8', *command])]
        return adb(['shell', '-T', shlex.join(command)], timeout=120)

    guest(['/bin/tar', '-xf', '/root/inputs.tar', '-C', '/root/payload'])
    binds = ['--bind=' + guest_home + '/payload/' + name + ':/' + name
             for name in ('usr/share/loopy/shell', 'usr/share/zsh/plugins')]
    compile_script = 'setopt extendedglob; zmodload zsh/files || exit 1; '
    compile_script += 'sources=(/usr/share/loopy/shell/**/*.zsh(N.) /usr/share/loopy/shell/**/*.zsh-theme(N.) '
    compile_script += '/usr/share/zsh/plugins/**/*.zsh(N.) /usr/share/loopy/shell/zshrc); '
    compile_script += 'for f in $sources; do zcompile -R -- $f.zwc $f || exit 1; done; '
    compile_script += 'f=/usr/share/loopy/shell/alpine/zcompdump-5.9; zcompile -R -- $f.zwc $f || exit 1; '
    compile_script += 'print LOOPY_PROFILE_BYTECODE_READY $ZSH_VERSION ${#sources}'
    started = time.monotonic()
    result = guest(['/bin/zsh', '-fc', compile_script], binds).decode()
    if result != 'LOOPY_PROFILE_BYTECODE_READY 5.9 29\n':
        raise ValueError('Native zsh compilation did not complete: ' + result)
    elapsed = round((time.monotonic() - started) * 1000)
    guest(['/bin/tar', '-cf', '/root/compiled.tar', '-C', '/root/payload', 'usr'])
    compiled = adb(['exec-out', 'run-as', PACKAGE, 'cat', guest_home + '/compiled.tar'])
    values = {}
    with tarfile.open(fileobj=io.BytesIO(compiled)) as archive:
        for member in archive:
            if member.isdir(): continue
            if not member.isfile() or member.name in values or member.size > 1048576:
                raise ValueError('Bounded regular compiled payload required')
            values[member.name] = archive.extractfile(member).read()
    if len(values) != 65 or any(values.get(name) != data for name, data in payload.items()):
        raise ValueError('Compilation changed public sources')
    archive_bytes = io.BytesIO()
    with gzip.GzipFile(fileobj=archive_bytes, mode='wb', mtime=0) as compressed:
        with tarfile.open(fileobj=compressed, mode='w') as archive:
            for name, value in sorted(values.items()):
                member = tarfile.TarInfo(name); member.size = len(value); member.mode = 0o644
                archive.addfile(member, io.BytesIO(value))
    artifact = ROOT / 'android/assets/alpine-profile.tar.gz'
    provenance = artifact.with_name('alpine-profile.provenance.json')
    if artifact.exists() or provenance.exists():
        raise ValueError('Existing derived artifact preserved')
    artifact.write_bytes(archive_bytes.getvalue())
    record = {'schema': 1, 'generated_at': datetime.now(timezone.utc).isoformat(), 'serial': args.serial,
              'app_uid': uid, 'selinux_context': app(['cat', '/proc/self/attr/current']).decode().strip(),
              'compilation_context': 'run-as ordinary app UID; instrumentation performance must be checked separately',
              'architecture': 'aarch64', 'zsh_version': '5.9', 'public_data_only': True,
              'source_rootfs_sha256': image_hash, 'asset_sha256': digest(artifact.read_bytes()),
              'asset_bytes': artifact.stat().st_size, 'regular_files': len(values),
              'payload_bytes': sum(map(len, values.values())), 'original_regular_files': originals,
              'file_sha256': {name: digest(data) for name, data in values.items()},
              'compile_stdout': result, 'compile_elapsed_ms': elapsed,
              'generator_sha256': digest(Path(__file__).read_bytes()), 'physical_device': False}
    provenance.write_text(json.dumps(record, indent=2) + '\n')
    (output / 'compilation.json').write_bytes(provenance.read_bytes())
    (output / Path(__file__).name).write_bytes(Path(__file__).read_bytes())
    print(json.dumps({key: record[key] for key in ('asset_sha256', 'regular_files', 'compile_elapsed_ms', 'selinux_context')}))


if __name__ == '__main__':
    main()
