#!/usr/bin/env bash
set -euo pipefail
here=$(dirname "$(realpath "$0")")
archive=$(realpath "${1:?expected pinned PRoot tar.gz}")
repo=$(realpath "${2:?expected localdesktop git repository}")
llvm=${ANDROID_NDK_ROOT:?expected NDK 28.2.13676358}/toolchains/llvm/prebuilt/linux-x86_64/bin
printf '%s  %s\n' 428c7f9dbb3178bf58956dfbb28449582193f45d2a2bec48851731fe56b525bf "$archive" | sha256sum -c -
tree=e6a8b580a3376e842cca2e44327a99498d7fb6dc:patches/build-proot-android/build/talloc-2.4.3
test "$(git -C "$repo" rev-parse "$tree")" = cbf8656981807ff2979113c19f20dbdfbfee9e62
mkdir "${3:?expected new working directory}"
cd "$3"
export TMPDIR=$PWD CC=$llvm/aarch64-linux-android35-clang STRIP=$llvm/llvm-strip OBJCOPY=$llvm/llvm-objcopy OBJDUMP=$llvm/llvm-objdump
tar -xzf "$archive" --strip-components=1
for patch in "$here"/../../termux/{proot-exitkill,proot-string-declarations}.patch "$here/fast-paths.patch"; do
    patch -p1 -F0 < "$patch"
done
mkdir talloc
git -C "$repo" archive "$tree" talloc.c talloc.h lib/replace bin/default/config.h | tar -xf - -C talloc
"$CC" -O2 -fPIC -D__STDC_WANT_LIB_EXT1__=1 -Italloc -Italloc/lib/replace -Italloc/bin/default \
    -c talloc/talloc.c -o talloc.o
"$llvm/llvm-ar" rcs libtalloc.a talloc.o
"$CC" -O2 -Wall -Wextra -Werror -c "$here/count-lstat.c" -o count-lstat.o
export CFLAGS="-I$PWD/talloc" LDFLAGS="-L$PWD -static -Wl,--wrap=lstat $PWD/count-lstat.o" PROOT_UNBUNDLE_LOADER=/
make -C src -j4 HAS_LOADER_32BIT= GIT=false
grep -qx '#define HAVE_SECCOMP_FILTER' src/build.h
grep -qx '#define HAVE_PROCESS_VM' src/build.h
sha256sum src/proot src/loader/loader
