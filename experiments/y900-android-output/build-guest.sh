#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
base=${Y900_BUILD:-$PWD/build/cpu09}
sys=$base/sys
cpp=$sys/usr/aarch64-linux-gnu/include/c++/15
deps=${HYPR_DEPS:-$(realpath build/verified-setup.*/deps/usr)}
ndk=${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/29.0.14206865}
out=${OUTPUT:-$PWD/build/android09}
mkdir -p "$out"
aq=$(mktemp -d "$out/src.XXXXXX")/aquamarine
python3 -B "$here/prepare.py" "$base/idle/aquamarine" "$aq"
export CXX="/usr/bin/clang++ --target=aarch64-linux-gnu --sysroot=$sys -nostdinc++ -isystem $cpp -isystem $cpp/aarch64-linux-gnu -isystem $sys/usr/include/libdrm -isystem $sys/usr/include/pixman-1 -isystem $deps/include -I$aq/include -I$aq/src -I$aq/src/include -I$base/idle-arm/protocols -I$base/idle-arm -std=gnu++26 -Wno-unused-value -fPIC -O3 -DAQUAMARINE_HAS_LIBINPUT_PLUGINS -Daquamarine_EXPORTS"
export aq
mkdir "$aq/obj"
find "$aq/src" "$base/idle-arm/protocols" -name '*.cpp' -print0 | xargs -0 -n1 -P10 bash -ec 'obj=$aq/obj/${0//\//_}.o; $CXX -DAQUAMARINE_VERSION=\"0.14.0\" -DNDEBUG -c "$0" -o "$obj"'
ld=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/ld.lld
link="--ld-path=$ld -nostdlib -L$sys/usr/lib -lstdc++ -lm -l:libgcc_s.so.1 -lc"
name=libaquamarine-y900-surf-01.so.13
$CXX -shared -Wl,-soname,$name,-z,defs,-z,relro,-z,now "$aq/obj"/*.o -lEGL -lOpenGL -lvulkan -lGLESv2 -lseat -linput -lwayland-client -lhyprutils -lpixman-1 -ldrm -lgbm -ludev -ldisplay-info $link -o "$out/$name"
python3 -B "$here/build_monitor.py" "$base/full" "$out" "$name"
chmod 700 "$out/Hyprland"
readelf -d "$out/Hyprland" | grep -F "Shared library: [$name]"
$CXX "$here/test_guest.cpp" "$sys/usr/lib/Scrt1.o" -L"$out" -l:$name -lhyprutils -lpixman-1 $link -o "$out/test_guest"
qemu-aarch64-static -L "$sys" -E LD_LIBRARY_PATH="$out:/usr/lib" "$out/test_guest"
xml=$sys/usr/share/wayland-protocols/stable/xdg-shell/xdg-shell.xml
relative=$sys/usr/share/wayland-protocols/unstable/relative-pointer/relative-pointer-unstable-v1.xml
constraints=$sys/usr/share/wayland-protocols/unstable/pointer-constraints/pointer-constraints-unstable-v1.xml
wayland-scanner client-header "$constraints" "$out/constraints.h"
wayland-scanner private-code "$constraints" "$out/constraints.c"
wayland-scanner client-header "$relative" "$out/relative.h"
wayland-scanner private-code "$relative" "$out/relative.c"
wayland-scanner client-header "$xml" "$out/xdg-shell.h"
wayland-scanner private-code "$xml" "$out/xdg-shell.c"
/usr/bin/clang --target=aarch64-linux-gnu --sysroot="$sys" --ld-path="$ld" -nostdlib -O3 -fPIE -pie -I"$out" \
    -DOMAROID_MOTION native/omarchy/y900/probe_last_frame.c "$here/motion.c" "$here/keys.c" "$out/constraints.c" "$out/relative.c" "$out/xdg-shell.c" "$sys/usr/lib/Scrt1.o" -L"$sys/usr/lib" -lwayland-client -lc -o "$out/guest"
