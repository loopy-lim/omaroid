#!/bin/bash
set -euo pipefail
[[ ${OMAROID_CHECK:-} == extras || ${OMAROID_CHECK:-} == productivity ]]
cd "$(mktemp -d "$HOME/check.XXXXXXXX")"
if [[ $OMAROID_CHECK == extras ]]; then
    printf '%s\n' '{"name":"omaroid-test","version":"0.0.0","scripts":{"build":"node build.js"}}' > package.json
    printf '%s\n' 'require("fs").writeFileSync("app.txt",String(6*7))' > build.js
    for tool in npm pnpm bun; do
        rm -f app.txt
        timeout 30 "$tool" run build
        grep -qx 42 app.txt
        echo "OK: $tool"
    done
    printf '%s\n' 'class Hello {public static void main(String[] args) { System.out.println(42); }}' > Hello.java
    javac Hello.java
    [[ $(java Hello) == 42 ]]
    echo 'OK: Java'
    export GOMAXPROCS=3 GOFLAGS=-p=3 CGO_ENABLED=0
    printf 'package main\nfunc main() { println("GO_OK") }\n' > hello.go
    go build -o hello hello.go
    [[ $(./hello 2>&1) == GO_OK ]]
    GOARCH=amd64 go build -o hello-x64 hello.go
    file hello-x64 | grep -F x86-64
    [[ $(qemu-x86_64 ./hello-x64 2>&1) == GO_OK ]]
    echo 'OK: Go ARM64 and x86-64'
    omaroid-x11 bash -ec '
        xeyes -geometry 800x600+0+0 +shape & eyes=$!
        for ((n=0;n<30;n++)); do
            xprop -name xeyes WM_CLASS >window 2>/dev/null && break
            sleep .1
        done
        grep -i xeyes window
        hyprctl -j clients | grep -F org.freedesktop.Xwayland
        kill "$eyes"
    '
    exit 0
fi
printf 'Omaroid Writer\n' > sample.txt
timeout 45 libreoffice --headless --convert-to pdf sample.txt
pdftotext sample.pdf - | grep -Fx 'Omaroid Writer'
printf '<svg xmlns="http://www.w3.org/2000/svg" width="360" height="180"><rect width="360" height="180" fill="teal"/></svg>' > sample.svg
inkscape sample.svg -o sample.png
[[ $(magick identify -format '%wx%h' sample.png) == 360x180 ]]
echo 'OK: Inkscape PNG'
magick sample.png -strip PNG24:test.png
gimp --no-splash "$PWD/test.png" >gimp.log 2>&1 & editor=$!
for ((n=0;n<120;n++)); do
    if hyprctl -j clients | jq -er '.[] | select((.class|ascii_downcase|contains("gimp")) and (.title|contains("test"))) | .title'; then exit 0; fi
    kill -0 "$editor" || break
    sleep .5
done
tail -8 gimp.log
exit 1
