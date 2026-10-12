#!/usr/bin/env python3
"""Build the pinned Wayland server and Android EGL/GLES compositor with CPU fallback."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from android_elf import verify_android_elf

ROOT = Path(__file__).resolve().parents[1]
NDK_VERSION = "27.1.12297006"
TARGET = "aarch64-linux-android"
LINK_FLAGS = ("-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384")


def source_hashes():
    crate = ROOT / "native/wayland-host"
    sources = [crate / "Cargo.toml", crate / "Cargo.lock", crate / "build.rs",
               ROOT / "tools/build_native.py", ROOT / "tools/android_elf.py"]
    sources += sorted(path for path in (crate / "src").glob("*") if path.is_file())
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in sources}

def build(ndk):
    properties = ndk / "source.properties"
    if not properties.is_file() or f"Pkg.Revision = {NDK_VERSION}" not in properties.read_text():
        raise RuntimeError(f"Expected pinned Android NDK {NDK_VERSION}: {ndk}")
    compiler = ndk / "toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang"
    if not compiler.is_file():
        raise RuntimeError(f"Android NDK compiler missing: {compiler}")
    cargo = shutil.which("cargo")
    if not cargo:
        raise RuntimeError("Rust cargo is unavailable")
    inputs = source_hashes()
    target_dir = ROOT / "build/native-target"
    env = os.environ.copy()
    env.update({"CARGO_HOME": str(ROOT / "build/cargo-home"), "CARGO_TARGET_DIR": str(target_dir),
                "CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER": str(compiler),
                "CC_aarch64_linux_android": str(compiler),
                "AR_aarch64_linux_android": str(compiler.parent / "llvm-ar"),
                # Cargo's encoded flags take precedence over inherited RUSTFLAGS.
                "CARGO_ENCODED_RUSTFLAGS": "\x1f".join(
                    value for flag in LINK_FLAGS for value in ("-C", "link-arg=" + flag))})
    command = [cargo, "build", "--locked", "--release", "--target", TARGET,
               "--manifest-path", str(ROOT / "native/wayland-host/Cargo.toml")]
    subprocess.run(command, cwd=ROOT, env=env, check=True)
    output = ROOT / "build/native/arm64-v8a/libloopy_wayland.so"
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(".so.tmp")
    shutil.copyfile(target_dir / TARGET / "release/libloopy_wayland.so", temporary)
    data = temporary.read_bytes()
    elf = verify_android_elf(data)
    receipt = {"target": TARGET, "min_sdk": 28, "ndk": NDK_VERSION, "command": command,
               "rustc": subprocess.check_output(["rustc", "--version"], text=True).strip(),
               "output": str(output.relative_to(ROOT)), "sha256": hashlib.sha256(data).hexdigest(),
               "link_flags": list(LINK_FLAGS), "elf": elf,
               "dependencies": {"wayland-server": "0.31.14", "wayland-protocols": "0.32.13"},
               "backend": "Rust Wayland; Android EGL/GLES2 scene composition with CPU fallback; guest wl_shm/pixman"}
    try:
        unchanged = source_hashes() == inputs
    except OSError as error:
        raise RuntimeError("Source changed during native build") from error
    if not unchanged:
        raise RuntimeError("Source changed during native build")
    receipt["sources_sha256"] = inputs
    os.replace(temporary, output)
    output.with_suffix(".receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(output)
    return output

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path, default=Path.home() / "Library/Android/sdk/ndk" / NDK_VERSION)
    args = parser.parse_args()
    build(args.ndk)
