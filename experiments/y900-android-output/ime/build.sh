#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../.."
base=${Y900_BUILD:-$PWD/build/cpu09}
sys=$base/sys
xml=$sys/usr/share/wayland-protocols
out=${IME_OUTPUT:-$PWD/build/ime07}
ndk=${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/29.0.14206865}
ld=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/ld.lld
mkdir -p "$out"
scan() {
    wayland-scanner client-header "$2" "$out/$1.h"
    wayland-scanner private-code "$2" "$out/$1.c"
}
scan input-method "$base/full/Hyprland-src/protocols/input-method-unstable-v2.xml"
scan text-input "$xml/unstable/text-input/text-input-unstable-v3.xml"
scan xdg-shell "$xml/stable/xdg-shell/xdg-shell.xml"
compile() {
    /usr/bin/clang --target=aarch64-linux-gnu --sysroot="$sys" --ld-path="$ld" -nostdlib -O2 -fPIE -pie \
        -Wall -Wextra -Werror -Wno-unused-parameter -I"$out" "$here/$1.c" "${@:2}" \
        "$sys/usr/lib/Scrt1.o" -L"$sys/usr/lib" -lwayland-client -lc -o "$out/$1"
}
compile ime "$out/input-method.c"
compile ime-check "$out/text-input.c" "$out/xdg-shell.c"
