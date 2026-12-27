#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
archive=$(realpath "$1")
mkdir "$2"
work=$(realpath "$2")
export TMPDIR="$work"
printf '%s  %s\n' 428c7f9dbb3178bf58956dfbb28449582193f45d2a2bec48851731fe56b525bf "$archive" | sha256sum -c -
tar -xzf "$archive" --strip-components=1 -C "$work"
cd "$work"
patch -p1 < "$here/../../termux/proot-exitkill.patch"
patch -p1 < "$here/../../termux/proot-string-declarations.patch"
sed -i '/^#    ifndef SYS_SECCOMP$/i#    include <signal.h>' src/compat.h
build() {
    make -C src -j4 CC=/usr/bin/gcc HAS_LOADER_32BIT= \
        LOADER_CFLAGS='-fPIC -ffreestanding -fno-jump-tables -fno-asynchronous-unwind-tables'
}
build
cp src/proot baseline
patch -p1 < "$here/fast-paths.patch"
build
python3 -B "$here/verify.py" baseline src/proot
