# HW 비디오 디코드 Stage 0 — AHB 체인 계약 프로브 (2026-11-14)

이슈 #5 / `docs/research/2026-11-13-hw-video-decode-zero-copy.md` §2 Stage 0 게이트의 실행체.
판정 근거 영수증: `build/diagnostics/hw-video-decode-stage0-20261114-01/receipt.json`.

## Y900 후속 검사: Android 런타임에서 실제 프레임 디코드 (2026-12-29)

`CodecFrame.java`는 네이티브 라이브러리를 직접 로드하지 않고 Termux UID에서 `/system/bin/app_process`와 공개 Android API를 사용한다. Y900에서 `c2.qti.avc.decoder`의 하드웨어 가속 여부와 고정 H.264 입력의 출력 시각을 확인했다. 5회 모두 176×144 프레임의 9개 지점에서 빨강을 확인했고(마지막 YUV 81, 90, 240), 별도 `ImageReader(PRIVATE)` 경로에서 GPU 샘플링 용도의 176×144 `HardwareBuffer`를 받았다. **두 경로는 별도 디코드다.** AHB 자체의 픽셀, EGL 가져오기, Chromium 재생, 전력, 1080p60은 확인하지 않았다. 아래 S3 실패는 기존 네이티브 경로의 결과다.

호스트에서 Android SDK 35와 JDK 17로 빌드한다.

```bash
out=$(mktemp -d)
jar="$ANDROID_HOME/platforms/android-35/android.jar"
javac --release 11 -cp "$jar" -d "$out" CodecFrame.java
"$ANDROID_HOME/build-tools/35.0.0/d8" --lib "$jar" --min-api 30 --output "$out/codec.jar" "$out/CodecFrame.class"
sha256sum fixture_frame.h264
```

입력 SHA-256은 `92b6462439e790789f3db8f1c541f266a7d266e2de67e914d6d4d5c42e98222d`다. 직접 빌드한 jar와 검사한 입력을 Termux 전용 임시 폴더에 복사하고 읽기 전용으로 만든 뒤 그 폴더에서 실행한다. APK 설치나 화면·카메라 접근은 필요 없다.

```bash
CLASSPATH="$PWD/codec.jar" /system/bin/app_process /system/bin CodecFrame "$PWD/fixture_frame.h264"
```

## Video02: 같은 디코드 버퍼를 GPU로 읽기

후속 [Video02 검사](VIDEO02.md)에서는 320×192 H.264 클립 50장을 `c2.qti.avc.decoder`로 디코드한 뒤 바로 그 PRIVATE AHB를 시스템 EGL의 외부 텍스처로 가져왔다. Y900의 Adreno 830에서 매 프레임 12지점의 색과 시각, 순서, EOS를 검사했다. 별도 Chromium 창 시험은 이 디코더에서 읽어낸 RGBA를 Canvas로 복사한다. 브라우저 자체 디코더의 변경이나 zero-copy 경로는 아니다.

## 기존 네이티브 경로에서 측정한 것

Termux 네이티브 프로세스(untrusted_app)에서, Android 미디어/그래픽 사설 라이브러리를
절대경로 LD_PRELOAD + libhwui 심볼 shim으로 적재해 6단계 체인을 측정한다(빌드·실행 전부
기기 안, 읽기 전용):

| 단계 | 내용 | 결과 |
| --- | --- | --- |
| S1 | Turnip `vulkaninfo` VK video/AHB 확장 | 0건 — Vulkan 경로 소멸 |
| S2 | `AImageReader_newWithUsage(PRIVATE, GPU_SAMPLED_IMAGE)` | PASS |
| S3 | MediaCodec 디코드→렌더(surface·byte-buffer 양쪽) | FAIL — 입력 BufferPool 교차-프로세스 부패(`registerSender error 4` → `received corrupted work items`). 디코더 능력 아님 |
| S4 | 디코더 출력 AHB 획득 | 측정 불가(S3 의존) |
| S5 | AHB→EGLImage(합성 RGBA_8888 baseline, CPU로 패턴 기록) | 시스템(Adreno) EGL PASS / Termux Mesa FAIL(`EGL_ANDROID_image_native_buffer` 부재) |
| S6 | `GL_TEXTURE_EXTERNAL_OES` 샘플→readPixels | PASS(시스템 EGL) — 기록 패턴 (255,32,32) 정확 재현 |

판정: **기각 조건 미충족**(AHB GPU import는 시스템 EGL에서 완전 동작)·**수용 조건 미충족**
(S3 환경 차단). Stage 1은 두 제약 하에 잔존 — (1) MediaCodec은 app-process에서,
(2) AHB 소비 GL은 시스템 EGL(Termux Mesa 불가).

## 파일

- `probe_ahb_chain.c` — 프로브 본체. dlopen/dlsym 완전 동적 바인딩(NDK 헤더 불필요).
  S3 실패 시 합성 AHB baseline으로 폴백해 S5/S6 축을 코덱과 독립 측정.
- `gen_fixture.py` — ffmpeg로 QCIF red 1프레임 H.264(Annex B) 생성 → `h264_fixture.h`.
- `shim_app_symbols.cpp` — libhwui가 요구하는 app-process 전용 심볼(`createHeifDecoder`) 스텁.
- `iterate_preload.sh` — 링커 에러로부터 LD_PRELOAD 체인을 자라나게 하는 헬퍼.
- `run_on_device.sh` — 기기 측 원스톱 실행(S1 grep + shim/probe 빌드 + 본 실행·대조 실행).

## 노브

`STAGE0_EGL=system|mesa`(기본 mesa), `STAGE0_SURFACE=0`(byte-buffer 진단),
`STAGE0_CODEC=<이름>`, `STAGE0_SONAME=1`(soname dlopen 실험 — Termux 스텝 lib에 가로챙김).

## 함정 기록 (재탐방 방지)

- `AHardwareBuffer_Desc`의 `format`은 **uint32(오프셋 12)**, `usage`은 uint64(오프셋 16).
  uint64 format으로 기술하면 gralloc이 format 0/usage 1을 받아 `UNKNOWN_ERROR`.
- `eglCreateImageKHR(EGL_NATIVE_BUFFER_ANDROID)`의 EGLClientBuffer는
  `eglGetNativeClientBufferANDROID()` 변환 결과여야 한다. `AHardwareBuffer*` 직접 전달은 0x300C.
- 부패 BufferPool 상태의 codec stop/delete는 binder에서 블록 — 프로브는 누수 후 진행.
- Termux prefix의 `libandroid.so`/`libbinder_ndk.so`/`libmediandk.so` 스텝 lib가 soname
  dlopen을 가로챈다. 시스템 실체는 절대경로 preload로만 확보.
