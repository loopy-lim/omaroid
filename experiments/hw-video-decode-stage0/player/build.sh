#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
out="$PWD/../../../build/player08"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
jar="$sdk/platforms/android-35/android.jar"
mkdir -p "$out/classes" "$out/dist" "$out/tmp"
export TMPDIR="$out/tmp"
javac --release 11 -Xlint:all -cp "$jar" -d "$out/classes" Player08.java
"$sdk/build-tools/35.0.0/d8" --lib "$jar" --min-api 33 --output "$out/dist/player08.jar" "$out/classes/Player08.class"
install -m 600 player08.py player08.html "$out/dist/"
cd "$out/dist"
ffmpeg -nostdin -loglevel error -y -f lavfi -i testsrc2=size=1280x720:rate=25 -frames:v 60 -an \
  -c:v libx264 -threads 1 -preset veryfast -crf 20 -g 25 -bf 0 -pix_fmt yuv420p -movflags +faststart trial08.mp4
sha256sum player08.py player08.html player08.jar trial08.mp4 > SHA256SUMS
sha256sum -c SHA256SUMS
printf 'Bundle: %s\n' "$(pwd -P)"
