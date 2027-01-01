#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
python3 -B -m tools.prepare_y900_gpu --output "$work/src" --damage "$@"
mode=damage
if grep -q '"idle-callback.patch"' "$work/src/sources.json"; then mode=idle; fi
cmake -S "$work/src/aquamarine" -B "$work/build" -DCMAKE_BUILD_TYPE=Release
cmake --build "$work/build" --parallel "${JOBS:-4}"
ctest --test-dir "$work/build" -R '^(attachments|output)$' --no-tests=error --output-on-failure
read -ra flags <<< "$(pkg-config --cflags --libs hyprutils pixman-1 libdrm)"
"${CXX:-c++}" -std=c++23 -I"$work/src/aquamarine/include" native/omarchy/y900/test_presentation.cpp \
    -L"$work/build" -Wl,-rpath,"$work/build" -laquamarine "${flags[@]}" -o "$work/test_presentation"
"$work/test_presentation"
bash native/omarchy/y900/check_idle.sh "$work/src" "$work/build" "$mode"
