#!/usr/bin/env bash
set -euo pipefail
here=$(dirname "$(realpath "$0")")
src=$(realpath "${1:?expected prepared GPU pair}")
build=$(realpath "${2:?expected matching Aquamarine build directory}")
mode=${3:?expected damage or idle}
test -f "$build/libaquamarine.so.13"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
protocols=$(pkg-config --variable=pkgdatadir wayland-protocols)
for name in xdg-shell linux-dmabuf; do
    xml="$protocols/stable/$name/$name.xml"
    if [[ $name == linux-dmabuf ]]; then xml="$protocols/stable/$name/$name-v1.xml"; fi
    wayland-scanner server-header "$xml" "$work/$name.h"
    wayland-scanner private-code "$xml" "$work/$name.c"
    "${CC:-cc}" -c "$work/$name.c" -o "$work/$name.o"
done
output="$src/Hyprland/src/output"
awk '/^void CMonitorState::ensureBufferPresent\(\) \{/,/^}/ {if (!/Log::logger->log/) print}' \
    "$output/Monitor.cpp" > "$work/ensure-buffer.inc"
read -ra flags <<< "$(pkg-config --cflags --libs wayland-client wayland-server hyprutils libdrm pixman-1)"
"${CXX:-c++}" -std=c++23 -O2 -fno-access-control -I"$src/aquamarine/include" -I"$src/aquamarine/protocols" \
    -I"$work" -I"$output" "$here/test_idle.cpp" "$here/wayland_fixture.cpp" "$output/DamageRing.cpp" "$work/xdg-shell.o" "$work/linux-dmabuf.o" \
    -L"$build" -laquamarine "${flags[@]}" -o "$work/probe"
LD_LIBRARY_PATH="$build${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" timeout 10 "$work/probe" "$mode"
