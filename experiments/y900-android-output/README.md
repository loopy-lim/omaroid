# Y900 Surface Lab 09: Aquamarine → Android Surface

[Lab 09 Android IPC and device checks](../../docs/research/2026-12-29-y900-surface-lab-09.md) · [Lab 08 browser and development results](../../docs/research/2026-12-29-y900-surface-lab-08.md). Use the matching APK and kit. The display path remains experimental.

For the separate on-device Chromium, editor and native build tests, see the [workload procedure](workload/README.md) and [Y900 results](../../docs/research/2026-12-29-y900-workload.md). These hooks are not in the Lab 07 distribution.

This is a separate ARM64 lab session, not an `omaroid graphics` profile. It uses the installed Arch container and Omarchy shell, a private guest home and runtime, a relinked Hyprland 0.56.1 with a separate `DT_NEEDED`, and a new Aquamarine backend. It does not start Weston, Termux:X11 or XWayland. Ordinary Linux clients still speak Wayland to Hyprland. The host is a GPU presenter, not a parent Wayland compositor.

## Run the isolated checks

Use a trusted local build on the existing Y900 setup09 installation. In Termux, copy the archive to private storage, verify it against the [Lab 09 receipt](../../build/diagnostics/y900-android-output-20261229-09/result.json), and use a new directory:

```bash
archive="$HOME/Omaroid-Surface-Lab-arm64.tar.gz"
sha256sum "$archive"
work=$(mktemp -d "$HOME/surface.XXXXXXXX") && cd "$work" || exit 1
tar --keep-old-files --no-same-owner -xzf "$archive" || exit 1
cd surface-lab && sha256sum -c SHA256SUMS || exit 1
python3 -I -B launch.py --self-test
python3 -I -B launch.py --disconnect-test
python3 -I -B launch.py --reconnect-test
python3 -I -B launch.py --benchmark
python3 -I -B launch.py --partial
python3 -I -B launch.py --input-test
python3 -I -B launch.py --mouse-test
python3 -I -B launch.py --pad-test
python3 -I -B launch.py --benchmark --profile uhd
for check in ime extend mirror switch refresh game game-shm audio desktop; do
    python3 -I -B launch.py --lab "$check" || break
done
python3 -I -B launch.py --soak
python3 -I -B launch.py --browser-test
python3 -I -B launch.py --player-test
python3 -I -B launch.py --lab shortcut
```

`--lab shortcut` sends Super+B via the input backend and checks Firefox on Wayland using an offline test profile, a local page, its title and two colors on Android. `--player-test` checks 60 H.264 frames on the Qualcomm decoder, the Chromium canvas, and a test strip marking each frame at the Android output. This dedicated [player](../hw-video-decode-stage0/player/README.md) requires Android 13+ and does not modify Chromium's own video decoder. It is for trusted, unencrypted local AVC files only. Its disposable local profile can inherit the existing installation's explicit sandbox opt-out. Do not browse other content in this profile.

The optional [devkit](devkit/README.md) does not replace Arch packages. With the matching verified tool archive in Termux private storage and at least 2 GiB free, run once from the extracted lab directory:

```bash
python3 -I -B setup-devkit.py "$HOME/devkit08.tar.zst"
python3 -I -B launch.py --lab desktop --devkit
```

Do not reinstall over an existing directory. `--devkit` binds the private tree only for that session. Run `omaroid-dev` in the guest terminal for the build smoke test, `omaroid-dev gcc --version` for one command, or `omaroid-dev /bin/sh` for a development shell. Keep the kit private and trusted: its receipt identifies the initial install, not every later change to the tree.

Use `tar`, not an extractor that changes permissions: `probe.jar` must stay read-only for Android dynamic code loading. Python `tarfile` with the `data` filter failed to start the host in a separate extraction trial. These checks use Android `app_process` under the Termux UID and a private `ImageReader` Surface. No APK, Android screen capture, physical input or lock-screen interaction is needed. Test-only session files are ephemeral. The disconnect check closes the host after the test client exits; the compositor must exit without hitting the outer timeout.

`--reconnect-test` halts the presenter process while the Wayland test client is still green. A new presenter must show the same green client, restore after a Surface change, receive synthetic key and pointer events, and show the subsequent orange update with the lower half still blue. `--soak` cycles 20 clients on the same compositor and presenter, checks the callback count and logs both FD counts. `--endurance` runs 88 cycles and checks 11 SLES idle suspensions followed by silent playback. Neither command puts the device to sleep. The separate device harness also checked suspend/resume while locked.

`--lab switch` and `--lab refresh` replace the presenter **while the same window is mapped**. The former changes 1920×1280 to 2560×1600; the latter changes only the refresh request from 120 to 144 Hz. `--lab extend` moves the window to workspace 2, checks the second ImageReader independently, detaches it and refocuses that workspace on the primary. `--lab mirror` checks both images. Neither test requires or proves a physical monitor. `--lab desktop` starts a private terminal and Code with extensions disabled and checks Wayland mappings. `--lab ime` requires the Korean test preedit and commit on a focused text-input-v3 client. `--lab game` requires [Photon Relay](game/README.md) on the Adreno Wayland swapchain; `game-shm` requires GPU compute with the fallback CPU copy.

`--benchmark` updates the whole **client window**, not the entire output. `--partial` updates the top half of the same window and verifies the lower sample remains blue. Both use a 1920×1280 output at requested 120 Hz, scale 5/3 and a 1128×718 SHM client. IDs 0–59 warm up the pipeline. For IDs 60–420, `motion.py` measures client commit to the first matching pair of samples on the Android ImageReader thread, not panel scanout. The synthetic `--input-test` instead waits for a Linux key press and release before producing each new ID. `keyMedianMs` starts immediately before the Java host sends that pair. `--pad-test` maps a synthetic axis through the same stick logic as the APK. `--mouse-test` requires a Wayland pointer lock and exact alternating relative deltas. `--free-mouse-test` leaves the cursor unconstrained: a cursor redraw can repeat the current client ID before the next one. The strict verifier rejects repeats even if every input reaches the client. No physical keyboard, Android input dispatch or panel is in this interval. CPU percentages are per core. The presenter process includes the CPU-intensive pixel observer. Do not read the sum as the cost of the production desktop.

`--browser-test` requires Android 13+ and the installed guest Chromium. It checks a [fixed local MediaCodec clip](../hw-video-decode-stage0/VIDEO02.md) through a one-shot loopback page, Canvas and the final Surface. This is a test of an external decoder with RGBA readback. It does not accelerate normal Chromium video playback.

## Companion APK (physical display and peripherals still unverified)

The companion `Omaroid-Surface-debug.apk` is a locally debug-signed build, not an update to Termux or Omaroid. Only use your own trusted build. Launch **Omaroid Surface Lab** on an unlocked device. Check the UID displayed by the app against the installed package `org.omaroid.surface`. From the extracted directory in Termux run `python3 -I -B launch.py --host-uid UID` with that numeric UID, then return to Surface Lab. Lab 08 failed to connect directly across Android UIDs. Lab 09 transfers an already connected descriptor through Binder. Do not pair these two versions.

Alternatively, on an unlocked tablet, run `python3 -I -B launch.py --desktop --audio` to look up the installed APK, match its bytes against the bundled SHA-256 and request the Android activity with Termux's `am`. If Android blocks background launches, open **Omaroid Surface Lab** manually within 15 seconds. Add `--devkit` for the installed tools and `--play "$HOME/movie.mp4"` for **video only** in a temporary local Chromium window. If the platform restricts package visibility or access to the APK, this verification fails closed. The automatic and manual paths both check the APK and peer UID on connection and reconnection.

For manual startup, replace `UID` with that number and run `python3 -I -B launch.py --host-uid UID --layout extend --audio`. Layout defaults to `single`; use `mirror` for duplication. `--audio` starts a separate output-only PulseAudio server using OpenSL ES. No microphone is enabled. The new shell starts `foot` and the IME and retains its files under `$HOME/.omaroid-surface-home` in Termux (one launcher at a time). It does not import the live desktop's home or settings. Temporary runtime files are not retained.

- **Back** opens the APK menu, or releases capture. Choose keyboard, multi-touch, gamepad mapping, display mode, or a trusted external Android presentation display. The external entry needs `--layout extend` or `--layout mirror`. Android handles display removal. This is video **output**, not USB/HDMI capture.
- **F9** cycles balanced (1920×1280/120), game (1920×1280/144), quality (2560×1600/120), UHD (3840×2160/60), native landscape (3840×2560/60) and eco (1920×1280/60). The Android Surface scales the desktop to the available area. Requests are not measured panel rates. Eco intentionally requests a lower rate. A detached Surface backs off to at most 15 Hz after an unsubmitted ACK until a new submission.
- **F10** toggles relative pointer capture. Touch normally emulates a primary button; multi-touch instead forwards contact IDs to the Wayland seat. The optional gamepad mapping converts stick and D-pad to arrows, A/B/X/Y/Start to Space/Esc/R/Y/Enter. This is not a Linux joystick device. IME works only for clients that enable text-input-v3, not arbitrary terminals, games or X11 clients.
- **Super+Return/G/C/B** open a terminal, Photon Relay, Code or Firefox. Chromium is used for the local player. The new wheel path accumulates fractional ticks per device and axis and resets them on cancellation. **Super+1…9** selects a workspace, **Super+Shift+1…9** moves a window. After removing an extended monitor, select its workspace on the primary. **Super+Q** closes a window, **Super+M** exits the session. Save files first. Closing only the presenter leaves the launcher waiting for reconnection.

Keep the launcher running and reopen the same trusted APK to reconnect. UID verification is not a signature check: do not reinstall apps or change trust while waiting. Termux, launcher or compositor death is not recoverable this way. PRoot is not a security sandbox. Use trusted inputs only. The installed guest's Electron policy may disable sandboxing. This lab does not turn off a sandbox to make an arbitrary browser profile work. `--browser-test` uses a disposable profile and only inherits the installation's existing Chromium flag for its fixed local fixture.

## Transport and display contract

- The Activity registers a Binder rendezvous for its lifetime. Only the UID resolved for `com.termux` may open an endpoint. The Termux helper accepts offers from the verified APK UID and sends a connected `SOCK_SEQPACKET` descriptor to the launcher over a private socket pair. Termux checks `SO_PEERCRED` and the installed APK before the compositor inherits the descriptor. No content travels in a broadcast. Each new pool, including external output and recovery, repeats this check. The test-only same-UID path instead checks its child PID. The helper uses Android's internal `broadcastIntent` interface from `app_process`, tested on API 36 only. Failure does not enable an unauthenticated fallback.
- `prepare.py` adds a mandatory Android backend when `AQ_ANDROID_FD` is present, skips DRM and the nested Wayland parent, and keeps the normal fallback headless implementation. The lab build uses its own SONAME. Do not replace an installed `.so` with this one.
- The host allocates three RGBA hardware buffers and checks the first FD, mapping bounds, offset and row pitch using two marker pixels. This uses a vendor-sensitive `AHardwareBuffer_getNativeHandle` lookup; unsupported layouts fail rather than silently copying frames. A one-time `SCM_RIGHTS` message transfers the planes and input endpoint. The guest imports linear XRGB8888 DMA-BUFs into EGL. The presenter samples the matching Android EGLImages, swaps red and blue and flips the texture vertically.
- Per-frame messages identify a slot and sequence. The guest exports an EGL native acquire fence over `SCM_RIGHTS` when possible, otherwise falls back to `glFinish()`. The presenter queues a GPU wait or waits for a verified sync file. Before acknowledging a successor, it checks the previous draw’s GL completion fence. An unscaled Surface can reuse contents via EGL buffer age, a short damage history and scissoring. A changed, scaled or unknown-age target gets a full redraw. This still involves a GPU pass. Only one submission can be pending. The last acknowledged slot stays locked for Surface restoration until its successor is acknowledged. Explicitly empty damage can schedule the next callback without re-presenting. A detached Surface can acknowledge a retained buffer but cannot report it submitted. Neither a callback nor a successful `eglSwapBuffers` proves physical scanout.
- Focus loss resets held input. On peer loss the backend resets input and replaces the old poll sources through Aquamarine's idle queue. With recovery enabled, a private socket from the launcher carries a newly authenticated endpoint. The guest validates the mode, ring and input socket and replaces the swapchain. Without recovery the isolated compositor exits. The launcher waits for the pool packet outside the compositor before passing the endpoint. Never mix components from different kits.

## Build and evidence

From the repository root with the existing Y900 toolchain cache:

```bash
bash experiments/hw-video-decode-stage0/build_video02.sh
bash experiments/hw-video-decode-stage0/player/build.sh
bash experiments/y900-android-output/ime/build.sh
bash experiments/y900-android-output/game/build.sh --check
bash experiments/y900-android-output/build-guest.sh
bash experiments/y900-android-output/build-host.sh
bash experiments/y900-android-output/package.sh build/deliverables/surface-lab-local
```

This is not a clean-machine bootstrap. `Y900_BUILD` defaults to `build/cpu09` and must contain the GNU 15 Arch sysroot `sys`, `idle/aquamarine` prepared with `tools.prepare_y900_gpu --idle`, matching generated protocol sources and `hwdata.hpp` in `idle-arm`, and the original `full/` Ninja build tree. `build_monitor.py` checks that relinking the cached objects reproduces the pinned binary before rebuilding the monitor and locked-input handlers in the output directory. Never use an untrusted build tree. Set `HYPR_DEPS` to the verified host dependency prefix if auto-discovery is ambiguous. The scripts require Clang, Wayland scanner, `qemu-aarch64-static`, JDK 17, SDK 35, build-tools 35.0.0 and NDK 29. The disposable debug signing key stays outside the distribution. Use a new package output directory.

The ARM64 QEMU test uses memfd stand-ins, not a GPU. `python3 -B experiments/y900-android-output/test_motion.py` tests the timing and sample checks. `python3 -B experiments/y900-android-output/test_lab.py` covers home locking, endpoint handoff, input chronology and game path checks. To verify the [Lab 07 measurements](../../docs/research/2026-12-29-y900-surface-lab-07.md), run `python3 -B experiments/y900-android-output/check_lab07.py build/diagnostics/y900-android-output-20261229-07 build/deliverables/surface-lab-07` (omit the last path to skip hashing the local artifacts). Compare the [Lab 01 functionality receipt](../../build/diagnostics/y900-android-output-20261229-01/result.json) and [Lab 02 measurements](../../build/diagnostics/y900-android-output-20261229-02/result.json). `MESA-LOADER: failed to retrieve device information` was logged even on passing runs. The measurements do not establish physical FPS, input-to-photon latency, energy savings or zero-copy presentation.
