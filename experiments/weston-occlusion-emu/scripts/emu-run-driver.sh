#!/data/data/com.termux/files/usr/bin/bash
# Emulator experiment (run from Termux app terminal = untrusted_app domain):
# termux-x11 bridge + patched weston (x11 backend, pixman) + damage client.
P=/data/data/com.termux/files/usr
export PATH="$P/bin:$PATH"
export HOME=/data/data/com.termux/files/home
export TMPDIR="$P/tmp"
export LD_LIBRARY_PATH="$P/lib"
R="$P/tmp/weston-run"
S="$HOME/x11-run-status.txt"
: > "$S"
mkdir -p "$R"; chmod 700 "$R"
rm -f "$R/wayland-0" "$R/wayland-0.lock" "$TMPDIR/.X11-unix/X0"

# kill leftovers from previous attempts, ignore errors
pkill -f com.termux.x11.Loader 2>/dev/null
pkill -x weston 2>/dev/null
pkill -f weston-simple-damage 2>/dev/null
sleep 1

echo "== start termux-x11 bridge ==" >> "$S"
setsid nohup "$P/bin/termux-x11" :0 >"$HOME/x11-bridge.log" 2>&1 &
sleep 6
tail -2 "$HOME/x11-bridge.log" >> "$S" 2>/dev/null

echo "== start weston ==" >> "$S"
setsid nohup env XDG_RUNTIME_DIR="$R" DISPLAY=:0 LD_LIBRARY_PATH="$P/lib" \
  "$P/bin/weston" --backend=x11-backend.so --renderer=pixman --idle-time=0 \
  >"$HOME/weston-emu.log" 2>&1 &
sleep 6
WESTON_PID=$(pgrep -x weston | head -1)
echo "weston_pid=$WESTON_PID" >> "$S"
tail -4 "$HOME/weston-emu.log" >> "$S" 2>/dev/null

echo "== start damage client ==" >> "$S"
setsid nohup env XDG_RUNTIME_DIR="$R" WAYLAND_DISPLAY=wayland-0 LD_LIBRARY_PATH="$P/lib" \
  "$P/bin/weston-simple-damage" >"$HOME/damage-emu.log" 2>&1 &
sleep 3
DAMAGE_PID=$(pgrep -f weston-simple-damage | head -1)
echo "damage_pid=$DAMAGE_PID" >> "$S"
tail -2 "$HOME/damage-emu.log" >> "$S" 2>/dev/null
echo READY >> "$S"
