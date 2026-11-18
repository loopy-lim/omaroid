#!/data/data/com.termux/files/usr/bin/bash
# Stage 0 helper: grow an LD_PRELOAD list until the system android/media
# dependency chain loads under Termux's restricted linker namespace.
# Each failed round names the next missing soname; we append it from
# /system/lib64 or /system_ext/lib64. Read-only for the system.
set -u
ROOT="${1:-/data/data/com.termux/files/home/hw-video-decode-stage0}"
PREFIX=/data/data/com.termux/files/usr
cd "$ROOT"
PRE="/system/lib64/liblzma.so:/system/lib64/libEGL.so:/system/lib64/libbinder_ndk.so:/system/lib64/libnativewindow.so"
for i in $(seq 1 15); do
  OUT="$(LD_LIBRARY_PATH="$PREFIX/lib" LD_PRELOAD="$PRE" ./out/probe_ahb_chain 2>&1 | head -3)"
  FIRST="$(echo "$OUT" | head -1 | cut -c1-150)"
  echo "round $i: $FIRST"
  MISS="$(echo "$OUT" | grep -o 'cannot find "[^"]*"' | sed 's/cannot find "//; s/"//' | head -1)"
  if [ -z "$MISS" ]; then
    echo "$OUT"
    break
  fi
  if [ -f "/system/lib64/$MISS" ]; then
    PRE="$PRE:/system/lib64/$MISS"
  elif [ -f "/system_ext/lib64/$MISS" ]; then
    PRE="$PRE:/system_ext/lib64/$MISS"
  else
    echo "NOT_FOUND_IN_SYSTEM: $MISS"
    break
  fi
done
echo "FINAL_PRELOAD=$PRE"
