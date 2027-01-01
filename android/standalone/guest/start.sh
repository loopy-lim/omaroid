#!/bin/bash
set -eu
export OMARCHY_PROOT=1 OMARCHY_GPU_MODE=kgsl OMARCHY_PATH=/usr/share/omarchy
export XDG_SESSION_TYPE=wayland XDG_CURRENT_DESKTOP=Hyprland GSETTINGS_BACKEND=memory
export HYPRLAND_ANDROID_DMABUF=1 HYPRLAND_EGL_NO_MODIFIERS=1 HYPRLAND_EGL_SURFACELESS=1 HYPRLAND_NO_SD_NOTIFY=1 HYPRLAND_NO_SD_VARS=1 HYPRLAND_NO_RT=1
export AQ_ANDROID_DYNAMIC=1 AQ_ANDROID_EXIT_ON_DISCONNECT=1 AQ_NO_KMS_REQUIREMENT=1 AQ_NO_MODIFIERS=1
export QT_QPA_PLATFORM=wayland GDK_BACKEND=wayland MOZ_ENABLE_WAYLAND=1
stack=/opt/omarchy-android
mkdir -m700 "$XDG_RUNTIME_DIR/bin"
install -m711 /usr/bin/hyprland-dialog "$XDG_RUNTIME_DIR/bin/hyprland-dialog"
if [[ -d /opt/omaroid-packages ]]; then
    for tool in pacman sudo; do ln -sf /run/ao/omaroid-packages "$XDG_RUNTIME_DIR/bin/$tool"; done
    ln -sf /run/ao/x11.sh "$XDG_RUNTIME_DIR/bin/omaroid-x11"
    python3 -I /run/ao/omaroid-packages session
fi
export PATH="$XDG_RUNTIME_DIR/bin:$stack/hyprland/bin:/usr/local/bin:/usr/bin:/bin:/run/ao:/opt/omaroid-extras/bin"
export XDG_DATA_DIRS="/run/ao/share:$stack/hyprland/share:/usr/local/share:/usr/share"
export LD_LIBRARY_PATH="/run/ao:$stack/mesa/root/usr/lib:$stack/aquamarine/lib"
source /run/ao/user-env.sh
export MESA_LOADER_DRIVER_OVERRIDE=kgsl LIBGL_DRIVERS_PATH="$stack/mesa/root/usr/lib/dri"
export VK_ICD_FILENAMES="$stack/mesa/freedreno_icd.json" FD_KGSL_ENABLE_DMABUF=1
umask 077
display=$HOME/.local/state/omaroid/display
if [[ -f $display && ! -L $display ]] && read -r scale font < "$display"; then
    if [[ $scale =~ ^(1|1\.25|1\.6|2)$ && $font =~ ^(9|1[0-8])$ ]]; then
        export OMAROID_SCALE=$scale OMAROID_FONT=$font
    fi
fi
current=$HOME/.local/state/omarchy/current
if [[ ! -e $current && ! -L $current ]]; then
    mkdir -p "$current/theme"
    cp "$OMARCHY_PATH/themes/tokyo-night/colors.toml" "$current/theme/"
    printf 'tokyo-night\n' > "$current/theme.name"
    ln -s "$OMARCHY_PATH/themes/tokyo-night/backgrounds/0-winding-road.webp" "$current/background"
fi
export PULSE_RUNTIME_PATH=$XDG_RUNTIME_DIR/pulse PULSE_COOKIE=$XDG_RUNTIME_DIR/pulse/cookie
mkdir -m700 "$PULSE_RUNTIME_PATH"
head -c 256 /dev/urandom > "$PULSE_COOKIE"
cat > "$PULSE_RUNTIME_PATH/session.pa" <<EOF
.fail
load-module module-pipe-sink sink_name=desktop file=$XDG_RUNTIME_DIR/audio.fifo format=s16le rate=48000 channels=2
load-module module-native-protocol-unix socket=$PULSE_RUNTIME_PATH/native auth-cookie=$PULSE_COOKIE
load-module module-suspend-on-idle timeout=2
set-default-sink desktop
EOF
LD_LIBRARY_PATH=/run/ao/pulse /run/ao/pulse/pulseaudio -n -F "$PULSE_RUNTIME_PATH/session.pa" --dl-search-path=/run/ao/pulse --exit-idle-time=-1 --disable-shm --daemonize=no --use-pid-file=no --log-target=stderr 30>&- 31>&- 32>&- >"$XDG_RUNTIME_DIR/audio.log" 2>&1 &
export PULSE_SERVER=unix:$PULSE_RUNTIME_PATH/native
if [[ -n $OMAROID_CHECK ]]; then
    echo "ARCH $(uname -m) $(id -u) $(cat /etc/arch-release)"
else
    (
        exec 30>&- 31>&- 32>&-
        for ((n=0;n<120;n++)); do
            if [[ -f $XDG_RUNTIME_DIR/ready ]]; then echo OMAROID_READY; exit; fi
            sleep .25
        done
        echo OMAROID_TIMEOUT
    ) &
fi
exec 3> >(exec 30>&- 31>&- 32>&-; while IFS= read -r _; do :; done)
dbus-run-session --config-file=/run/ao/bus.conf -- /run/ao/Hyprland --watchdog-fd 3 --config /run/ao/desktop.lua
if [[ -n $OMAROID_CHECK ]]; then
    tail -12 "$XDG_RUNTIME_DIR/audio.log" || :
    tail -5 "$XDG_RUNTIME_DIR/shell.log" || :
    tail -30 "$XDG_RUNTIME_DIR/check.log"
    test -f "$XDG_RUNTIME_DIR/passed"
fi
