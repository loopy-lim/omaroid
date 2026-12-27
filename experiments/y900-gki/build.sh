#!/usr/bin/env bash
set -euo pipefail
here=$(dirname "$(realpath "$0")")
archive=$(realpath "${1:?expected pinned SM8750 kernel tar.gz}")
llvm=${ANDROID_NDK_ROOT:?expected NDK 28.2.13676358}/toolchains/llvm/prebuilt/linux-x86_64/bin
printf '%s  %s\n' a35051dafa88aa7de7230b55b1ca04d7d6e222ecb6b6ed7362452360594e450e "$archive" | sha256sum -c -
mkdir "${2:?expected new working directory}"
work=$(realpath "$2")
mkdir "$work/linux" "$work/tmp"
export TMPDIR="$work/tmp" KBUILD_BUILD_TIMESTAMP='2025-11-09 00:00:00 UTC' KBUILD_BUILD_USER=omaroid KBUILD_BUILD_HOST=lab
tar -xzf "$archive" --strip-components=1 -C "$work/linux"
cd "$work/linux"
patch -p1 -F0 < "$here/host-const.patch"
patch -p1 -F0 < "$here/ptrace-wait.patch"
args=(O="$work/gki" ARCH=arm64 LLVM="$llvm/" HOSTCC=/usr/bin/clang HOSTCXX=/usr/bin/clang++)
make "${args[@]}" gki_defconfig
make "${args[@]}" -j"${JOBS:-8}" Image
sha256sum "$work/gki/.config" "$work/gki/arch/arm64/boot/Image"
