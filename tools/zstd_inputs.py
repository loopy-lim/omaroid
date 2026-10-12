"""Only source-matched Android Zstandard decoders enter an APK."""
import hashlib
import json
from pathlib import Path
try:
    from tools.android_elf import verify_android_elf
except ModuleNotFoundError:
    from android_elf import verify_android_elf

SOURCES = ("third_party/zstd.lock.json", "native/omarchy/zstd_stream_jni.c",
           "android/src/dev/loopy/desktop/ZstdInputStream.java", "tools/build_zstd_android.py",
           "tools/zstd_inputs.py", "tools/android_elf.py")


def digest(path):
    with path.open("rb") as stream: return hashlib.file_digest(stream, "sha256").hexdigest()


def safe_file(root, path, maximum):
    for cursor in (path, *path.parents):
        if cursor == root: break
        if cursor.is_symlink(): raise ValueError("Zstandard input is a symlink")
    if not path.is_file() or not 0 < path.stat().st_size <= maximum:
        raise ValueError("Zstandard input missing, empty or oversized")


def checked_inputs(root):
    root = Path(root)
    artifact = root / "build/native/arm64-v8a/libloopy_zstd.so"
    if not artifact.exists() and not artifact.is_symlink(): return None, []
    receipt = artifact.with_suffix(".receipt.json")
    license_path = artifact.with_name("ZSTD-LICENSE.txt")
    sources = [root / name for name in SOURCES]
    paths = [artifact, receipt, license_path, *sources]
    for path in paths: safe_file(root, path, 16 * 1024 * 1024)
    verify_android_elf(artifact.read_bytes())
    data = json.loads(receipt.read_text())
    if data.get("schema_version") != 1: raise ValueError("Zstandard receipt schema mismatch")
    expected = {"path": str(artifact.relative_to(root)), "bytes": artifact.stat().st_size,
                "sha256": digest(artifact)}
    if data.get("artifact") != expected: raise ValueError("Zstandard decoder hash mismatch")
    if data.get("license") != {"path": str(license_path.relative_to(root)), "sha256": digest(license_path)}:
        raise ValueError("Zstandard license hash mismatch")
    for source in sources:
        if data.get("inputs", {}).get(str(source.relative_to(root))) != digest(source):
            raise ValueError("Zstandard source changed; rebuild decoder")
    lock = json.loads(sources[0].read_text())
    if data.get("lock") != lock or lock.get("android_api") != 28 or lock.get("architecture") != "aarch64" \
            or lock.get("decoder_window_log_max") != 27 or lock.get("decoded_bytes_max") != 17179869184:
        raise ValueError("Zstandard lock or decoder budget mismatch")
    return artifact, paths
