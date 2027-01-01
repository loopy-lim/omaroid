# Video02 — Y900 디코더 출력의 GPU 픽셀 검증

기존 `CodecFrame`의 하드웨어 디코더 선택을 재사용한다. 별도 YUV 디코드나 합성 AHB로 대체하지 않는다. Y900 실기기에서 `c2.qti.avc.decoder`와 Adreno 830으로 직접 확인했다. 호스트의 MP4 검사는 이 하드웨어 검사를 대신하지 않는다.

## 실행

Linux x86-64 호스트에서 JDK 17, Android SDK 플랫폼 35, build-tools 35.0.0, NDK 29.0.14206865, Python 3, FFmpeg(libx264 포함), ffprobe가 필요하다. SDK 기본 경로는 `$HOME/Android/Sdk`이며 `ANDROID_HOME`으로 바꿀 수 있다. 저장소 루트에서:

```sh
experiments/hw-video-decode-stage0/build_video02.sh
```

`build/video02/dist/`에 `video02.jar`, `libvideo02.so`, `video02.mp4`, `run_video02.sh`, `browser02.py`, `check-browser.sh`, `SHA256SUMS`를 만든다. MP4는 일반 플레이어에서도 열 수 있는 무음 H.264 영상이다(320×192, 25 fps, 2초). 호스트에서 FFmpeg로 다시 디코드해 프레임 시각과 색을 검사한다.

직접 빌드한 파일 모두를 **Termux 전용의 새 임시 디렉터리**에 복사한다. Arch 게스트나 공유 저장소가 아니라 Android 13 이상 arm64 Termux에서 해당 디렉터리로 이동한 뒤 실행한다. APK, 루트, 화면 출력, 네트워크가 필요 없다.

```sh
sha256sum -c SHA256SUMS &&
chmod 400 video02.jar libvideo02.so video02.mp4 run_video02.sh &&
timeout 45 /system/bin/sh ./run_video02.sh
```

종료 코드 0과 아래 증거를 모두 확인한다. 시간 초과, 예외, PASS 누락은 실패다.

- `GL_RENDERER=Adreno...`, `hardware=true decoder=c2.qti.avc.decoder`, `PRIVATE AHB 320x192 ...`
- `frame=0 ptsUs=0 RGB= ...`부터 `frame=49 ptsUs=1960000 RGB= ...`까지 50줄. 첫 줄은 빨강·초록·파랑·빨강 순서다.
- `VIDEO02 PASS frames=50 samples=600 EOS=true`

## 무엇을 확인하는가

`MediaExtractor` → `MediaCodec` → `ImageReader(PRIVATE, GPU_SAMPLED_IMAGE)`에서 순서대로 이미지를 받는다. 각 이미지의 시각과 획득 펜스를 확인한 뒤 그 이미지의 `HardwareBuffer`를 JNI로 전달한다. 시스템 EGL에서 `eglGetNativeClientBufferANDROID` → `eglCreateImageKHR` → `GL_TEXTURE_EXTERNAL_OES`로 연결해 4×3 pbuffer에 그린다. `glReadPixels`와 `glFinish` 후에만 버퍼와 이미지를 닫는다. 매 프레임 번호를 네 줄무늬 색에 3진수로 넣어, 이전 프레임이 재사용되거나 순서가 바뀌면 검사가 실패한다. RGB 허용 오차는 채널당 48이다.

이 실험은 오프스크린 검증이다. CPU로 진단용 12픽셀을 읽으며 표시 시각에 맞춰 재생하지 않는다. 내부 복사 횟수, 처리량, 전력, X11 표시, Chromium 가속을 입증하지 않는다.

## Chromium 창까지 이어지는 선택 검사

[Surface Lab 02](../y900-android-output/README.md)의 `--browser-test`는 같은 영상을 320×192로 디코드하고 `--rgba`로 시스템 EGL의 픽셀을 읽는다. `browser02.py`는 127.0.0.1의 임의 포트와 일회성 경로에서 고정된 시험 페이지와 RGBA 50장만 제공한다. 게스트 Chromium의 새 프로필에서 Canvas의 색을 검사하고 별도로 Android `BrowserProbe`가 실제 합성 결과에서 0~49번 색을 순서대로 확인한다. 원래의 Chromium 설정에 `--no-sandbox`가 있는 경우에만 임시 프로필에도 해당 플래그를 쓴다. 이 환경은 신뢰할 수 없는 콘텐츠를 열 용도가 아니다.

전체 클립을 미리 읽고 HTTP로 복사한다. 프레임 간 대기와 검증이 포함되므로 실시간 재생, 저비용 전송, HTML `<video>`의 내장 디코더 가속을 입증하지 않는다. 일반 웹사이트와 사용자 프로필에는 적용되지 않는다.

## Chromium 경계

`termux/omarchy_android.py`의 네이티브 브라우저 실행 경로는 `prefer-h264` 확장과 `--disable-gpu-memory-buffer-video-frames`를 사용한다. H.264 선택은 하드웨어 디코더 선택이 아니다. `experiments/termux-va-batch-sync/`의 기존 실험은 외부 Mesa `tva_bridge.c`의 공유 NV12 복사와 동기화를 바꾸는 패치다. 이 저장소에 Chromium의 디코더나 완전한 VA 드라이버 소스가 있는 것은 아니다.

이전 VA 경로에서 `VaapiVideoDecoder`가 작동해도 프레임 누락은 개선되지 않았다. 이 실험의 시스템 EGL 텍스처는 Arch 게스트 또는 Termux Mesa의 Chromium 컨텍스트에 자동으로 공유되지 않는다. 별도 소비자와 버퍼·펜스 전달을 구현한 뒤 브라우저 내부 디코더, 실제 합성 픽셀, 누락률과 CPU를 함께 비교해야 한다. 기준은 `docs/research/2026-11-13-hw-video-decode-zero-copy.md`를 참고한다.
