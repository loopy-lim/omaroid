# 하드웨어 비디오 디코딩 zero-copy 설계 — 2026-11-13

목적: 그래픽 가속 격차 등록부에서 유일하게 프로덕션 슬롯이 완전히 비어 있는 **하드웨어 비디오 디코딩**의 실현 경로를 단계별 게이트로 설계한다. GPU renderer 문자열·decoder 이름 확장이 목표가 아니라, 동일 fixture에서의 drop률·CPU 실측 개선만을 수용 기준으로 삼는다(레포 철학 계승).

증거 표기: **[계약]** = 소스·스펙이 요구하는 동작. **[실측]** = 이 기기·세션에서 관측한 사실. **[실측 공백]** = 확인 방법이 정해진 미측정 항목.

선행: [2026-10-12 가속 조사](2026-10-12-y900-graphics-acceleration.md)(VA bridge 병목 분해·zero-copy 후보 원설계), [2026-10-12 성능 검증](../validation/2026-10-12-termux-performance.md)(VA/SW 교차 실측), [batch-sync 실험](../../experiments/termux-va-batch-sync/README.md), [2026-10-20 tearing 조사](2026-10-20-youtube-tearing-investigation.md)(네이티브 1홉 브라우저), [freeze lease](2026-10-21-video-freeze-lease-patches.md).

## 1. 출발 사실 (재확인)

| 항목 | 값 | 증거 |
| --- | --- | --- |
| 현재 기본 경로 | FFmpegVideoDecoder(`kIsPlatformVideoDecoder=false`), 순수 software | [실측] native-fence-desktop 검증 |
| HW 디코더 자체 처리량 | `c2.qti.avc.decoder` 1920×1080 60fps 720프레임 완주(inline 4.94s / SHM 3.42s) | [실측] termux-performance |
| VA bridge 연결 | Chrome 155에서 `VaapiVideoDecoder`, `kIsPlatformVideoDecoder=true`, daemon `c2.qti.avc` 실제 기동 | [실측] 동일 |
| 그런데 성능은 | SW 1.89% 누락 < VA 3.21–3.48% 누락 — **HW가 오히려 나쁨**, 후보 전부 기각(순차 단일 표본 — 반복 교차 검증 아님) | [실측] 2026-10-12 가속 조사 |
| 나쁜 이유 | bridge 버퍼 경로 비용 3건(복사 2 + 중복 동기화 1): MediaCodec→SHM raw NV12 memcpy(≈186.6 MB/s 추정) → VA surface CPU-copy 기본값 `true` → plane별 중복 DMA-BUF sync(수정 패치로 처리시간 42%↓, drop률은 미개선) | [계약+실측] tva_bridge.c 소스 조사·profile1 집계 |
| 운영 우회 | `prefer-h264` 확장(AV1/VP9 차단→SW H.264 유도), `--disable-gpu-memory-buffer-video-frames` | [계약] `termux/browser-performance/`, `omarchy_android.py` |

**판정:** 문제는 디코더 연결이 아니라 **버퍼 경로의 복사·동기화**다. 따라서 다음 시도는 bridge 수정이 아니라 복사 자체를 없애는 경로만 유효하다.

## 2. 설계: AImageReader→AHardwareBuffer→GPU zero-copy

원설계(2026-10-12 조사 §근본적인 zero-copy 후보)를 계승한다. 핵심 전제 [계약]: `AImageReader_newWithUsage(AHARDWAREBUFFER_FORMAT_PRIVATE, AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE)` → MediaCodec 출력 ANativeWindow → `AImage_getHardwareBuffer()`는 CPU-readable NV12를 거치지 않는다. PRIVATE 포맷은 CPU 접근용이 아니며 EGLImage(`EGL_NATIVE_BUFFER_ANDROID`)/Vulkan(`VK_ANDROID_external_memory_android_hardware_buffer`)로 GPU 샘플링된다.

구조적 이점(현재와 비교): 네이티브 브라우저·비디오 모드가 이미 **bionic(native Termux)에서 Chromium을 직접 실행**하므로(1홉, `omarchy_android.py`), MediaCodec·AImageReader·AHB를 추가 프로세스 경계 없이 같은 세계에서 호출할 수 있다. 2026-10-12 당시의 "glibc guest가 bionic API를 링크할 수 없다"는 제약이 1홉 전환으로 무의미해졌다. **[실측 정정 2026-11-14]** 링크는 되지만 **같은 세계 ≠ 데이터 경로 성립**: Termux 네이티브 프로세스에서 MediaCodec 입력 BufferPool 전송은 부패하고(Stage 0 S3), AHB의 EGL import는 시스템(Adreno) EGL 컨텍스트에서만 동작한다(Termux Mesa 불가). 따라서 디코드+소비가 성립하는 세계는 "Termux 네이티브"가 아니라 **app-process(Termux:X11 앱 내)**다.

### Stage 0 — 계약 프로브 (기기, 읽기 전용) — **[실측 완료 2026-11-14]**
- 기기 네이티브 Termux에서: `vulkaninfo`의 `VK_KHR_video_decode_queue`·`VK_KHR_video_codec_h264_decode` 확명 → **[실측] Turnip(freedreno a830v1) 0건. `VK_ANDROID_external_memory_android_hardware_buffer`도 부족. Vulkan 디코드·Vulkan AHB import 경로 소멸. 잔존 후보는 Venus(vtest)뿐(미측정).**
- AImageReader(PRIVATE, GPU_SAMPLED_IMAGE) 생성 → **[실측] PASS**(Termux 네이티브에서 안정 재현) → MediaCodec `setOutputSurface` → 1프레임 디코드 → **[실측] FAIL: 디코더 능력이 아니라 Termux 네이티브 프로세스→미디어 서비스 간 BufferPool/BlockPool 교차-프로세스 전송 부패(`registerSender error 4` → `received corrupted work items`, surface·byte-buffer 양쪽 동일). app-process 외에는 MediaCodec 데이터 경로가 성립하지 않음** → `AImage_getHardwareBuffer` 측정 불가 → `eglCreateImageKHR(EGL_NATIVE_BUFFER_ANDROID)` → FBO 샘플링은 **합성 AHB baseline(RGBA_8888+CPU 패턴 기록)으로 분리 측정: [실측] 시스템(Adreno) EGL에서 전 단계 PASS — 기록 패턴 (255,32,32)이 `GL_TEXTURE_EXTERNAL_OES` 샘플→readPixels에서 정확 재현. Termux Mesa EGL에서는 `EGL_ANDROID_image_native_buffer` 부재로 FAIL(0x300C).**
- 수용: 프로브 전 항목 통과 → **미충족(S3/S4 환경 차단)**. 기각: AHB GPU import 불가(드라이버·usage 조합)면 이 설계 전체 폐기, Venus 경로만 남음 → **기각 조건 반증됨(시스템 EGL에서 import 실증)**.
- **판정: 폐기 아님. Stage 1은 두 제약 하에 진행 — (1) MediaCodec 구동은 app-process(Termux:X11 앱 내)에서, (2) AHB 소비 GL 컨텍스트는 시스템(Adreno) EGL(Termux Mesa 불가).** 영수증: `build/diagnostics/hw-video-decode-stage0-20261114-01/receipt.json`, 프로브: `experiments/hw-video-decode-stage0/`.

### Stage 1 — 네이티브 데모 (Chromium 밖)
- 네이티브 Termux에서 MediaCodec 1080p60 H.264 디코드 → AHB → GPU 합성 → Termux:X11(`:20`) 전체화면 출력. Chromium 무관.
- 측정: decoder CPU%(`/proc` 누적), 표시 cadence(프레임 타임스탬프), 대조군 = 동일 영상 SW 디코드(`ffmpeg` 출력 AHB 없이 SHM→GPU upload).
- 수용: CPU 우위 + cadence 악화 없음 + 프레임 내용 게이트(레포 녹색 픽셀 관례 — 검사용 CPU readback은 **진단 경로로만** 별도 두고 기본 파이프라인에 넣지 않는다).
- 기각: CPU 우위 미확보 시 폐기. acquired image 수·release fence 관리 실패로 decoder pool 봉쇄 재현 시에도 폐기(원문 위험 계승).
- 위험 [계약]: vendor stride/modifier/fence 수명을 소비자에게 정확히 전달해야 한다. AHB handle의 AF_UNIX 전달(`AHardwareBuffer_sendHandleToUnixSocket`)은 ahb-wsi 실험이 이미 실증한 통로다[실측](`experiments/termux-x11-ahb-wsi/`).

### Stage 2 — 표시 통합 (비디오 모드)
- Stage 1의 디코더 AHB를 Termux:X11 1255 modifier 소켓 프로토콜로 present(ahb-wsi의 전송 계약 재사용). 비디오 전체화면은 `omaroid-video-direct` 1홉 모드와 같은 자리.
- 수용: 디코드→표시까지 CPU copy 카운터 0(계측 삽입으로 증명), seek·resize·teardown·재생 재개 안정.
- 기각: CPU copy 카운터 0 미달, 또는 seek·resize·teardown·재생 재개 불안정 시 경로 폐기.
- 비목표: 일반 데스크톱 창 모드 통합(비디오 모드 먼저).

### Stage 3 — Chromium 통합
- 정석: tva bridge(`lfdevs/mesa-for-android-container`)의 VA surface 경로를 CPU-copy 기본값 대신 AHWB direct 경로로 — upstream bridge 수정. 버퍼 경로 비용 3건 중 나머지(SHM memcpy, plane sync)도 이 경로에서 소멸한다.
- 수용: 동일 형태 fixture(YouTube 1080p60 + Code 저장 15회 동시, 약 183초 — 성능 검증 표와 같은 조건)에서 baseline **0.690%**(11,012frame/76drop) 대비 drop 악화 없음 **및** decoder 관련 CPU 감소. `kIsPlatformVideoDecoder=true`는 필요조건일 뿐 수용 기준이 아니다. (native-fence-desktop의 0.7934%는 저장 20회·4K HiDPI 동시사용 fixture 값이라 이 게이트의 baseline으로 쓰지 않는다.)
- 기각: drop률 악화 또는 stale GPU surface(한 시점 픽셀 비교로 전부 검증 안 됨 — seek/resize/loop 재시작 포함, 원문 계승).

### 인코더 (범위 밖 명시)
녹화·스트리밍 수요가 확정되면 `c2.qti.avc.encoder` MediaCodec 인코더 브리지를 별도 문서로. 이 문서의 게이트·롤백 구조만 재사용한다.

## 3. 비목표 / 함정

- **decoder 이름·`kIsPlatformVideoDecoder` 획득 = 가속.** 2026-10-12 실측이 정확히 반증한 함정.
- **CPU sync 제거·cache flush 생략으로 "성능" 만들기.** 동기화 계약 위반은 stale frame(레포 기각 사례: KGSL GBM 9.945% + 색 뒤섞임).
- **guest(glibc)에서 bionic AHB 직접 링크.** 원문 제약 계승 — native 경계 안에서만.
- **AHB PRIVATE의 CPU readback을 기본 파이프라인에 포함.** 디버그 게이트 전용.
- **Stage 건너뛰기.** 각 Stage의 기각은 이전 Stage로의 회귀가 아니라 경로 폐기다.

## 4. 다음 행동

1. ~~Stage 0 프로브~~ **완료(2026-11-14)** — 판정: 폐기 아님, 제약 2건 확정(MediaCodec=app-process, AHB 소비=시스템 EGL). `experiments/hw-video-decode-stage0/`·영수증 참조.
2. Stage 1 데모 실험 디렉터리(`experiments/` 관례: README에 본 문서 게이트 인용) — **app-process 안에서** 디코드(Termux:X11 앱 또는 별도 얇은 호스트 앱) → AHB → 시스템 EGL 샘플링 구조로 설계 변경 필요. Stage 0의 Termux 네이티브 프로브 체인은 사전 지식(링커·gralloc·EGL 계약)으로 재사용.
3. ~~Turnip VK video 확장 확인~~ **[실측] 부재 확정**. Venus(vtest) 경로만 잔존 후보 — 측정 기회 있을 때 별도 등재.

롤백: 전 단계 실험 경로 한정, 기본 설정·설치 불변(레포 관례).
