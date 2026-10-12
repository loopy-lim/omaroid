# Loopy Wayland host

The started Android session service owns this rootless Wayland display. Sway is the
desktop compositor; this host presents its nested Wayland output on Android. The primary
Android output uses EGL/OpenGL ES 2 scene composition with a CPU fallback. Linux Sway
and the default guest apps continue to use software rendering and `wl_shm` buffers.
An Android `Surface` is an attachment, independently of the guest lifetime. The JNI library is
`loopy_wayland`; the Java entry points are `dev.loopy.desktop.NativeBridge.start`, `stop`,
`key`, `pointer`, `frameCount`, `diagnostics`, `setClipboard`, `getClipboard`, and `clipboardRevision`. `start` receives an existing Surface and
an absolute socket path in the app's private files directory. `stop` joins the owning
worker, closes Wayland clients and removes the socket before the window reference is
released. The service uses `startHeadless(socketPath,width,height)`,
`attachSurface(surface)` returning an attachment token, and `detachSurface(token)`.
Detaching releases only that window reference: the socket, clients, last valid geometry,
bounded snapshots, clipboard and frame callbacks remain active. A new Surface attaches
to the same display; a stale token cannot detach the newer window, even after a session
restart. An abandoned native window falls back to headless output and reports the
presentation error in diagnostics rather than disconnecting the Linux desktop.
`scroll(x,y,horizontal,vertical)` forwards both genuine Wayland axes. Input is ignored
while detached and queued/held input is released when the attachment is removed.
`frameCount` counts host frame processing, including headless frames; it is not proof of
Android presentation. Activity stop/destruction detaches its Surface, while explicit
session stop collects the guest and then shuts down the host. Linux HOME is separately
bound to persistent app storage and is initialized only once from regular bundle files.

Build from the repository root:

```sh
./dev/native-build
CARGO_HOME="$PWD/build/cargo-home" cargo test --manifest-path native/wayland-host/Cargo.toml --locked
```

The keypad protocol test also requires a host `libxkbcommon` shared library. Set
`LOOPY_TEST_XKBCOMMON` to its absolute path if the system cannot find it. This verifies
the actual delivered keymap FD with an XKB consumer, including NumLock and Shift,
and does not add a dependency to the Android runtime. Guest NumLock starts off and
changes on delivered NumLock keys; Android physical keyboard meta/LED state is not
automatically synchronized on connection.

Output: `build/native/arm64-v8a/libloopy_wayland.so`, with a SHA-256/source receipt next to it.
The build uses Android NDK **27.1.12297006**, API **28**, and the installed Rust ARM64 Android target.
With this NDK, the linker receives both `max-page-size=16384` and `common-page-size=16384`.
The temporary ELF must have 16KiB LOAD alignment and an aligned RELRO end before publication;
the receipt binds the binary to the unchanged set of 28 build inputs. APK packaging checks
every native ELF, including the supervisor and both PRoot executables. These checks do not
establish execution on an actual 16KiB kernel; the current Android VM uses 4KiB pages.
`Cargo.lock` pins every transitive dependency. Direct dependencies: `wayland-server 0.31.14`,
`wayland-protocols 0.32.13` (server feature), `libc 0.2.186`, and build-only `cc 1.2.65`.
The default Rust Wayland backend is used. The resulting ELF uses Android's
`libandroid.so`, `libEGL.so`, `libGLESv2.so`, `libdl.so`, and `libc.so`;
it needs neither `libwayland` nor `libffi`.

Supported globals are `wl_compositor v4`, `wl_shm v1`, `xdg_wm_base v1`, `wl_output v2`,
`wl_seat v5`, `wl_subcompositor v1`, and `wl_data_device_manager v3`. They cover foot's
mandatory startup interfaces. The host handles one visible toplevel, configure/ack,
synchronized child surfaces, keyboard focus and a basic US XKB keymap, pointer buttons
and horizontal/vertical scrolling. Run foot with `-o csd.preferred=none` for the first terminal.
Unsupported optional protocols are not advertised. Popups and drag-and-drop are rejected;
the host contains no desktop-shell policy or IME composition. Guest EGL/DMA-BUF,
explicit synchronization and general guest hardware 3D are not implemented by this
output renderer. A separate conditional VirGL guest probe does not change that boundary.
An xdg toplevel unmap resets configure/ack state. A subsequent bufferless initial commit
receives a fresh configure; the previous mapping's acknowledgement cannot authorize it.
The worker detects changes in the existing Android native window's dimensions without
a new JNI call or a session restart. It sends a fresh xdg configure and output mode/done,
repaints the retained image at the new extent, and clips or clears pixels while waiting
for the client's resized buffer. Up to 64 unacknowledged configure serials per surface
are retained; acknowledging a serial consumes it and all older serials. A transient
zero extent from a non-Android test target pauses buffer reads and rendering. An Android
window reporting an invalid extent retains the last valid geometry and requests a draw
so an abandoned producer exposes a presentation error and returns to headless output.
Each valid output extent remains subject to the 64 MiB CPU frame limit.

The worker submits ordered shared-memory snapshots, including synchronized subsurfaces,
to the GLES renderer. The shader converts BGRA to RGBA, respects premultiplied alpha,
and clips layers to the output. High-precision fragment texture coordinates preserve
high-resolution text; if fragment `highp` is unavailable, layers or outputs exceeding
1024 pixels in either dimension use the CPU fallback. EGL initialization or rendering
failure also selects CPU for that attachment, retaining the reason in diagnostics.
Successful frames unbind the context; failure destruction unbinds it before releasing
EGL objects. A new attachment can initialize its own renderer. Diagnostics distinguish
`renderer=gles glVendor=... glRenderer=...`, `renderer=cpu reason=...`, and headless output.
An Android GLES provider may itself be software, so the API path and GL identity do not
prove physical GPU performance or guest 3D acceleration.

The source requirements of Sway 1.10.1 with wlroots 0.18.2's nested Wayland backend fit
these globals. Use `WLR_BACKENDS=wayland`, `WLR_RENDERER=pixman`, and `WLR_WL_OUTPUTS=1`;
SHM allocation is selected from the backend/renderer capabilities without an allocator
environment override. The host composites `wl_pointer.set_cursor` SHM surfaces over
the retained desktop image, allowing cursor motion without another guest desktop
frame. Cursor role, focused-client enter serial, hotspot, hide and destruction are
validated. The existing Sway software-cursor setting remains supported; Omarchy uses
the independent cursor path. This source behavior needs acceptance on its exact APK.
Android reports the attached display's actual refresh rate (up to the requested
144 Hz); the Wayland mode and nanosecond frame deadline follow that rate. Display
mode requests and input wakeups do not themselves prove sustained 60/144 fps.
wlroots uses POSIX `shm_open`, so the guest needs a writable `/dev/shm` binding.
The nested backend does not bind the parent's clipboard or text-input protocols;
Android clipboard and Unicode IME require a separate bridge to Sway's inner display.
The parent output is scale 1 with a normal transform; nested desktop scaling is Sway's
own rendering policy. Parent viewporter, decoration, presentation and output naming
extensions are optional. These are source compatibility findings; Android Sway runtime
acceptance remains an APK/VM test.
The native clipboard JNI bridge offers Android text through real Wayland data offers and
captures focused guest selections through `wl_data_source.send`. Java owns focus-gated
Android ClipboardManager access. Text is UTF-8, at most 64 KiB; transfer FDs are nonblocking,
serviced by the host worker, and closed on a 500 ms deadline or session stop. Unsupported
MIME, invalid UTF-8, oversized and stalled reads retain the last successful text. Revisions
change only when the text changes. JNI uses GetStringRegion/NewString with UTF-16, preserving
emoji and embedded zero. Successful text survives a deliberate stop/restart; client
connections and pending transfers do not.
Selection changes require a recent keyboard/pointer serial actually sent to the focused
client, and the source must belong to that client. Clipboard jobs accept only pipe/socket
FDs; at most eight jobs and eight new jobs per dispatch tick are allowed. Guest offer
receives use the same bounded UTF-8 relay and deadline as Android clipboard transfers.

`wl_shm` buffer dimensions, format, offset, stride, pool length, resize, and extent are
validated. Sparse pool file extents may be up to 1 GiB, accommodating foot 1.22.3's 512 MiB
pool. Each buffer snapshot and the aggregate retained snapshots are limited to 64 MiB.
Only the actual buffer span is read from its file offset; the unused prefix and pool
extent are never allocated or copied. ARGB8888 and XRGB8888
are accepted; both source and Android output stride are independent. Source bytes are
read into an owned snapshot with bounded `pread`, which safely returns an error if a
client truncates its pool rather than exposing Android to `SIGBUS` from a client-owned
mapping. ARGB premultiplied alpha is composited, and BGRA source bytes are converted to
Android RGBA. Every submitted buffer is released once after its snapshot is copied;
unchanged released buffers are not reread. Frame callbacks are paced at 16 ms and stop
when the display worker stops. There is no continuously running renderer after stop.
The host permits eight live clients, 512 objects per client and 1024 total objects,
32 shared-memory FD owners, 64 surfaces, 64 outstanding frame callbacks per surface,
and 16 keyboard/pointer/output/data-device objects of each kind. Pool FD ownership stays
counted while buffers retain a destroyed pool. Surface destruction and host shutdown
break the reverse references between surface and role objects so buffers and FDs are
released. Protocol rejection posts an error on the existing creator and records the
disconnect reason; it does not leave a newly created object without userdata.
The input inbox holds at most 256 events. Overflow discards the old queued generation
and requests release-all before newer input is processed. JNI and worker boundaries
catch Rust panics, global locks recover poisoned state, and worker creation is fallible.

The pinned PRoot runtime uses both `PROOT_NO_SECCOMP=1` and
`PROOT_ASSUME_NEW_SECCOMP=1`: the latter selects the modern Android syscall-event ordering
even when PRoot's own seccomp acceleration is disabled. The app-UID VM receipt confirms
`getcwd` works before foot is launched; missing this ordering flag previously returned
`Function not implemented` before any Wayland connection.

Host tests exercise validated byte layouts, truncation, and the actual Wayland socket
protocol: registry bindings, xdg configure/ack, SCM_RIGHTS shared memory, concrete rendered
pixels, release/callback ordering, subsurface composition, clipboard selection offers,
keyboard/modifier events, pointer/scroll events, input release, both clipboard transfer
directions, unchanged-text revisions, read timeout, oversized/invalid UTF-8, and UTF-16
emoji/size boundaries. Regressions also cover sparse large-offset buffers, rejected
resource creation, client/object/FD caps, role-cycle cleanup, lost key-up recovery,
duplicate pointer buttons, xdg unmap/remap configure and acknowledgement, desktop
Shift/Control/Alt/Super/Caps modifiers and pointer coordinates, live output resize,
consecutive resize acknowledgements, zero-extent recovery, resize during unmap, pending
configure limits, headless client/frame continuity, retained-image reattachment, stale
attachment tokens, abandoned-window recovery, horizontal/vertical scroll, valid input clipboard serials, stalled guest offer FDs,
panic boundaries, poisoned locks, and ordered/clipped CPU scene fallback. The standalone
Android GLES probe checks real pixel readback, premultiplied layers, clipping, and 4096
alternating one-pixel columns; APK tests check displayed Surface pixels and reattachment.
Host tests and a
cross-build do not prove a terminal rendered on Android; APK/VM receipts own that evidence.

Primary API references:

- [wayland-server](https://docs.rs/wayland-server/0.31.14/wayland_server/)
- [wayland-protocols xdg shell](https://docs.rs/wayland-protocols/0.32.13/wayland_protocols/xdg/shell/)
- [Android NDK Native Window](https://developer.android.com/ndk/reference/group/a-native-window)
- [foot 1.22.3 protocol requirements](https://codeberg.org/dnkl/foot/src/tag/1.22.3/wayland.c)
- [foot 1.22.3 OSC52 security default](https://codeberg.org/dnkl/foot/src/tag/1.22.3/config.c#L3314)
- [foot 1.22.3 focused OSC52 clipboard writes](https://codeberg.org/dnkl/foot/src/tag/1.22.3/osc.c#L27)
- [wlroots 0.18.2 parent registry requirements](https://gitlab.freedesktop.org/wlroots/wlroots/-/blob/0.18.2/backend/wayland/backend.c)
- [wlroots 0.18.2 nested output lifecycle and SHM buffers](https://gitlab.freedesktop.org/wlroots/wlroots/-/blob/0.18.2/backend/wayland/output.c)
- [wlroots 0.18.2 POSIX SHM allocation](https://gitlab.freedesktop.org/wlroots/wlroots/-/blob/0.18.2/util/shm.c)
- [wlroots 0.18.2 nested keyboard forwarding](https://gitlab.freedesktop.org/wlroots/wlroots/-/blob/0.18.2/backend/wayland/seat.c)
