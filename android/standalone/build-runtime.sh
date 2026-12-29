#!/usr/bin/env bash
set -euo pipefail
src=$(cd "${1:?source archive directory}" && pwd)
mkdir "${2:?new output directory}"
cd "$2"
llvm=${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/29.0.14206865}/toolchains/llvm/prebuilt/linux-x86_64/bin
export CC=$llvm/aarch64-linux-android30-clang STRIP=$llvm/llvm-strip OBJCOPY=$llvm/llvm-objcopy OBJDUMP=$llvm/llvm-objdump
export TMPDIR=$PWD
mkdir talloc shmem sys
tar -xf "$src/talloc.tar" -C talloc
tar -xzf "$src/shmem.tar.gz" --strip-components=1 -C shmem
tar -xzf "$src/proot.tar.gz" --strip-components=1
for p in proot-exitkill proot-string-declarations; do patch -p1 -F0 < "$src/$p.patch"; done
cp shmem/shm.h sys/
make -C shmem libandroid-shmem.so CFLAGS='-O2 -fPIC -std=c11 -D_PATH_TMP=\"/data/data/org.omaroid.desktop.lite/cache/\"' LDFLAGS='-Wl,--version-script=exports.txt,-z,max-page-size=16384,-soname,libandroid-shmem.so'
cp shmem/libandroid-shmem.so .
"$CC" -O2 -fPIC -D__STDC_WANT_LIB_EXT1__=1 -Italloc -Italloc/lib/replace -Italloc/bin/default -c talloc/talloc.c -o talloc.o
"$llvm/llvm-ar" rcs libtalloc.a talloc.o
export CFLAGS="-I$PWD/talloc -I$PWD -ffile-prefix-map=$PWD=." PROOT_WITH_LIBANDROID_SHMEM=1 PROOT_UNBUNDLE_LOADER=/
export LDFLAGS="-L$PWD -Wl,-z,max-page-size=16384,-rpath,'\$\$ORIGIN'"
make -C src -j4 HAS_LOADER_32BIT= GIT=false
grep -qx '#define HAVE_SECCOMP_FILTER' src/build.h
grep -qx '#define HAVE_PROCESS_VM' src/build.h
cp src/proot src/loader/loader .
"$STRIP" proot loader libandroid-shmem.so
"$llvm/llvm-readelf" -d proot | grep -F '[$ORIGIN]'
sha256sum proot loader libandroid-shmem.so
