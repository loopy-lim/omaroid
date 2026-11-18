# Damage-track patches — wiring status (2026-11-18)

Locked in `third_party/omarchy.lock.json`:

- `aquamarine-damage-track.patch` (sha256 `525ea145…`)
- `hyprland-damage-commit.patch` (sha256 `82ddcbd3…`)

Acceptance requires rebuilding guest Aquamarine+Hyprland against the pinned upstream commits in those JSON metadata files and remeasuring Thread-1 / present CPU under scroll.

**2026-11-18 Y900-REDACTED deploy** (`build/diagnostics/damage-deploy-20261118-01/`): rebuilt aq (8 patches) + Hyprland (6 patches), installed into omaroid `/opt/omarchy-android/{hyprland,aquamarine}`. Boot required temporary device `AQ_SHM_ONLY=1` because patched aq refuses parent `zwp_linux_dmabuf_v1` < v4 while Weston advertises lower (stock aq 0.14 bound it). Idle+foot Thread-1: **17.1%** of one core / ~10s vs stock baseline **36.8%** — not a damage-only A/B (SHM nested path vs prior dmabuf).

Occlusion (`native/weston/occlusion-repaint-suppress.patch`) remains deferred for Termux:X11 hosts: Lorie does not emit VisibilityNotify on Android occlusion (`experiments/weston-occlusion-emu/`).
