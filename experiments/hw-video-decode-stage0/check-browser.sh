#!/bin/bash
set -euo pipefail
cd "$XDG_RUNTIME_DIR"
[[ $OMAROID_CLIP =~ ^http://127\.0\.0\.1:[0-9]+/[0-9a-f]{48}/$ ]]
mkdir -m 700 profile
timeout -k 2 25 chromium --ozone-platform=wayland --user-data-dir="$PWD/profile" \
    --no-first-run --disable-dev-shm-usage --disable-background-networking --disable-extensions \
    --disable-sync --disable-component-update --disable-default-apps --disable-translate \
    --host-resolver-rules='MAP * ~NOTFOUND, EXCLUDE 127.0.0.1' --app="$OMAROID_CLIP" > chromium.log 2>&1 &
child=$!
for ((n=0;n<100;n++)); do
    kill -0 "$child" || exit 1
    if hyprctl -j clients | grep -Fq 'Video02 - 50 verified'; then
        touch chromium-ok
        sleep .4
        hyprctl dispatch 'hl.dsp.window.close()'
        wait "$child"
        exit 0
    fi
    sleep .2
done
exit 1
