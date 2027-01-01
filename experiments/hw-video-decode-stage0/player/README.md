# Player08 — opt-in local AVC video

From the repository root on Linux (Android SDK 35, JDK, FFmpeg/libx264, Chromium):

```sh
bash experiments/hw-video-decode-stage0/player/build.sh
python3 -B experiments/hw-video-decode-stage0/player/check_host.py
```

The host check substitutes FFmpeg for Android and tests the served page in headless Chromium, including 60 canvas draws, a changing row of video pixels, and rejection of wrong Host / missing session credentials. It does not test Android decoding or physical presentation.

Copy **all** of `build/player08/dist/` together into a private Termux directory on Android 13+. From that directory, run one of:

```sh
sha256sum -c SHA256SUMS
python3 -I -B player08.py --trial --timeout 90
python3 -I -B player08.py /absolute/path/to/trusted.mp4 --timeout 7200
```

Open the first stdout line once in guest Chromium sharing Android's loopback network. Treat that random URL as a secret. Reload requires restarting the server. No browser-selected files, URLs, or codec arguments. Interactive playback has pause, replay, fullscreen and seek (restarts from the previous sync frame, skips to the target, resumes). Stop with Ctrl-C or the session timeout. Input scope: trusted local, unencrypted, unrotated 8-bit AVC MP4, even dimensions up to 1920×1080 pixels, normal SDR; video only. No browser-wide acceleration, ordinary site support, or audio.

The Android process requires a hardware decoder, copies strided YUV planes into reusable I420 storage and sends timestamped frames over a pipe and authenticated loopback HTTP. Chromium draws raw `VideoFrame`s into a 2D canvas on animation frames; this avoids shipping RGBA but is not zero-copy. Playback prioritizes showing every frame over catching up by dropping frames. Keep the tab foregrounded.

`--trial` uses a 1280×720, 25 fps, 60-frame moving `testsrc2` MP4. It adds a four-band index marker over 40–60% of viewport height after each canvas draw, for a separate Android surface observer. `#status` reports the decoder and draw count. On success the title is `Player08 - 60 displayed`, stdout ends with `PLAYER08 PASS hardware=true decoder=… size=1280x720 decoded=60 displayed=60`, and the server exits 0. `decoded` counts nonempty MediaCodec outputs including any seek preroll; `displayed` counts successful browser draws, not distinct frames reaching the Android display. The trial validates timestamps, changing canvas pixels, decoder EOS and matching counts. Failure to acknowledge before the timeout exits nonzero.
