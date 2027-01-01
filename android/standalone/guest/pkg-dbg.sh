#!/bin/bash
set -u
cd "$HOME"
source /run/ao/user-env.sh
export LC_ALL=C
store=/opt/omaroid-packages
exec > "$XDG_RUNTIME_DIR/pkg-dbg.out" 2>&1
time timeout 150 sudo pacman -S --noconfirm curl; echo "rc=$?"
pacman -Q curl openssl openssl-3 ca-certificates-utils zlib brotli krb5 2>&1
/usr/bin/pacman -Q curl openssl zlib brotli krb5 2>&1
curl --version | head -2; /usr/bin/curl --version | head -1
ls -la "$store/root/usr/lib/" | grep -E 'ssl|crypto|z\.so|curl' 
ls -la "$store" "$store/launch" 2>&1
tail -5 "$store/pacman.log"
touch "$XDG_RUNTIME_DIR/passed"
