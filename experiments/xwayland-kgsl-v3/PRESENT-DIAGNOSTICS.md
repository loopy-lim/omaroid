# KGSL Xwayland Present probe

Apply `apply.py` to a private Xwayland 24.1.13 tree, then:

```sh
python3 experiments/xwayland-kgsl-v3/apply-present-diagnostics.py /path/to/source
```

Run the resulting Xwayland with the existing KGSL v3 environment and:

- `LOOPY_KGSL_PRESENT_DIAGNOSTICS=1`: counters only; presentation unchanged.
- Add `LOOPY_KGSL_NO_DIRECT_FLIP=1`: reject direct flips in `xwl_present_check_flip`, preserving DRI3, glamor, normal Present copy fallback and all synchronization/resource release code.

These variables belong to the **Xwayland process**, not the browser. Both require the existing `LOOPY_XWAYLAND_KGSL_V3=1` v3/no-wl_drm condition. Without diagnostics enabled the no-direct-flip switch is inactive. Restart the private Xwayland to change switches; environment values are cached.

Logs count requests, flip-check rejections, direct Wayland commits, flip-complete notifications, direct-buffer release callbacks, and executed Present copies. They are server-wide (all clients) and include the triggering X window ID. A flip rejection can happen multiple times for one request. Each stage emits at counts1–4 and powers of two through65536 (18 lines/stage maximum). Beyond that the counters still advance but no further lines are emitted; this is a bounded early diagnostic, not a continuous monitor. Copy completion does not prove downstream Wayland release. Flip-complete can be timer-driven and does not prove physical pixels changed.

Interpret alongside a visible changing RGB/frame ID surface:

- Requests stop early: inspect client acquire/WSI completion/idle/fence progression before blaming Hyprland damage.
- Requests/commits continue, releases stop: inspect direct buffer lifetime and compositor wl_buffer.release.
- Requests/commits/releases progress but pixels freeze: inspect imported buffer contents, dma-buf aliasing/layout, producer fences and compositor texture damage/import.
- No-direct-flip produces updates: direct client pixmap passthrough is implicated; normal GPU-copy path is a bounded workaround candidate to measure.
- No-direct-flip remains stale: no root cause proved; shared producer data/fence or client WSI issue remains possible.

Do not add glFinish as a substitute for a fence from the client Vulkan queue; it only finishes the current Xwayland GL context. Do not force wl_buffer.release or signal client idle fences early.

Validation performed locally: script application on a temporary copy of the current patched source, all six counter insertion sites, duplicate-application rejection. ARM compilation and device behavior remain parent-task gates.
