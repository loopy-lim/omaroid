#!/bin/bash
set -euo pipefail
umask 077
stage=$PWD
mkdir rootfs
cd rootfs
mkdir -p usr/{bin,lib/locale,share/fonts} etc/ssl/certs dev sys proc tmp run var home
ln -s usr/bin bin
ln -s usr/lib lib
cp "$stage/usr/bin/"{busybox,firefox,herbstluftwm,herbstclient} usr/bin/
ln -s busybox usr/bin/sh
cp /usr/bin/{setpriv,socat,dbus-daemon,dbus-run-session} usr/bin/
cp -a /usr/lib/*.so* /usr/lib/{pulseaudio,gtk-3.0,pkcs11} usr/lib/
cp -a /usr/lib/locale/C.utf8 usr/lib/locale/
cp -a /usr/share/{X11,glib-2.0,icons,fontconfig,ca-certificates,p11-kit,dbus-1} usr/share/
cp /usr/share/fonts/{noto/NotoSans-Regular.ttf,noto/NotoSansMono-Regular.ttf,noto-cjk/NotoSansCJK-Regular.ttc} usr/share/fonts/
cp -a /etc/{fonts,ca-certificates} etc/
cp -L /etc/ssl/certs/ca-certificates.crt etc/ssl/certs/
mv "$stage/usr/lib/"{firefox,chromium} usr/lib/
cp -a "$stage/usr/lib/"*.so* usr/lib/
for mod in failover net_failover virtio_net; do
    cp "$(find "$stage/usr/lib/modules" -name "$mod.ko")" .
done
printf 'root:x:0:0:root:/root:/bin/sh\nbrowser:x:1001:1001:browser:/tmp/home:/bin/sh\n' >etc/passwd
printf 'root:x:0:\nbrowser:x:1001:\n' >etc/group
echo '127.0.0.1 localhost' >etc/hosts
: >etc/resolv.conf
ln -s /proc/self/mounts etc/mtab
ln -s /run/machine-id etc/machine-id
cp /run/ao/browser-init init
chmod +x init
chmod -R a+rX .
cd ..
mke2fs -t ext4 -m 0 -q -F -O ^has_journal -d rootfs browser.img 2200M
rm -rf rootfs usr/lib/modules boot/dtbs boot/Image.gz
