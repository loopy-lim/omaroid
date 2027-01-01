#!/bin/bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
out=${OUTPUT:-$root/build/work08}
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
api=$sdk/platforms/android-35/android.jar
mkdir -p "$out"
work=$(mktemp -d "$out/java.XXXXXX")
javac --release 11 -cp "$api" -d "$work" "$here/../Host.java" "$here/WorkProbe.java" "$here/EditorProbe.java"
"$sdk/build-tools/35.0.0/d8" --lib "$api" --min-api 30 --classpath "$work" --output "$out/editor.jar" "$work/org/omaroid/surface/EditorProbe.class"
"$sdk/build-tools/35.0.0/d8" --lib "$api" --min-api 30 --classpath "$work" --output "$out/work.jar" "$work/org/omaroid/surface/WorkProbe.class"
if [[ ! -e $out/movie.webm ]]; then
    ffmpeg -nostdin -v error -f lavfi -i testsrc2=size=1280x720:rate=30 -t 2 -an -c:v libvpx-vp9 -row-mt 1 -threads 6 -speed 6 -deadline realtime -b:v 2M -pix_fmt yuv420p "$out/movie.webm"
fi
