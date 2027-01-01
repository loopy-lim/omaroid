#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
out=${OUTPUT:-$PWD/build/android09}
video=$PWD/build/video02/dist
player=$PWD/build/player08/dist
(cd "$player" && sha256sum -c SHA256SUMS)
(cd "$video" && sha256sum -c SHA256SUMS)
dest=${1:?pass a new output directory}
mkdir -m 700 "$dest"
work=$(mktemp -d "$out/kit.XXXXXX")
kit=$work/surface-lab
mkdir -m 700 "$kit"
install -m 500 "$out"/{Hyprland,guest} "${IME_OUTPUT:-$PWD/build/ime07}"/{ime,ime-check} "${GAME_OUTPUT:-$PWD/build/game07}/game" "$kit/"
install -m 400 "$out"/{libsurface.so,probe.jar,libaquamarine-y900-surf-01.so.13} "$kit/"
install -m 400 "$here"/{launch.py,lab.py,motion.py,integration.py,desktop.lua,check-display.sh,apps.sh,bus.conf} "$kit/"
install -m 400 "$player"/{player08.py,player08.jar,player08.html,trial08.mp4} "$kit/"
install -m 400 "$here/devkit/setup.py" "$kit/setup-devkit.py"
install -m 500 "$here/devkit/omaroid-dev" "$kit/"
sha256sum "$out/Omaroid-Surface-debug.apk" | cut -d' ' -f1 > "$kit/host.sha256"
chmod 400 "$kit/host.sha256"
install -m 400 "$video"/{video02.jar,libvideo02.so,video02.mp4,browser02.py,check-browser.sh} "$kit/"
(cd "$kit" && sha256sum Hyprland guest ime ime-check game omaroid-dev lib*.so* *.jar *.py *.mp4 *.html desktop.lua *.sh bus.conf host.sha256 > SHA256SUMS)
tar --sort=name --mtime=@0 --numeric-owner --owner=0 --group=0 -C "$work" -czf "$dest/Omaroid-Surface-Lab-arm64.tar.gz" surface-lab
install -m 600 "$out/Omaroid-Surface-debug.apk" "$dest/"
(cd "$dest" && sha256sum Omaroid-Surface-debug.apk Omaroid-Surface-Lab-arm64.tar.gz > SHA256SUMS && sha256sum -c SHA256SUMS)
