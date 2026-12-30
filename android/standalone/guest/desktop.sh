#!/bin/bash
set -eu
cd "$XDG_RUNTIME_DIR"
if [[ -z $OMAROID_CHECK ]]; then
    cd "$HOME"
    foot /bin/bash &
    for ((n=0;n<150;n++)); do
        if [[ -S $XDG_RUNTIME_DIR/ao-ime && -S $PULSE_RUNTIME_PATH/native ]] && hyprctl -j clients | grep -q '"class": *"foot"' &&
           hyprctl -j layers > "$XDG_RUNTIME_DIR/layers" && grep -Fq omarchy-bar "$XDG_RUNTIME_DIR/layers" && grep -Fq omarchy-background "$XDG_RUNTIME_DIR/layers"; then
            touch "$XDG_RUNTIME_DIR/ready"
            break
        fi
        sleep .1
    done
    exit 0
fi
exec >check.log 2>&1
trap 'hyprctl dispatch "hl.dsp.exit()"' EXIT
hyprctl -j monitors >monitors
grep -Fq ANDROID-1 monitors
foot --app-id=solo-terminal /bin/bash -c 'echo terminal; sleep 40' &
for ((n=0;n<35;n++)); do
    hyprctl -j clients >clients
    hyprctl -j layers >layers
    if grep -Fq solo-terminal clients && grep -Fq omarchy-bar layers && grep -Fq omarchy-background layers && [[ -S ao-ime ]]; then break; fi
    sleep .1
done
grep -F namespace layers || :
ls -l ao-ime || :
grep -F solo-terminal clients
grep -F omarchy-bar layers
grep -F omarchy-background layers
test -S ao-ime
echo OMAROID_SHELL_OK
if [[ $OMAROID_CHECK == editor ]]; then
    mkdir -p "$HOME/.config/Code/User"
    printf '%s\n' '{"workbench.startupEditor":"none","telemetry.telemetryLevel":"off","workbench.welcomePage.walkthroughs.openOnInstall":false}' > "$HOME/.config/Code/User/settings.json"
    touch "$HOME/omaroid-test.txt"
    code --disable-extensions --skip-welcome --skip-release-notes "$HOME/omaroid-test.txt" >editor.log 2>&1 &
    for ((n=0;n<160;n++)); do
        if hyprctl -j activewindow | grep -Fq 'omaroid-test.txt'; then
            touch editor-ready
            break
        fi
        sleep .25
    done
    tail -12 editor.log
    hyprctl -j activewindow | grep -E '"(class|title)"'
    test -f editor-ready
    for ((n=0;n<80;n++)); do
        if grep -Fxq omaroid "$HOME/omaroid-test.txt"; then break; fi
        sleep .25
    done
    grep -Fx omaroid "$HOME/omaroid-test.txt"
    echo EDITOR_SAVE_OK
elif [[ $OMAROID_CHECK == build ]]; then
    python3 -c 'import subprocess,time; t=time.monotonic_ns(); subprocess.run(["omaroid-dev"],check=True); print("BUILD_NS",time.monotonic_ns()-t)' >build.log 2>&1 || { tail -18 build.log; exit 1; }
    grep '^BUILD_NS ' build.log
    grep -F '4 fixtures passed' build.log
    grep -Fx DEVKIT08_OK build.log
elif [[ $OMAROID_CHECK == audio ]]; then
    [[ $(omarchy-proot-audio volume 70) == '70 0 1' ]]
    [[ $(omarchy-proot-audio mute-toggle) == '70 1 1' ]]
    [[ $(omarchy-proot-audio mute-toggle) == '70 0 1' ]]
    for n in 1 2; do
        python3 -c 'import sys; sys.stdout.buffer.write(bytes([0,1,0,1,0,255,0,255])*12000)' | pacat --playback --raw --rate=48000 --format=s16le --channels=2
        sleep 3
        pactl list short sinks | grep -F SUSPENDED
    done
    echo AUDIO_OK
elif [[ $OMAROID_CHECK == motion || $OMAROID_CHECK == input ]]; then
    read -r compositor < "hypr/$HYPRLAND_INSTANCE_SIGNATURE/hyprland.lock"
    grep -Fq libaquamarine-y900-surf-01.so.13 "/proc/$compositor/maps"
    hyprctl dispatch "hl.dsp.focus({ workspace = '3' })"
    if [[ $OMAROID_CHECK == input ]]; then export SURFACE_INPUT=1; fi
    SURFACE_COMPOSITOR=$compositor SURFACE_HOST=self /run/ao/guest >motion.log || { echo "motion failed: $?"; exit 1; }
    grep '^MOTION ' motion.log
elif [[ $OMAROID_CHECK == ime ]]; then
    hyprctl dispatch "hl.dsp.focus({ workspace = '3' })"
    /run/ao/ime-check
elif [[ $OMAROID_CHECK == game ]]; then
    /run/ao/game --test
else
    hyprctl dispatch "hl.dsp.focus({ workspace = '3' })"
    OMAROID_PROBE_PARTIAL=1 /run/ao/guest
fi
printf '%s' "$OMAROID_CHECK" >passed
