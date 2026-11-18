# HW 비디오 디코드 Stage 0 — AHB 체인 계약 프로브 (2026-11-14)

이슈 #5 / `docs/research/2026-11-13-hw-video-decode-zero-copy.md` §2 Stage 0 게이트의 실행체.
판정 근거 영수증: `build/diagnostics/hw-video-decode-stage0-20261114-01/receipt.json`.

## 측정한 것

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
