#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}
tools=$sdk/build-tools/35.0.0
api=$sdk/platforms/android-35/android.jar
out=${OUTPUT:-$PWD/build/android09}
mkdir -p "$out/lib/arm64-v8a"
cd "$out"
work=$(mktemp -d ./java.XXXXXX)
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang++" -std=c++20 -O2 -Wall -Wextra -Werror -static-libstdc++ -fPIC -shared "$here/host.cpp" -landroid -lEGL -lGLESv3 -ldl -o libsurface.so
javac --release 11 -cp "$api" -d "$work" "$here"/*.java
"$tools/d8" --lib "$api" --min-api 30 --output "$work" "$work"/org/omaroid/surface/*.class
(cd "$work" && zip -q ../probe.jar classes.dex)
if [[ ${1:-} == --probe ]]; then exit 0; fi
cp libsurface.so lib/arm64-v8a/
"$tools/aapt2" link --manifest "$here/AndroidManifest.xml" -I "$api" -o unaligned.apk
(cd "$work" && zip -q ../unaligned.apk classes.dex)
zip -q unaligned.apk lib/arm64-v8a/libsurface.so
"$tools/zipalign" -f -P 16 4 unaligned.apk unsigned.apk
if [[ ! -e surface-debug.jks ]]; then
    keytool -genkeypair -keystore surface-debug.jks -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 365 -dname 'CN=Omaroid Surface Experiment'
fi
"$tools/apksigner" sign --ks surface-debug.jks --ks-pass pass:android --out Omaroid-Surface-debug.apk unsigned.apk
"$tools/apksigner" verify --verbose Omaroid-Surface-debug.apk
