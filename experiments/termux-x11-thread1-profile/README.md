# Termux:X11 Thread-1 3항 계측 — 스캐폴드

목적: 현재 최대 상시 CPU 소비처인 Termux:X11(LorieNative) `Thread-1`의 비용을
[A. 계측 실험](../../docs/research/2026-10-20-termux-x11-thread1.md) §2A/§3에 따라
3항(AHB present 관리 / X11 wire·texture 업로드 / fence·sync 대기)으로 분해한다.
이 디렉터리는 실험 설계·스캐폴드다. **계측 빌드가 아니며 실측 수치를 담지 않는다.**

증거 표기: **[계약]** = 핀된 소스가 요구하는 동작. **[실측]** = 기기 관측(출처 문서).
**[미구현]** = 이 스캐폴드가 아직 하지 않는 일.

## 1. 근거 (재인용, 재해석 금지)

| 관측 | 값 | 출처 |
| --- | --- | --- |
| Thread-1 CPU | 86–96% (AHB present 관리, 119.6 FPS·present GPU offload 435/435 유지 중 = 활동 조건) | tearing 조사 §3 [실측] |
| 커널 비중 | 세션 idle 기준, 10초 창 6.41s CPU 중 **sys 6.37 / user 0.04 (99.4% 커널)** | thread1 문서 §4 [실측], receipt `build/diagnostics/gpu-defaults-deploy-20261020/13-thread1-sample.json` |

판정(문서 계승): 지배 항은 유저스페이스가 아니라 **커널 경로**(AHB dma-buf ioctl/fence/binder)다.
따라서 카운터는 함수 호출 횟수와 함께 소요 µs를 잡고, 빌드 후 분해는 시스템콜 단위로 읽는다.

## 2. 삽입 지점 [계약] — 핀 `fa3a8b430e2896a19f44c99a9cb056254615ae06`

`lorie/src/main/cpp/lorie/` 기준. 모든 줄 번호는 위 핀 커밋 대조로 이 스캐폴드 작성 시점에 확인했다.
2026-11-14 패치 작성 시 핀 소스 전수 재대조 — 전 지점 일치 (정정 없음).

| 축 | 위치 | 무엇을 세는가 |
| --- | --- | --- |
| (공통) 5초 창 집계 | `InitOutput.c:563-572` `gpuCopyAttempts/gpuCopyOffloads` + 로그 | 기존 present 통계와 같은 창·같은 리셋 패턴을 재사용한다. 로그 I/O 왜곡 완화를 위해 파일 싱크는 세션 종료 시 덤프(§4) |
| ① AHB present 관리 | `InitOutput.c:923,929,935,959,966,1011` (`gpuCopyAttempts++` 분기들) | present 시도·경로별 분기 횟수, 분기별 소요 µs(clock_gettime MONOTONIC) |
| ② wire·texture 업로드 | `buffer.c:448,456`(EGLImage import) vs `buffer.c:464-470` `LorieBuffer_bindTexture`의 `glTexSubImage2D`(raw FD CPU 업로드) 분기 | 업로드 경로별 횟수·bytes(stride×height)·µs |
| ②′ AHB handle 수신 | `buffer.c:371-380` `LorieBuffer_sendHandleToUnixSocket` | 소켓 수신 횟수·µs (binder 인접 경로) |
| ③ AHB 수명 | `buffer.c:182,310,430` `AHardwareBuffer_release` (획득은 refcount 전달로 분산) | release 횟수·µs — ioctl 밀도의 근사 |
| ③′ fence | `renderer.cpp:42-46` `waitForFence` → `eglClientWaitSyncKHR`(**43**) + `xshmfence.c:30-32` `xshmfence_await` 디스패처 | 대기 횟수·µs — 2026-11-14 핀 소스 대조로 확정(근거는 아래) |

주의 [계약]: `AHardwareBuffer_acquire/release`는 커널 ioctl을 직접 호출하지 않는다(refcount).
ioctl 밀도의 실측은 계측 빌드에서 `strace -c -p <tid>`를 병행한다(thread1 §4 지침).

### ③′ fence 대기 지점 확정 근거 (2026-11-14, 핀 소스 대조 — 게이트 충족)

- **블로킹 대기의 실체는 EGL fence다**: `renderer.cpp:42-46` `waitForFence` —
  `eglClientWaitSyncKHR(egl_display, fence, flags, FENCE_TIMEOUT_NANOS)` at
  `renderer.cpp:43`, 타임아웃 100 ms(`FENCE_TIMEOUT_NANOS`, `renderer.cpp:40`).
  present 파이프라인의 fence 대기 3곳이 이 한 함수로 수렴한다:
  `applyPendingGpuCopies`의 GPU copy 완료 대기(`renderer.cpp:872`),
  redraw 완료 fence(`renderer.cpp:1048`, "Wait until root window drawing is finished"),
  swap 후 prepare fence(`renderer.cpp:1066`).
- **`xshmfence_await`(lorie/xshmfence.c:30-32)는 이 핀에서 사경로다**: xserver 서브모듈
  (핀 `65d790bd208ec380b196eb98f144abb0b32e334d`) 전체에 호출부가 없다 —
  `miext/sync/misyncshm.c`는 trigger/reset/query/map/unmap만 사용(54, 64, 74, 116-117, 131, 151행),
  present fence는 콜백 방식(`present/present_fence.c:119-125` `present_fence_set_callback`).
  계기는 남겨서 "항상 0" 관측이 이 주장의 런타임 확인이 되게 한다.
- **present의 GPU copy 완료 대기는 블로킹이 아니다**: lorie의 xserver 패치는
  "poll for completion instead of blocking"(`patches/xserver.patch`, present_execute 경로) —
  폴링 자체는 ①의 분기 µs에 포함되고 ③′에서 제외.
- 두 사이트(eglClientWaitSyncKHR·xshmfence_await)는 스키마의 단일 `fence_waits`/`fence_wait_us`로
  합산 집계된다(스키마가 추가 카운터를 금지). 사이트별 분리가 필요하면 strace 병행(§2 주의).

## 3. 카운터 출력 규격

5초 창 집계가 `counters.schema.json` 형식으로 덤프된다. 한 파일 = 한 세션,
`windows[]` 배열에 창별 기록. 스키마의 카운터 필드는 위 3축 대응이며 이외 카운터를
추가하지 않는다(측정 프레임 유지). 단 창 식별 부기(`window_index`·`window_seconds`·
`thread` 스냅숏)는 측정값이 아닌 식별 정보로 허용한다.

## 4. 측정 왜곡 방지

- 파일 싱크는 메모리 누적 → **세션 종료 시 1회 덤프**(thread1 §2A 위험 항목 계승).
- 로그 출력은 기존 5초 INFO 로그 한 줄 유지, 창별 상세는 덤프 파일만.
- 계측 빌드의 오버헤드 자체를 측정한다: stock APK와 계측 APK의 Thread-1 CPU%를
  동일 idle 조건에서 먼저 비교한다(차이가 크면 카운터를 줄인다).

## 5. 수용 / 기각 (thread1 §3 원문 계승)

- **수용**: idle/scroll/video 3조건에서 Thread-1 CPU%가 3항으로 분해되고 지배 항이 ≥50%로 식별된다.
- **기각**: 3항 합이 Thread-1 CPU의 50%에 못 미치면 분해 프레임을 폐기하고 대안(Perfetto/system-wide trace)을 재검토한다.
- **롤백**: 계측 APK 제거 후 stock Termux:X11 APK 복귀(비파괴 교체 관례 — 현재 설치본 백업 후 배포).

## 6. 빌드·배포 경로 — 계측 APK 레시피 (2026-11-14 작성, 빌드 실행 전 단계까지)

패치 파일: `termux-x11-thread1-counters.patch` (이 디렉터리). 검증 헬퍼: `verify_patch.sh`.
아래 단계의 경로·버전은 핀 소스(`fa3a8b4…`)와 호스트(x86_64 Linux) 실측 기반이며,
**레시피 작성 시점에 빌드는 실행하지 않았다**(과제 범위: 패치+레시피).

### 전제 도구 (호스트 실측)

| 도구 | 요구 | 호스트 상태 |
| --- | --- | --- |
| JDK 17+ | gradle 9.8.0 래퍼 구동(`gradle/wrapper/gradle-wrapper.properties`) | openjdk 17.0.2 (mise). AGP 9.3.1이 더 높은 JDK를 요구하면 `mise install java@21`로 교체 |
| Android SDK | `~/Android/Sdk`, 라이선스 승인(`yes \| sdkmanager --licenses` 1회) | 있음. `platforms;android-34`(compileSdk 34, `lorie-app/build.gradle`), `ndk;29.0.14206865`, AGP용 cmake/build-tools는 첫 빌드 시 AGP가 자동 설치 |
| git·patch·python3·bison·bash | 소스·서브모듈 확보, CMake configure(`find_package(Python3/BISON)`, `target_apply_patch`가 bash+patch로 xserver 패치 적용) | 전부 있음 |
| 네트워크 | 첫 gradle 실행 시 google()/mavenCentral()/jitpack 의존성 + gradle-9.8.0 배포본 다운로드 | 1회 필요 |

NDK 주의: 이 저장소 그래픽 체인의 NDK 27.1.12297006는 Mesa/Turnip 빌드용
(`../termux-x11-ahb-wsi/README.md`). Termux:X11 소스는 `lorie/version.gradle`의
`termuxX11NdkVersion = "29.0.14206865"`가 단일 진실 원천이라 이 빌드는 NDK 29.0을 쓴다.

### 단계

1. **소스 확보** — git이어야 한다(`version.gradle`이 `git rev-parse`로 버전명을 만들고,
   서브모듈 핀이 gitlink로 기록됨):
   ```
   git clone https://github.com/termux/termux-x11
   cd termux-x11 && git checkout fa3a8b430e2896a19f44c99a9cb056254615ae06
   git submodule update --init        # 16개: xserver 65d790bd…, libxshmfence 89f06474… 등
   ```
2. **계측 패치 적용**(레포 `patch -p1 -F 0` 계약):
   ```
   patch -p1 -F 0 < <레포>/experiments/termux-x11-thread1-profile/termux-x11-thread1-counters.patch
   ```
   적용 전 검증: `verify_patch.sh <소스 루트>` — pristine 복사본에서 dry-run/적용/역적용을
   모두 대조한다(작성 시점 7파일 +448/−7 전 과정 깨끗함).
   패치 구성: `lorie/thread1_counters.{h,c}` 신규(카운터·창 저장·atexit 덤프),
   `InitOutput.c`(분기 6 + 5초 창 스냅숏), `buffer.c`(③ 3곳·②′·② 2경로),
   `renderer.cpp`(③′ eglClientWaitSyncKHR), `xshmfence.c`(③′ await), `recipes/xserver.cmake`(소스 1행).
3. **APK 빌드**(업스트림 CI와 동일 체인, `.github/workflows/debug_build.yml`):
   ```
   JAVA_HOME=<JDK17 홈> ./gradlew :lorie-app:assembleDebug
   ```
   - 네이티브는 `lorie/build.gradle` externalNativeBuild → `src/main/cpp/CMakeLists.txt` →
     `recipes/xserver.cmake`가 vendored X 서버(xserver 서브모듈 + `patches/xserver.patch`
     자동 적용)와 `lorie/*.c(pp)`를 `libXlorie.so`로 빌드한다.
   - `assembleDebug` = standalone + sharedUid 양 flavor + `:shell-loader:buildCompanionPackage`.
   - 출력: `lorie-app/build/outputs/apk/standalone/debug/termux-x11-universal-debug.apk`
     (sharedUid는 `…/apk/sharedUid/debug/termux-x11-universal-sharedUid-debug.apk`).
   - 서명: in-tree `lorie-app/testkey_untrusted.jks`(debug signingConfig, 비번 build.gradle에 있음).
   - flavor는 기기 설치본과 일치시킬 것: `adb shell dumpsys package com.termux.x11`에서
     sharedUser(com.termux uid 공유) 여부로 판별.
4. **배포** — keybridge 시리즈 배포 관례 계승
   (`docs/validation/2026-10-09-termux-final-followup.md:241-252`, 실행 코드
   `tools/build_termux_connection_lifetime.py`, 서명 검증·receipt 관례 포함):
   1. 승인 게이트: 사용자 "작업 저장·업데이트 승인" 전에는 어떤 adb 변경도 하지 않는다.
   2. Runtime CLI로 세션 정상 stop(`terminationConfirmed=true` 확인).
   3. 현재 설치 APK 백업(`adb pull`) + SHA256 기록 — 롤백 수단이자 서명 대조용
      (설치본 서명은 `third_party/termux.lock.json`의 `signer_sha256 b6da0148…` 참조).
   4. `adb install -r <계측 APK>`. 서명 불일치로 거부되면 둘 중 하나:
      (a) keybridge inputs의 `official-public-signing.gradle` +
      `termux-public-dev-keystore.jks`로 재서명 — 문서상 경로
      `build/termux-x11-trackpad-zoom-20261009-01/inputs/`(이 호스트엔 없음,
      build/는 기기·맥 세션 전용, `docs/validation/receipt-policy.md`).
      (b) `adb uninstall com.termux.x11` 후 신규 설치 — sharedUid flavor면
      Termux 공유 uid 영향을 먼저 확인할 것.
   5. 롤백: 백업한 APK 재설치(§5 비파괴 교체 관례).
5. **카운터 회수** — 세션 종료 시 1회 덤프(§4). 기본 경로
   `/data/data/com.termux.x11/files/thread1_counters.json`(env `LORIE_THREAD1_COUNTERS`로
   재지정 가능). 계측 APK는 debug 빌드라 debuggable이므로:
   ```
   adb exec-out run-as com.termux.x11 cat files/thread1_counters.json
   ```
6. **receipt**: `build/diagnostics/<slug>/receipt.json` —
   `{schema:1, …[{relative, source, sha256, mode}]}` 형식
   (실례 `build/diagnostics/termux-omarchy-input-readonly-device-20261009-03/receipt.json`).
7. **Mesa AHB WSI 체인과의 결합 관계**: 이 계측은 Termux:X11(AHB 수신측)만 교체한다.
   기기의 `graphics-ahb/selection.json`·Turnip ICD·`/system/lib64` preload 환경은
   그대로 유지 — 이 레시피에 Mesa 재빌드는 불필요.
8. **오버헠드 선행 비교**(§4): stock APK와 계측 APK의 Thread-1 CPU%를 동일 idle 조건에서
   먼저 비교한다(`sample_thread1.py`). 차이가 크면 카운터를 줄여 재빌드.

## 7. `sample_thread1.py` [도구]

기기 측 보조 샘플러. 계측 빌드와 무관하게 `/proc/<pid>/task/<tid>/{stat,wchan}`을
일정 간격으로 읽어 JSONL로 남긴다(thread1 §4의 수동 샘플링 재사용).
성능 수치를 만들지 않는다 — 관측 기록만 한다. 사용법은 스크립트 `--help` 참조.

## 8. 2026-11-18 실기기 기준선 (비계측 APK)

대상: Y900-REDACTED, `omaroid` ready, foot 창 보임. 계측 패치 **미적용** APK.

| 항목 | 값 | 출처 |
| --- | --- | --- |
| Thread-1 | **36.8%** of one core / 10s (368 ticks @ USER_HZ=100) | [실측] `build/diagnostics/thread1-baseline-20261118-01/sample.json` |
| sys 비중 | **55.4%** of Thread-1 ticks (204 sys / 164 user) | 동일 |
| 조건 | desktop-ready-with-foot-visible (영상/스크롤 스트레스 아님) | 동일 |

다음: `termux-x11-thread1-counters.patch`를 핀 `fa3a8b4`에 적용한 APK로 ①②③ 분해 재측정. `verify_patch.sh`로 계약 검증 후 빌드.

## 9. sharedUid (기기 확인, 2026-11-18)

`dumpsys package` 기준 `com.termux.x11`의 `sharedUser=com.termux/10323` — Termux와 동일 UID.
Android가 X11 포그라운드에서 Termux CPU를 깎는 일반 standalone 경로는 이미 회피된 상태다.
§8 기준선은 이 전제 위에서 측정했다.
