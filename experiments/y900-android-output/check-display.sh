#!/bin/bash
set -euo pipefail
cd "$XDG_RUNTIME_DIR"
trap 'echo "$LINENO" > failed-line' ERR
trap "hyprctl dispatch 'hl.dsp.exit()'" EXIT
for ((i=0; i<40; i++)); do
    hyprctl -j layers > layers.json
    if grep -q omarchy-bar layers.json && grep -q omarchy-background layers.json; then break; fi
    sleep .25
done
hyprctl -j monitors > monitors.json
read -r compositor < "hypr/$HYPRLAND_INSTANCE_SIGNATURE/hyprland.lock"
[[ $compositor =~ ^[0-9]+$ ]]
grep -Fq libaquamarine-y900-surf-01.so.13 "/proc/$compositor/maps"
{ readlink /proc/"$compositor"/fd/* || :; } | grep -oE '^(/dev/kgsl-3d0|/dmabuf:)' > gpu-fds
case $OMAROID_LAB in
    ime)
        /run/ao/ime > ime.log &
        for ((i=0;i<100;i++)); do grep -q 'READY ime' ime.log && break; sleep .05; done
        grep -q 'READY ime' ime.log
        /run/ao/ime-check > probe.log
        exit 0 ;;
    game|game-shm)
        args=(--test)
        if [[ $OMAROID_LAB == game-shm ]]; then args+=(--shm); fi
        /run/ao/game "${args[@]}" | tee probe.log
        exit 0 ;;
    player)
        timeout -k 2 24 bash /run/ao/apps.sh player > chromium.log 2>&1 &
        child=$!
        for ((i=0;i<80;i++)); do
            kill -0 "$child"
            hyprctl -j activewindow > active.json
            if grep -Fq 'Player08 - 60 displayed' active.json; then
                sleep .4
                hyprctl dispatch 'hl.dsp.window.close()'
                wait "$child"
                touch chromium-ok
                exit 0
            fi
            if grep -Fq 'Player08 - failed' active.json; then break; fi
            sleep .2
        done
        false ;;
    shortcut)
        printf '%s\n' '<!doctype html><title>Opening</title><body style="background:#00aa77"><script>setTimeout(()=>{document.body.style.background="#ed7733";document.title="Shortcut OK"},1000)</script>' > shortcut.html
        touch first
        for ((i=0;i<50;i++)); do
            hyprctl -j activewindow > active.json
            if grep -Fq 'Shortcut OK' active.json; then
                sleep .4
                hyprctl dispatch 'hl.dsp.window.close()'
                echo 'Super+B confirmed' >probe.log
                exit 0
            fi
            sleep .2
        done
        false ;;
    desktop)
        if [[ ${OMAROID_DEVKIT:-0} == 1 ]]; then
            omaroid-dev > devkit.log
            grep -Fxq DEVKIT08_OK devkit.log
            printf 'DEVKIT08_OK\n'
        fi
        foot --app-id=surface-terminal -e /bin/sh -c 'printf "Surface Lab\n"; sleep 24' >foot.log 2>&1 &
        bash /run/ao/apps.sh code --new-window --no-first-run --disable-background-networking --disable-extensions \
            --disable-sync --disable-updates --disable-telemetry --host-resolver-rules='MAP * ~NOTFOUND' >editor.log 2>&1 &
        for ((i=0;i<60;i++)); do
            hyprctl -j clients > editor.json
            if grep -qi '"class": *"code' editor.json && grep -q 'surface-terminal' editor.json; then break; fi
            sleep .25
        done
        grep -qi '"class": *"code' editor.json
        grep -q 'surface-terminal' editor.json
        hyprctl dispatch "hl.dsp.focus({ workspace = '3' })"
        /run/ao/guest >probe.log
        exit 0 ;;
    audio)
        head -c 192000 /dev/zero | pacat -p --raw --rate=48000 --channels=2 --format=s16le --device=surface_output
        echo 'SLES PCM ok' >probe.log
        /run/ao/guest >>probe.log
        exit 0 ;;
    extend|mirror|switch|refresh)
        if [[ $OMAROID_LAB == extend || $OMAROID_LAB == mirror ]]; then
            for ((i=0;i<70;i++)); do
                hyprctl -j monitors all >dual.json
                if grep -q ANDROID-2 dual.json; then break; fi
                sleep .1
            done
            grep -q ANDROID-2 dual.json
            if [[ $OMAROID_LAB == extend ]]; then
                hyprctl dispatch "hl.dsp.focus({ monitor = 'ANDROID-2' })"
                hyprctl dispatch 'hl.dsp.cursor.move({ x = 1600, y = 350 })'
                hyprctl eval "hl.window_rule({ match = { class = 'org.omaroid.callbackcheck' }, workspace = '2' })"
            fi
        fi
        SURFACE_RESIZE=1 /run/ao/guest >probe.log &
        probe=$!
        for ((i=0;i<50;i++)); do grep -q 'mapped:' probe.log && break; sleep .05; done
        grep -q 'mapped:' probe.log
        if [[ $OMAROID_LAB == extend ]]; then
            hyprctl dispatch "hl.dsp.window.move({ workspace = '2', window = 'class:org.omaroid.callbackcheck' })"
        fi
        sleep .45
        hyprctl -j clients > clients.json
        touch first
        for ((i=0;i<80;i++)); do
            if ! hyprctl -j monitors all >after.json; then sleep .1; continue; fi
            if [[ $OMAROID_LAB == switch ]]; then
                if grep -Eq '"width": *2560' after.json; then break; fi
            elif [[ $OMAROID_LAB == refresh ]]; then
                if grep -Eq '"refreshRate": *144' after.json; then break; fi
            elif ! grep -q ANDROID-2 after.json; then break; fi
            sleep .1
        done
        grep -q ANDROID-1 after.json
        hyprctl dispatch "hl.dsp.focus({ monitor = 'ANDROID-1' })"
        if [[ $OMAROID_LAB == extend ]]; then hyprctl dispatch "hl.dsp.focus({ workspace = '2' })"; fi
        hyprctl -j clients > restored.json
        wait "$probe"
        exit 0 ;;
esac
if [[ -n ${OMAROID_CLIP:-} ]]; then
    bash /run/ao/check-browser.sh
    exit 0
fi
if [[ $OMAROID_MOTION == 1 ]]; then
    read -r host < host.pid
    if [[ $OMAROID_PARTIAL == 1 ]]; then export SURFACE_PARTIAL=1; fi
    if [[ $OMAROID_INPUT == 1 ]]; then export SURFACE_INPUT=1; fi
    if [[ $OMAROID_LAB == mouse || $OMAROID_LAB == free ]]; then export SURFACE_MOUSE=1; fi
    if [[ $OMAROID_LAB == mouse ]]; then export SURFACE_LOCK=1; fi
    if [[ $OMAROID_LAB == pad ]]; then export SURFACE_PAD=1; fi
    SURFACE_COMPOSITOR=$compositor SURFACE_HOST=$host /run/ao/guest > probe.log
    exit 0
fi
if (( OMAROID_SOAK > 0 )); then
    read -r presenter < host.pid
    for ((n=1;n<=OMAROID_SOAK;n++)); do
        OMAROID_PROBE_PARTIAL=1 /run/ao/guest > probe.log
        grep -q 'frame.done=123 callback-only=120' probe.log
        if [[ -n ${PULSE_SERVER:-} ]] && (( n % 8 == 0 )); then
            pactl -f json list sinks > "idle-$n.json"
            head -c 192000 /dev/zero | pacat -p --raw --rate=48000 --channels=2 --format=s16le --device=surface_output
        fi
        sleep .3
        printf '%s %s %s\n' "$n" "$(ls -1 /proc/"$compositor"/fd | wc -l)" "$(ls -1 /proc/"$presenter"/fd | wc -l)" >> soak.log
    done
else
    OMAROID_PROBE_PARTIAL=1 /run/ao/guest > probe.log
fi
hyprctl -j cursorpos > cursor.json
if [[ $OMAROID_TEST_DISCONNECT == 1 ]]; then
    trap - EXIT
    touch disconnect
fi
