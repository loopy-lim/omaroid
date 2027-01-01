#!/system/bin/sh
set -eu
cd "$(dirname "$0")"
unset LD_LIBRARY_PATH LD_PRELOAD
export CLASSPATH="$PWD/video02.jar"
exec /system/bin/app_process /system/bin Video02 "$PWD/libvideo02.so" "$PWD/video02.mp4"
