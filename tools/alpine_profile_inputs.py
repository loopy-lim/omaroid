"""Verify the exact public Alpine source and its native zsh 5.9 derived data."""
import hashlib
import json
from pathlib import Path
import tarfile


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def checked_inputs(root):
    root = Path(root)
    artifact = root / 'android/assets/alpine-profile.tar.gz'
    provenance = artifact.with_name('alpine-profile.provenance.json')
    if not artifact.exists() and not artifact.is_symlink():
        if provenance.exists(): raise ValueError('Prepared Alpine payload is missing')
        return []
    for path, limit in ((artifact, 8 * 1024**2), (provenance, 65536)):
        if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= limit:
            raise ValueError('Bounded regular Alpine profile input required')
    record = json.loads(provenance.read_text())
    if record.get('schema') != 1 or record.get('zsh_version') != '5.9' \
            or record.get('architecture') != 'aarch64' or record.get('public_data_only') is not True \
            or record.get('asset_sha256') != digest(artifact) or record.get('asset_bytes') != artifact.stat().st_size \
            or record.get('compile_stdout') != 'LOOPY_PROFILE_BYTECODE_READY 5.9 29\n' \
            or type(record.get('app_uid')) is not int or record['app_uid'] < 10000 \
            or record.get('physical_device') is not False:
        raise ValueError('Alpine native profile identity differs')
    source = root / 'build/desktop/rootfs.tar.gz'
    if digest(source) != record.get('source_rootfs_sha256'):
        raise ValueError('Alpine compiler/source image changed; regenerate native caches')
    actual, total = {}, 0
    with tarfile.open(artifact, 'r|gz') as archive:
        for index, member in enumerate(archive):
            name = member.name
            if index >= 100 or not member.isfile() or name.startswith('/') or '..' in name.split('/') \
                    or name in actual or not any(name.startswith(prefix + '/') for prefix in
                    ('usr/share/loopy/shell', 'usr/share/zsh/plugins')) or member.size > 1048576:
                raise ValueError('Regular bounded Alpine profile inventory required')
            total += member.size
            if total > 8 * 1024**2: raise ValueError('Alpine profile byte budget exceeded')
            actual[name] = hashlib.file_digest(archive.extractfile(member), 'sha256').hexdigest()
    if actual != record.get('file_sha256') or len(actual) != 65 or total != record.get('payload_bytes'):
        raise ValueError('Alpine profile member bytes differ')
    originals = record.get('original_regular_files', {})
    if len(originals) != 34 or any(actual.get(name) != expected for name, expected in originals.items()):
        raise ValueError('Original portable shell source differs')
    found = {}
    with tarfile.open(source, 'r|gz') as archive:
        for member in archive:
            if member.name in originals:
                if not member.isfile(): raise ValueError('Regular original shell source required')
                found[member.name] = hashlib.file_digest(archive.extractfile(member), 'sha256').hexdigest()
    if found != originals:
        raise ValueError('Prepared Alpine profile is not the actual source image profile')
    completion = 'usr/share/loopy/shell/alpine/zcompdump-5.9'
    expected = set(originals) | {completion, completion + '.zwc'}
    expected |= {name + '.zwc' for name in originals if name.endswith(('.zsh', '.zsh-theme')) or name.endswith('/zshrc')}
    if set(actual) != expected:
        raise ValueError('Exact native cache/source pairs required')
    proof = root / 'docs/validation/2026-10-07-alpine-native-profile-compile-01/compilation.json'
    generator = proof.with_name('prepare_alpine_profile.py')
    if proof.is_symlink() or generator.is_symlink() or json.loads(proof.read_text()) != record \
            or digest(generator) != record['generator_sha256']:
        raise ValueError('Actual compilation provenance differs')
    return [artifact, provenance, source, proof, generator, root / 'tools/alpine_profile_inputs.py']
