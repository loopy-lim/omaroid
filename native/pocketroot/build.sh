#!/usr/bin/env bash
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
target=${1:-host}
out=${2:-$here/out}
mkdir -p "$out"

common_flags=(
    -std=c11
    -O2
    -ffreestanding
    -fno-builtin
    -fno-stack-protector
    -fno-asynchronous-unwind-tables
    -fno-exceptions
    -fno-ident
    -fPIE
    -fvisibility=hidden
    -Wall
    -Wextra
    -Werror
    -nostdlib
    -static-pie
    -Wl,-e,_start
    -Wl,--no-dynamic-linker
    -Wl,-Bsymbolic
    -Wl,--build-id=none
    -Wl,-z,noexecstack
    -Wl,-z,max-page-size=16384
)

verify_elf() {
    local bin=$1
    local readelf_bin=$2
    if "$readelf_bin" -l "$bin" | grep -q 'INTERP'; then
        echo "ERROR: PT_INTERP must not exist in $bin" >&2
        exit 1
    fi
    if "$readelf_bin" -d "$bin" 2>/dev/null | grep -q 'NEEDED'; then
        echo "ERROR: DT_NEEDED must not exist in $bin" >&2
        exit 1
    fi
    if "$readelf_bin" -r "$bin" 2>/dev/null | grep -Eq 'R_X86_64_|R_AARCH64_'; then
        echo "ERROR: dynamic relocations must be zero in $bin" >&2
        "$readelf_bin" -r "$bin" >&2
        exit 1
    fi
}

build_host() {
    local cc=${CC:-clang}
    local bin=$out/pocketroot
    "$cc" "${common_flags[@]}" "$here/trampoline.S" "$here/main.c" -o "$bin"
    strip --strip-unneeded "$bin" 2>/dev/null || true
    verify_elf "$bin" readelf
    echo "built host: $bin ($(wc -c < "$bin") bytes)"
}

build_android() {
    local sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
    local ndk=${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}
    local llvm=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
    local cc=$llvm/aarch64-linux-android30-clang
    local bin=$out/libpocketroot.so
    "$cc" "${common_flags[@]}" -mno-outline-atomics "$here/trampoline.S" "$here/main.c" -o "$bin"
    "$llvm/llvm-strip" --strip-unneeded "$bin"
    verify_elf "$bin" "$llvm/llvm-readelf"
    "$llvm/llvm-readelf" -l "$bin" | grep -q '0x4000'
    echo "built android arm64: $bin ($(wc -c < "$bin") bytes)"
}

case "$target" in
    host) build_host ;;
    android) build_android ;;
    all) build_host; build_android ;;
    *) echo "usage: $0 [host|android|all] [out_dir]" >&2; exit 64 ;;
esac
