#!/data/data/com.termux/files/usr/bin/bash
# Build and run dma_heap Turnip probes inside Termux. Emits JSON-ish lines to stdout.
set -euo pipefail
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
HOME="${HOME:-/data/data/com.termux/files/home}"
ROOT="${1:-$HOME/dma-heap-turnip-probe}"
OUT="$ROOT/out"
export PATH="$PREFIX/bin:$PATH"
export VK_ICD_FILENAMES="${VK_ICD_FILENAMES:-$PREFIX/share/vulkan/icd.d/freedreno_icd.aarch64.json}"
mkdir -p "$OUT"
cd "$ROOT"

clang -O2 -Wall -Wextra -o "$OUT/probe_heap_ioctl" probe_heap_ioctl.c
clang -O2 -Wall -Wextra -o "$OUT/probe_export" probe_export.c -lvulkan

echo "=== heap_ioctl ==="
"$OUT/probe_heap_ioctl"

echo "=== turnip_export strace(openat) ==="
strace -f -e trace=openat,open,ioctl -o "$OUT/probe_export.strace" \
  "$OUT/probe_export" 2 2>"$OUT/probe_export.stderr" | tee "$OUT/probe_export.stdout" || true

echo "=== strace dma_heap hits ==="
grep -E 'dma_heap|DMA_HEAP|/dev/ion|kgsl' "$OUT/probe_export.strace" | head -80 || true

echo "=== receipt hints ==="
echo "stdout=$OUT/probe_export.stdout"
echo "strace=$OUT/probe_export.strace"
echo "stderr=$OUT/probe_export.stderr"
