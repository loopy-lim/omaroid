# Photon Relay

Run `experiments/y900-android-output/game/build.sh` from the repository root. It uses the same guest sysroot, headers and NDK linker as `build-guest.sh`, plus `glslangValidator` and `spirv-val`. The ARM64 executable is `build/game07/game`; the shader is embedded. `build.sh --check` also exercises the shader, controls and scoring using host SwiftShader. Set `SWIFTSHADER_ICD` if its manifest is not `/usr/lib/chromium/vk_swiftshader_icd.json`.

Launch `/run/ao/game` in the Surface Lab guest with the compositor’s Wayland socket and Turnip ICD. Move one lane with A/D or Left/Right. Catch gold diamonds for 10 points and avoid red mines (−20). R restarts and Esc exits.

The Vulkan compute shader renders the full scene into a coherent storage buffer. On supported GPUs the client copies it to a Wayland swapchain. `--shm` forces a copy to release-tracked Wayland shared buffers instead, without replacing the Vulkan renderer. Use it if native WSI hangs or the ICD fails internally. CPU Vulkan implementations use SHM directly.

`/run/ao/game --test` uses automatic steering, a one-second warmup and six seconds of measurement, with a 14-second watchdog. The `GAME` lines report the physical device, presentation path, resolution, completed frames, elapsed nanoseconds, validated frames, observed marker transitions and score. Each counted frame includes Vulkan completion, GPU output checks for the cockpit and HUD, and a Wayland frame callback. This is client throughput, not proof of Android display delivery.

Sample the center of the HUD at `(0.50 × width, 0.10 × height)` in the fullscreen Android image. The rectangle spans normalized x=0.44–0.56 and y=0.06–0.14. Its RGB starts at `#18e4bc` and alternates with `#ff6048` every second of game time, including warmup. Confirm both colors independently at the sink.
