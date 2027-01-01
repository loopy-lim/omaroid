#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
out="$PWD/../../build/video02"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
jar="$sdk/platforms/android-35/android.jar"
bin="$sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin"
mkdir -p "$out/classes" "$out/dist" "$out/tmp"
export TMPDIR="$out/tmp"
javac --release 11 -Xlint:all -cp "$jar" -d "$out/classes" CodecFrame.java Video02.java
"$sdk/build-tools/35.0.0/d8" --lib "$jar" --min-api 33 --output "$out/dist/video02.jar" \
    "$out/classes/CodecFrame.class" "$out/classes/Video02.class"
"$bin/aarch64-linux-android33-clang" -std=c11 -Wall -Wextra -Werror -O2 -fPIC -shared \
    -Wl,-z,defs,-z,max-page-size=16384 video02.c -landroid -lEGL -lGLESv2 -o "$out/dist/libvideo02.so"
"$bin/llvm-nm" -D --defined-only "$out/dist/libvideo02.so" | grep 'Java_Video02_'
python3 video02_fixture.py "$out/dist/video02.mp4"
install -m 700 run_video02.sh check-browser.sh browser02.py "$out/dist/"
cd "$out/dist"
sha256sum video02.jar libvideo02.so video02.mp4 run_video02.sh check-browser.sh browser02.py > SHA256SUMS
sha256sum -c SHA256SUMS
printf 'Bundle: %s\n' "$(pwd -P)"
