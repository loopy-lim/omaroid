# dma_heap Turnip probe (#6 ②)

Live device check that Mesa Turnip/kgsl opens `/dev/dma_heap/system` and runs `DMA_HEAP_IOCTL_ALLOC` when allocating exportable Vulkan memory — the same path Hyprland uses via Turnip.

## Device run (Termux)

```sh
# from host over Tailscale ADB
adb -s "${ANDROID_SERIAL:?}" push experiments/dma-heap-turnip-probe /data/local/tmp/
adb -s "${ANDROID_SERIAL:?}" shell 'run-as com.termux sh -c "
  cp -r /data/local/tmp/dma-heap-turnip-probe \$HOME/
  bash \$HOME/dma-heap-turnip-probe/run_on_device.sh \$HOME/dma-heap-turnip-probe
"'
```

## 2026-11-13 receipt (Y900-REDACTED / TB522FU, Tailscale ADB)

- ICD: Turnip Mesa 26.3.0-devel, Adreno 830v1
- `probe_heap_ioctl`: `OPEN /dev/dma_heap/system OK` → `ALLOC` → `BUF_LINK /dmabuf:`
- `probe_export` before-alloc: `fd → /dev/kgsl-3d0`, `fd → /dev/dma_heap/system`
- after-alloc: `+ /dmabuf:`; `vkGetMemoryFdKHR` → `/dmabuf:`
- strace: `openat(... \"/dev/dma_heap/system\")` + `ioctl(... DMA_HEAP_IOCTL_ALLOC)=0`
- apt `weston 16.0.2` headless (no clients): `dma_heap=0 dmabuf=0 kgsl=0` — importer-only, does not open the heap device
