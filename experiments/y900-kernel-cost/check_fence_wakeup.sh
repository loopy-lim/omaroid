#!/usr/bin/env bash
set -euo pipefail
here=$(dirname "$(realpath "$0")")
aq=$(realpath "${1:?expected patched Aquamarine source directory}")
build=$(realpath "${2:?expected matching CMake build directory}")
test -f "$build/libaquamarine.so.13"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
protocols=$(pkg-config --variable=pkgdatadir wayland-protocols)
for name in xdg-shell linux-dmabuf explicit-sync; do
    xml="$protocols/stable/$name/$name.xml"
    if [[ $name == linux-dmabuf ]]; then xml="$protocols/stable/$name/$name-v1.xml"; fi
    if [[ $name == explicit-sync ]]; then
        xml="$protocols/unstable/linux-explicit-synchronization/linux-explicit-synchronization-unstable-v1.xml"
    fi
    wayland-scanner server-header "$xml" "$work/$name.h"
    wayland-scanner private-code "$xml" "$work/$name.c"
    "${CC:-cc}" -c "$work/$name.c" -o "$work/$name.o"
done
libs=$(pkg-config --cflags --libs wayland-client wayland-server hyprutils libdrm pixman-1)
read -ra flags <<< "$libs"
"${CXX:-c++}" -std=c++23 -fno-access-control -I"$aq/include" -I"$aq/protocols" -I"$work" \
    "$here/fence_wakeup.cpp" "$here/../../native/omarchy/y900/wayland_fixture.cpp" "$work/xdg-shell.o" "$work/linux-dmabuf.o" "$work/explicit-sync.o" \
    -L"$build" -laquamarine "${flags[@]}" -o "$work/probe"
for mode in late error explicit; do
    LD_LIBRARY_PATH="$build${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" timeout 8 "$work/probe" "$mode"
done
