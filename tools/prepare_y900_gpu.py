"""Prepare the Y900 release GPU pair separately from the SHM-only reference VM."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

from tools.build_hyprland_rootless import DEPENDENCIES
from tools.build_omarchy_graphics import extract_source
from tools.prepare_omarchy import download, verify_file

ROOT = Path(__file__).resolve().parents[1]
RELEASE = 'c189d33bf34a7a50fad3ff46bbd97e5c29b48910'
PROJECTS = {
    'aquamarine': ('a79fb21b2e2a82dd061a6d071802bcf38bd5c383', 100895,
                   '1038ad1a0d28755f63d7b3689210d10e8a0cf745e74ff1430c515cec1d9c6f63',
                   '0001-wayland-carry-proven-Android-KGSL-buffer-pipeline.patch', 180886,
                   '86ff2be2254760fde311d3adf0e0a416028922fe51b9004dd00e5ea93042196e'),
    'Hyprland': ('5c9377c15f85c50648f35ca5a213754f95b93ca0', 50808418,
                 '3ded4d8a89d1b9bfd47ba0b5851620dbc5722a48bd669baf032a126fcd382dfa',
                 '0001-render-carry-proven-Android-KGSL-presentation-path.patch', 22538,
                 '7e295ff2fe4bbdb8c6d8823323d4383ef27e29c23b12209b499b7c86677cc582'),
}


def artifact(path, url, size, digest, fetch):
    if fetch and not path.exists() and not path.is_symlink():
        download(url, path, maximum=size, size=size, sha256=digest)
    verify_file(path, digest, size)
    return path


def unpack(cache, target, repo, commit, size, digest, fetch):
    project = repo.split('/')[1]
    archive = artifact(cache / f'{project.lower()}-{commit}.tar.gz',
                       f'https://codeload.github.com/{repo}/tar.gz/{commit}', size, digest, fetch)
    target.parent.mkdir(parents=True, exist_ok=True)
    extract_source(archive, target, commit, project=project)


def apply_patch(source, patch):
    subprocess.run(['patch', '-p1', '-F0', '--batch', '--forward', '-s', '-i', str(patch.resolve())],
                   cwd=source, check=True, timeout=30)


def prepare(cache, output, fetch=False, damage=False, idle=False):
    if output.exists() or output.is_symlink():
        raise ValueError('Refusing to replace GPU sources')
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        stage = Path(tmp) / 'gpu'
        stage.mkdir()
        for project, (commit, size, digest, name, length, patch_sha) in PROJECTS.items():
            unpack(cache, stage / project, 'hyprwm/' + project, commit, size, digest, fetch)
            url = f'https://raw.githubusercontent.com/BlackFireAlex/omarchy-android/{RELEASE}/patches/{project.lower()}/{name}'
            patch = artifact(cache / name, url, length, patch_sha, fetch)
            apply_patch(stage / project, patch)
        patches = {}
        if damage or idle:
            changes = [
                ('aquamarine', 'presentation.patch', '9aa822c549ebe612ea1c514a762c31a1c717fcb4485c2837f450d93df0f868be'),
                ('Hyprland', 'render-failure.patch', '4e4cdea0a6e669b766509f2013f292cb6ae0e3a44dff4b272a48875b3d7207de'),
                ('Hyprland', 'rendered-buffer.patch', '8bc86ff7aeaec34db346afeb0b6a1dfb3417ce03d1aede77a3da790ab6d98d48'),
            ]
            if idle:
                changes.append(('aquamarine', 'idle-callback.patch', '5641c756340a02284da95957bce16d8523567a774b688ac3c6ea5f71f9bcba75'))
            for project, name, digest in changes:
                patch = ROOT / 'native/omarchy/y900' / name
                verify_file(patch, digest)
                apply_patch(stage / project, patch)
                patches[name] = digest
        metadata = ROOT / 'native/omarchy/patches/hyprland-shm-renderer.json'
        verify_file(metadata, 'ef079fdb30be0789536989f2ea59ec698b0daf8d64e58f315cc8f25d4dcab8f1')
        inputs = json.loads(metadata.read_bytes())['build_inputs']
        if {item['repo'] for item in inputs} != set(DEPENDENCIES):
            raise ValueError('Incomplete Hyprland build inputs')
        for item in inputs:
            unpack(cache, stage / 'Hyprland' / DEPENDENCIES[item['repo']], item['repo'], item['commit'],
                   item['archive_bytes'], item['archive_sha256'], fetch)
        receipt = {'status': 'source-prepared', 'release': RELEASE, 'projects': PROJECTS,
                   'damagePatches': patches,
                   'dependencies': {item['repo']: item['commit'] for item in inputs},
                   'files': {str(p.relative_to(stage)): hashlib.sha256(p.read_bytes()).hexdigest()
                             for p in sorted(stage.rglob('*')) if p.is_file()}}
        (stage / 'sources.json').write_text(json.dumps(receipt, indent=2) + '\n')
        stage.rename(output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cache', type=Path, default=ROOT / 'build/omarchy-sources')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--fetch', action='store_true')
    parser.add_argument('--damage', action='store_true', help='Apply experimental GPU buffer age and partial damage')
    parser.add_argument('--idle', action='store_true', help='Include --damage and omit unchanged GPU buffer attachments')
    args = parser.parse_args()
    prepare(args.cache, args.output, args.fetch, args.damage, args.idle)
