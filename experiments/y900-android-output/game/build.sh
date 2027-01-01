#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../.."
out=$PWD/build/game07
sys=${Y900_BUILD:-$PWD/build/cpu09}/sys
deps=${HYPR_DEPS:-$(realpath build/verified-setup.*/deps/usr)}
ndk=${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/29.0.14206865}
ld=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/ld.lld
mkdir -p "$out"
xml=$sys/usr/share/wayland-protocols/stable/xdg-shell/xdg-shell.xml
wayland-scanner client-header "$xml" "$out/xdg-shell.h"
wayland-scanner private-code "$xml" "$out/xdg-shell.c"
glslangValidator -V "$here/relay.comp" -o "$out/relay.spv"
spirv-val --target-env vulkan1.0 "$out/relay.spv"
python3 - "$out" <<'PY'
from pathlib import Path
import struct, sys
out = Path(sys.argv[1])
words = struct.iter_unpack('<I', (out / 'relay.spv').read_bytes())
(out / 'relay.h').write_text('static const uint32_t shader[] = {\n' + ''.join(f'{v:#x},\n' for v, in words) + '};\n')
PY
/usr/bin/clang --target=aarch64-linux-gnu --sysroot="$sys" --ld-path="$ld" -nostdlib -O3 -Wall -Wextra -Werror \
    -Wno-missing-field-initializers -Wno-unused-parameter -fPIE -pie -I"$out" -isystem "$deps/include" \
    "$here/game.c" "$out/xdg-shell.c" "$sys/usr/lib/Scrt1.o" -L"$sys/usr/lib" -lwayland-client -lvulkan -lc -o "$out/game"
if [[ ${1:-} == --check ]]; then
    icd=${SWIFTSHADER_ICD:-/usr/lib/chromium/vk_swiftshader_icd.json}
    test -r "$icd"
    /usr/bin/clang -O2 -I"$out" -isystem "$deps/include" "$here/check.c" "$out/xdg-shell.c" \
        -lvulkan -lwayland-client -o "$out/check"
    VK_DRIVER_FILES="$icd" "$out/check"
fi
