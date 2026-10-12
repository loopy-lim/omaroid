"""Source and ELF identity gate for the no-replace cache publication JNI."""
import hashlib
import json
from pathlib import Path
try:
    from tools.android_elf import verify_android_elf
except ModuleNotFoundError:
    from android_elf import verify_android_elf

CACHE_SOURCES = ('native/files/cache_move_jni.c', 'android/src/dev/loopy/desktop/CacheFilePublisher.java',
                 'android/src/dev/loopy/desktop/HomeFilePublisher.java',
                 'android/src/dev/loopy/desktop/OmarchyNativeUpdate.java',
                 'tools/build_cache_files_android.py', 'tools/cache_files_inputs.py', 'tools/android_elf.py')


def digest(path):
    with path.open('rb') as source: return hashlib.file_digest(source, 'sha256').hexdigest()


def candidate_directory(root, candidate):
    root = Path(root).absolute()
    path = Path(candidate)
    path = path if path.is_absolute() else root / path
    if path.parent != root / 'build' or not path.name.startswith('cache-files-') \
            or path.name == 'cache-files-' or path.resolve() != root.resolve() / path.relative_to(root):
        raise ValueError('Separate unredirected build/cache-files-* candidate required')
    return path


def checked_inputs(root, candidate=None):
    root = Path(root).absolute()
    artifact = (candidate_directory(root, candidate) / 'libloopy_files.so' if candidate is not None
                else root / 'build/native/arm64-v8a/libloopy_files.so')
    if not artifact.exists() and not artifact.is_symlink():
        if candidate is not None or (root / 'android/assets/arch-profile.tar.gz').exists():
            raise ValueError('Arch cache publication JNI is missing')
        return None, []
    receipt = artifact.with_suffix('.receipt.json'); sources = [root / n for n in CACHE_SOURCES]
    paths = [artifact, receipt, *sources]
    for path in paths:
        if path.is_symlink() or path.resolve() != root.resolve() / path.relative_to(root) or not path.is_file() \
                or not 0 < path.stat().st_size <= 16 * 1024**2:
            raise ValueError('Regular bounded cache publication input required')
    record = json.loads(receipt.read_text()); verify_android_elf(artifact.read_bytes())
    if record.get('schema') != 1 or record.get('ndk') != '27.1.12297006' or record.get('min_sdk') != 28 \
            or record.get('sha256') != digest(artifact) or record.get('bytes') != artifact.stat().st_size:
        raise ValueError('Cache publication JNI identity mismatch')
    if record.get('inputs') != {str(p.relative_to(root)): digest(p) for p in sources}:
        raise ValueError('Cache publication source changed; rebuild the matched JNI')
    return artifact, paths
