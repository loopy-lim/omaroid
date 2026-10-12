#!/usr/bin/env python3
"""Build the production GLES pixel probe; run only on an explicitly selected emulator."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import uuid

ROOT = Path(__file__).resolve().parents[3]

def run(command):
    result = subprocess.run(command, text=True, capture_output=True)
    if result.returncode:
        raise RuntimeError(f"command exited {result.returncode}: {result.stderr or result.stdout}")
    return result.stdout.strip()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial")
    parser.add_argument("--build-only", action="store_true")
    args = parser.parse_args()
    if not args.build_only and not args.serial:
        parser.error("--serial is required unless --build-only is used")
    ndk = Path.home() / "Library/Android/sdk/ndk/27.1.12297006"
    compiler = ndk / "toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang"
    output = ROOT / "build/native/loopy-gles-probe"
    output.parent.mkdir(parents=True, exist_ok=True)
    source = Path(__file__).with_name("gles_probe.c")
    run([str(compiler), "-Wall", "-Wextra", "-Werror", str(source), "-o", str(output),
         "-lEGL", "-lGLESv2", "-landroid"])
    if args.build_only:
        print(output)
        return
    adb = shutil.which("adb") or str(Path.home() / "Library/Android/sdk/platform-tools/adb")
    prefix = [adb, "-s", args.serial]
    if run(prefix + ["shell", "getprop", "ro.kernel.qemu"]) != "1":
        raise RuntimeError("GLES probe is restricted to Android emulators")
    remote = f"/data/local/tmp/loopy-gles-{uuid.uuid4().hex}"
    try:
        run(prefix + ["push", str(output), remote])
        run(prefix + ["shell", "chmod", "700", remote])
        result = run(prefix + ["shell", remote])
        print(json.dumps({"serial": args.serial, "probe": result,
            "scope": "production GLES shader/pbuffer pixels under shell UID; app Surface and physical GPU require separate tests"}, indent=2))
    finally:
        run(prefix + ["shell", "rm", "-f", remote])

if __name__ == "__main__":
    main()
