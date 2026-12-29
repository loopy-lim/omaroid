#!/bin/sh
set -eu
kit=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P)
export PATH="$kit/usr/bin:/usr/bin:/bin"
export LD_LIBRARY_PATH="$kit/usr/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
export CARGO_NET_OFFLINE=true
if [ "$#" -gt 0 ]; then exec "$@"; fi
work=$(mktemp -d "$kit/build.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
export TMPDIR="$work" CARGO_HOME="$work/cargo"
for tool in gcc clang rustc cargo node make; do
    version=$("$tool" --version)
    printf '%s\n' "${version%%
*}"
done
cp -R "$kit/project" "$work/project"
cd "$work/project"
make -j2 check
readelf -h frame-stats | grep 'Machine:.*AArch64'
sha256sum frame-stats
printf '%s\n' DEVKIT08_OK
