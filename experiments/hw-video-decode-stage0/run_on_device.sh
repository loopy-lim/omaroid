#!/data/data/com.termux/files/usr/bin/bash
# Stage 0 probe runner — HW video decode zero-copy chain (GitHub issue #5).
# Compiles the probe with Termux clang and runs it read-only. Emits
# STAGE/VERDICT lines to stdout plus artifacts under $ROOT/out.
#
# Knobs (env):
#   STAGE0_EGL=system   use /system/lib64/libEGL.so (Android/Adreno) instead
#                       of Termux Mesa libEGL.so.1 — the only stack where
#                       AHB import works (EGL_ANDROID_image_native_buffer).
#   STAGE0_SURFACE=0    byte-buffer output diagnostic (no surface; S3 only,
#                       then falls through to the synthetic AHB baseline).
#   STAGE0_CODEC=<name> AMediaCodec_createCodecByName override.
#   STAGE0_SONAME=1     soname dlopen experiment (hits Termux stub libs).
set -euo pipefail
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
HOME="${HOME:-/data/data/com.termux/files/home}"
ROOT="${1:-$HOME/hw-video-decode-stage0}"
OUT="$ROOT/out"
export PATH="$PREFIX/bin:$PATH"
export LD_LIBRARY_PATH="$PREFIX/lib"
# Absolute-path preload grown from linker errors (see iterate_preload.sh):
# the app-data shim satisfies libhwui's createHeifDecoder app-process symbol;
# the /system/lib64 entries satisfy DT_NEEDED resolution that the untrusted-app
# linker namespace refuses to do by soname from a Termux-native process.
export LD_PRELOAD="$OUT/libstage0shim.so:/system/lib64/liblzma.so:/system/lib64/libEGL.so:/system/lib64/libbinder_ndk.so:/system/lib64/libnativewindow.so:/system/lib64/libGLESv1_CM.so:/system/lib64/libmediandk.so"
mkdir -p "$OUT"
cd "$ROOT"

echo "=== toolchain ==="
clang --version | head -1

echo "=== S1 vulkaninfo video extensions (Turnip) ==="
VK_ICD_FILENAMES="$PREFIX/share/vulkan/icd.d/freedreno_icd.aarch64.json" \
  vulkaninfo 2>/dev/null | grep -iE "VK_KHR_video|VK_EXT_video|VK_ANDROID_external_memory" \
  | tee "$OUT/vulkaninfo_video_hits.txt" || true
VULKAN_VIDEO_HITS=$(wc -l < "$OUT/vulkaninfo_video_hits.txt" || true)
echo "S1_VIDEO_EXTENSION_HITS=$VULKAN_VIDEO_HITS"

echo "=== build shim + probe ==="
clang++ -O2 -o "$OUT/libstage0shim.so" -shared -fPIC shim_app_symbols.cpp
clang -O2 -Wall -Wextra -o "$OUT/probe_ahb_chain" probe_ahb_chain.c -ldl -lm

echo "=== S2..S6 AHB chain (system EGL — AHB import stack) ==="
STAGE0_EGL=system "$OUT/probe_ahb_chain" 2>&1 | tee "$OUT/probe_ahb_chain.stdout" || true

echo "=== S2..S6 AHB chain (Termux Mesa — negative control) ==="
"$OUT/probe_ahb_chain" 2>&1 | tee "$OUT/probe_ahb_chain.mesa.stdout" || true

echo "=== receipts ==="
echo "stdout=$OUT/probe_ahb_chain.stdout"
echo "stdout(mesa)=$OUT/probe_ahb_chain.mesa.stdout"
echo "vulkaninfo=$OUT/vulkaninfo_video_hits.txt"
