#!/usr/bin/env bash
set -euo pipefail
here=$(dirname "$(realpath "$0")")
out=$(realpath "${1:?expected kernel output directory}")
llvm=${ANDROID_NDK_ROOT:?expected NDK 28.2.13676358}/toolchains/llvm/prebuilt/linux-x86_64/bin
proot=${2:+$(realpath "$2")}
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
"$llvm/aarch64-linux-android35-clang" -Wall -Wextra -Werror -static -O2 "$here/init.c" -o "$work/init"
cd "$work"
cat >files <<'EOF'
dir /dev 0755 0 0
dir /trace 0700 0 0
nod /dev/console 0600 0 0 c 5 1
nod /dev/ttyAMA0 0600 0 0 c 204 64
nod /dev/null 0666 0 0 c 1 3
file /init init 0755 0 0
EOF
if [[ -n $proot ]]; then
    cp "$proot/proot" proot
    cp "$proot/loader/loader" loader
    printf test >data
    cat >>files <<'EOF'
dir /proc 0555 0 0
dir /tmp 0700 0 0
dir /payload 0755 0 0
dir /mount 0755 0 0
file /payload/data data 0444 0 0
slink /payload/link data 0777 0 0
file /proot proot 0755 0 0
file /loader loader 0755 0 0
EOF
fi
"$out/usr/gen_init_cpio" -t 0 files >initramfs
timeout 60 qemu-system-aarch64 -machine virt -accel tcg -cpu max -smp 2 -m 1536 \
    -nodefaults -no-reboot -display none -monitor none -serial stdio -nic none \
    -kernel "$out/arch/arm64/boot/Image" -initrd initramfs \
    -append 'console=ttyAMA0 earlycon=pl011,0x9000000 panic=1' | tee console.log
grep -q '^OMAROID PASS seccomp_ptrace_wait nr=173 events=1 calls=3' console.log
if [[ -n $proot ]]; then
    grep -q '^OMAROID PASS proot fast=0 readlinkat=9 tracer_lstat=16' console.log
    grep -q '^OMAROID PASS proot fast=1 readlinkat=9 tracer_lstat=8' console.log
fi
grep -q 'reboot: Power down' console.log
! grep -E 'OMAROID FAIL|Kernel panic|BUG:|WARNING:' console.log
