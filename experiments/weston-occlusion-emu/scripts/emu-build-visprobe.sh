#!/data/data/com.termux/files/usr/bin/bash
P=/data/data/com.termux/files/usr
export PATH="$P/bin:$PATH"
export HOME=/data/data/com.termux/files/home
cd "$HOME" || exit 1
clang -O2 -o visprobe /data/local/tmp/tmp-visprobe.c $(pkg-config --cflags --libs xcb) 2>&1 | head -5
ls -la "$HOME/visprobe" 2>&1
rm -f "$HOME/visprobe.txt"
setsid nohup env DISPLAY=:0 LD_LIBRARY_PATH="$P/lib" OUT="$HOME/visprobe.txt" "$HOME/visprobe" >/dev/null 2>&1 &
sleep 2
pgrep -f visprobe >/dev/null && echo PROBE_RUNNING || echo PROBE_FAILED
