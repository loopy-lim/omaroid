#!/bin/bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
tools=$sdk/build-tools/35.0.0
api=$sdk/platforms/android-35/android.jar
out=${OUTPUT:-$root/build/front08}
key=${SURFACE_KEY:-$root/build/android09/surface-debug.jks}
test -f "$key"
mkdir -p "$out"
work=$(mktemp -d "$out/cross.XXXXXX")
javac --release 11 -cp "$api" -d "$work" "$here/../Host.java" "$here/../Mode.java" "$here/../Probe.java" "$here/../BrowserProbe.java" "$here/../LabProbe.java" "$here/../SurfaceBridge.java" "$here/CrossCheck.java"
"$tools/d8" --lib "$api" --min-api 30 --classpath "$work" --output "$work" "$work/org/omaroid/surface/CrossCheck.class"
"$tools/aapt2" link --manifest "$here/AndroidManifest.xml" -I "$api" -o "$work/raw.apk"
(cd "$work" && zip -q raw.apk classes.dex)
"$tools/zipalign" -f 4 "$work/raw.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks "$key" --ks-pass pass:android --out "$out/cross.apk" "$work/aligned.apk"
"$tools/apksigner" verify --verbose "$out/cross.apk"
