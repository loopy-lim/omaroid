#!/usr/bin/env python3
"""Compile the small runtime supervisor with an installed Android NDK."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
from android_elf import verify_android_elf

ROOT = Path(__file__).resolve().parents[1]
LINK_FLAGS = ("-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384")


def source_hashes():
    return {relative: hashlib.sha256((ROOT / relative).read_bytes()).hexdigest()
            for relative in ("native/runtime-launcher.c", "tools/build_runtime_launcher.py",
                             "tools/android_elf.py")}


def main():
    sdk = Path(os.environ.get("ANDROID_SDK_ROOT", Path.home() / "Library/Android/sdk"))
    configured = os.environ.get("ANDROID_NDK_HOME")
    candidates = [Path(configured)] if configured else sorted((sdk / "ndk").glob("*"), reverse=True)
    compilers = [ndk / "toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang" for ndk in candidates]
    compiler = next((path for path in compilers if path.is_file()), None)
    if compiler is None:
        print("오류: Android NDK의 ARM64 clang을 찾지 못했습니다. ANDROID_NDK_HOME을 NDK 루트로 지정하세요.", file=sys.stderr)
        return 2
    source = ROOT / "native/runtime-launcher.c"
    inputs = source_hashes()
    output = ROOT / "build/native/arm64-v8a/libloopy_runtime.so"
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(".tmp")
    command = [str(compiler), "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie",
               *LINK_FLAGS, str(source), "-o", str(temporary)]
    subprocess.run(command, check=True)
    data = temporary.read_bytes()
    elf = verify_android_elf(data)
    try:
        unchanged = source_hashes() == inputs
    except OSError as error:
        raise RuntimeError("Source changed during runtime launcher build") from error
    if not unchanged:
        raise RuntimeError("Source changed during runtime launcher build")
    receipt = {"compiler": str(compiler), "api": 28, "abi": "arm64-v8a",
               "command": command, "inputs": inputs, "link_flags": list(LINK_FLAGS), "elf": elf,
               "source_sha256": inputs["native/runtime-launcher.c"],
               "binary_sha256": hashlib.sha256(data).hexdigest()}
    temporary.replace(output)
    (ROOT / "build/native/runtime-launcher-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print("Built runtime supervisor: " + str(output))
    return 0


if __name__ == "__main__":
    sys.exit(main())
