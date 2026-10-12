"""Require the Android host binary and its full Rust/C source inventory to match."""
import hashlib
import json
from pathlib import Path
try:
    from tools.android_elf import verify_android_elf
except ModuleNotFoundError:
    from android_elf import verify_android_elf


def checked_inputs(root):
    root = Path(root)
    library = root / 'build/native/arm64-v8a/libloopy_wayland.so'
    if not library.exists() and not library.is_symlink(): return []
    receipt = library.with_suffix('.receipt.json')
    crate = root / 'native/wayland-host'
    sources = [crate / name for name in ('Cargo.toml', 'Cargo.lock', 'build.rs')]
    sources.extend((root / 'tools/build_native.py', root / 'tools/android_elf.py'))
    sources.extend(sorted(path for path in (crate / 'src').glob('*') if path.is_file() or path.is_symlink()))
    paths = [library, receipt, root / 'tools/wayland_host_inputs.py', *sources]
    def digest(path):
        if (path.is_symlink() or not path.is_file() or path.resolve() != root.resolve() / path.relative_to(root)
                or path.stat().st_size > 16 * 1024**2):
            raise ValueError('Regular bounded native host input required: ' + str(path.relative_to(root)))
        with path.open('rb') as data: return hashlib.file_digest(data, 'sha256').hexdigest()
    hashes = {str(path.relative_to(root)): digest(path) for path in paths}
    record = json.loads(receipt.read_text())
    if (record.get('target') != 'aarch64-linux-android' or record.get('min_sdk') != 28
            or record.get('ndk') != '27.1.12297006' or record.get('sha256') != hashes[str(library.relative_to(root))]
            or record.get('sources_sha256') != {str(path.relative_to(root)): hashes[str(path.relative_to(root))] for path in sources}):
        raise ValueError('Native host changed; rebuild the matching Android compositor')
    verify_android_elf(library.read_bytes())
    return sorted(set(paths))
