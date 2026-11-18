#!/data/data/com.termux/files/usr/bin/bash
P=/data/data/com.termux/files/usr
export PATH="$P/bin:$PATH"
R="$P/tmp/weston-run"
S=$(ls "$R" | grep -E '^wayland-[0-9]+$' | head -1)
echo "using socket $S"
setsid nohup env XDG_RUNTIME_DIR="$R" WAYLAND_DISPLAY="$S" LD_LIBRARY_PATH="$P/lib" \
  "$P/bin/weston-simple-damage" >"$HOME/damage-emu.log" 2>&1 &
sleep 3
pgrep -f weston-simple-damage >/dev/null && echo DAMAGE_ALIVE || (echo DAMAGE_DEAD; tail -2 "$HOME/damage-emu.log")
