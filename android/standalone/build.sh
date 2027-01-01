#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../.."
out=${OUTPUT:-$PWD/build/solo}
if [[ ${1:-} == --lite ]]; then out=${OUTPUT:-$PWD/build/lite}; fi
if [[ ${1:-} == --github ]]; then out=${OUTPUT:-$PWD/build/github}; fi
lab=$PWD/experiments/y900-android-output
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
tools=$sdk/build-tools/35.0.0
api=$sdk/platforms/android-35/android.jar
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}
cxx=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang++
guard=build/deliverables/apps-09/Omaroid-Termux-native-setup-09/proot-guard
mkdir -p "$out"
work=$(mktemp -d "$out/apk.XXXXXX")
lib=$work/lib/arm64-v8a
mkdir -p "$lib" "$work/classes" "$work/dex" "$work/test"
xz=$out/xz-1.9.jar
if [[ ! -f $xz ]]; then
    curl --proto '=https' -fsSL https://repo.maven.apache.org/maven2/org/tukaani/xz/1.9/xz-1.9.jar -o "$work/xz.jar"
    mv "$work/xz.jar" "$xz"
fi
printf '211b306cfc44f8f96df3a0a3ddaf75ba8c5289eed77d60d72f889bb855f535e5  %s\n' "$xz" | sha256sum -c -
key=$out/local.jks
if [[ ${1:-} == --github ]]; then
    guard=$work/runtime
    bash "$here/build-runtime.sh" "$out/sources" "$guard"
    cp "$out/NOTICE.txt" "$work/NOTICE.txt"
fi
pass=$out/signing.pass
if [[ ! -f $key ]]; then
    (umask 077; openssl rand -hex 32 >"$pass"; keytool -genkeypair -keystore "$key" -storepass:file "$pass" -keypass:file "$pass" -alias local -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=Omaroid Local')
fi
if [[ ! -f $pass ]]; then
    printf 'Missing signing.pass for existing local.jks. Supply the original keystore password in a private file.\n' >&2
    exit 1
fi
sign() {
    "$tools/zipalign" -f -P 16 4 "$1" "$work/aligned.apk"
    "$tools/apksigner" sign --ks "$key" --ks-pass "file:$pass" --out "$out/$2.apk" "$work/aligned.apk"
    "$tools/apksigner" verify --verbose "$out/$2.apk"
    sha256sum "$out/$2.apk"
    rm "$work/aligned.apk"
}
if [[ ${1:-} != --github ]]; then
(cd "$guard" && sha256sum -c - <<'PINS'
84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731  libandroid-shmem.so
95a47c09e5401637ce034304362bd179682fba470a9dab78d8be0a56d1f0745c  loader
bdb15a8388038e2d1211ab6dd4d35fdf0bf3d9550cd03b24031eb4ba1de8c5c2  proot
PINS
)
fi
cp "$guard/proot" "$lib/libproot.so"
cp "$guard/loader" "$lib/libloader.so"
cp "$guard/libandroid-shmem.so" "$lib/"
if [[ ${POCKETROOT:-0} == 1 ]]; then
    bash "$PWD/native/pocketroot/build.sh" android "$lib"
fi
flags=(-std=c++20 -O2 -static-libstdc++ -Wall -Wextra -Werror -Wl,-z,max-page-size=16384)
"$cxx" "${flags[@]}" -fPIC -shared "$lab/host.cpp" -landroid -lEGL -lGLESv3 -ldl -o "$lib/libsurface.so"
"$cxx" "${flags[@]}" -I"$lab" "$here/start.cpp" -o "$lib/libstart.so"
javac --release 11 -cp "$api:$xz" -d "$work/classes" "$lab"/{Controls,DesktopView,Host,Mode,SurfaceActivity}.java "$here"/src/*.java
"$tools/d8" --lib "$api" --min-api 30 --output "$work/dex" "$work"/classes/org/omaroid/surface/*.class "$xz"
"$tools/aapt2" compile --dir "$here/res" -o "$work/res.zip"
manifest=$here/AndroidManifest.xml
check=$here/test/AndroidManifest.xml
if [[ ${1:-} == --lite || ${1:-} == --github ]]; then
    python3 - "$manifest" "$check" "$work" "$1" <<'PY'
from pathlib import Path
import sys
for name,source in zip(('main','check'),sys.argv[1:3]):
    text=Path(source).read_text().replace('org.omaroid.desktop','org.omaroid.desktop.lite')
    text=text.replace('android:label="Omaroid"','android:label="Omaroid Lite" android:networkSecurityConfig="@xml/network"')
    if sys.argv[4]=='--github':
        text=text.replace('android:versionCode="1" android:versionName="0.1-local"','android:versionCode="7" android:versionName="0.1.5"')
    (Path(sys.argv[3])/(name+'.xml')).write_text(text)
PY
    manifest=$work/main.xml
    check=$work/check.xml
fi
"$tools/aapt2" link --manifest "$manifest" -I "$api" -o "$work/base.apk" "$work/res.zip"
(cd "$work" && zip -q -r base.apk lib && cd dex && zip -q ../base.apk classes.dex)
if [[ ${1:-} == --github ]]; then
    (cd "$work" && zip -q base.apk NOTICE.txt)
    if [[ ${CLIENT_ONLY:-0} != 1 ]]; then
        python3 -B "$here/recipes.py" "$out" arch tools surface
        python3 -B "$here/release.py" "$out" "${RELEASE:?set RELEASE to the new sequence}" "$out/channel.pem" "$out/releases/$RELEASE" --tag v0.1.5
    fi
else
    python3 -B "$here/pack.py" --out "$out" surface
    if [[ ${1:-} == --lite ]]; then
        python3 -B "$here/release.py" "$out" "${RELEASE:?set RELEASE to the new sequence}" "$out/channel.pem" "$out/releases/$RELEASE"
    fi
fi
if [[ ${1:-} == --lite || ${1:-} == --github ]]; then
    mkdir "$work/assets"
    cp "$out/channel.der" "$work/assets/"
    (cd "$work" && zip -q base.apk assets/channel.der)
    sign "$work/base.apk" Omaroid-Lite
elif [[ ${1:-} == --reuse-test ]]; then
    (cd "$out" && zip -0q "$work/base.apk" assets/{arch,tools,surface}.pin assets/surface.gz)
    sign "$work/base.apk" ReuseTest
else
    (cd "$out" && zip -0q "$work/base.apk" assets/{arch,surface}.{pin,gz})
    sign "$work/base.apk" Omaroid
fi
rm "$work/base.apk"
javac --release 11 -cp "$api:$work/classes" -d "$work/test" "$here"/test/*.java "$lab/Probe.java" "$lab/Motion.java"
"$tools/d8" --lib "$api" --min-api 30 --classpath "$work/classes" --output "$work/test" "$work"/test/org/omaroid/surface/*.class
"$tools/aapt2" link --manifest "$check" -I "$api" -o "$work/test.apk"
(cd "$work/test" && zip -q ../test.apk classes.dex)
if [[ ${CHECK_VIDEO:-0} == 1 ]]; then
    mkdir -p "$work/test/assets"
    ffmpeg -nostdin -v error -f lavfi -i testsrc2=size=1920x1080:rate=24 -frames:v 60 -an -c:v libx264 -preset ultrafast -pix_fmt yuv420p "$work/test/assets/pattern.mp4"
    (cd "$work/test" && zip -0q ../test.apk assets/pattern.mp4)
fi
sign "$work/test.apk" Check
