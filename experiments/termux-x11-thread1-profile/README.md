# Termux:X11 Thread-1 3항 계측 — 스캐폴드

목적: 현재 최대 상시 CPU 소비처인 Termux:X11(LorieNative) `Thread-1`의 비용을
[A. 계측 실험](../../docs/research/2026-10-20-termux-x11-thread1.md) §2A/§3에 따라
3항(AHB present 관리 / X11 wire·texture 업로드 / fence·sync 대기)으로 분해한다.
이 디렉터리는 실험 설계·스캐폴드다 — 실측 수치는 §8(기준선)·§10(분해 측정, **§5 기각 판정**)
에만 [실측] 출처와 함께 담는다.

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

- 싱크 설계는 2026-11-20 실측 준비 중 두 결함을 발견해 v4로 갈아탔다(아래 정정 이력).
  **v4: 5초 창마다 원자 재작성 + logcat 병행.** `t1c_snapshot_window()`(기존 5초 framecounter
  타이머 안)이 창을 확정할 때마다 `<path>.tmp` 쓰기 → rename으로 싱크 파일을 갱신하고,
  같은 내용을 logcat tag `LorieT1C`(INFO, ≤3800바이트 청크, 개행 축소)로도 뿌린다.
  - 근거(핀 소스 + 기기 확인): lorie의 xserver 패치가 안드로이드에서 `OsSignal()`을
    `SIG_DFL` 반환으로 무효화한다(`patches/xserver.patch` os/utils.c hunk). 즉 SIGTERM은
    기본 처리로 하드킬되고 `exit()`/atexit 경로가 아예 발화하지 않는다 — **세션 종료 시 덤프는
    이 빌드 체인에서 불가능**하므로 창 단위 싱크가 유일한 회수 경로다.
  - 왜곡 평가: 파일·logcat 쓰기는 X서버 스레드에서 5초에 1회, 수십 KB. 세션 종료 1회 덤프
    설계보다 왜곡이 커지지만, 종료 덤프가 0바이트인 설계의 대안이며 §8 기준선(비계측 36.8%)과의
    CPU% 비교로 상한을 잡는다(§10에서 24.4% — 기준선보다 낮아 오버헤드 과잉 아님).
  - v1→v3 정정 이력: (v2) `cmdentrypoint.cpp`가 `exit()`/`abort()`를 `_exit()`으로 오버라이드해
    atexit 우회 → 오버라이드 양쪽에 `t1c_dump_now()` 명시 호출 추가(패치 8파일째).
    (v3) 종료 덤프 발화 자체가 위 OsSignal 결함으로 불가능 + run-as 체인 자식은 SELinux
    `runas_app` 맥락이라 기본 `files/` 경로 쓰기 불가 → env `LORIE_THREAD1_COUNTERS`로
    쓰기 가능 경로(예: `files/usr/tmp/`) 지정 + 창 단위 원자 갱신 + logcat 병행(v4).
- 로그 출력은 기존 5초 INFO 로그 한 줄 유지, 창별 상세는 싱크 파일·LorieT1C만.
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
   모두 대조한다(2026-11-20 v4 재검증 8파일 전 과정 깨끗함).
   패치 구성: `lorie/thread1_counters.{h,c}` 신규(카운터·창 저장·v4 싱크 = 창마다 원자 재작성
   + logcat `LorieT1C`), `InitOutput.c`(분기 6 + 5초 창 스냅숏), `buffer.c`(③ 3곳·②′·② 2경로),
   `renderer.cpp`(③′ eglClientWaitSyncKHR), `xshmfence.c`(③′ await), `recipes/xserver.cmake`(소스 1행),
   `cmdentrypoint.cpp`(exit/abort 오버라이드에서 `t1c_dump_now()` 명시 호출 — §4 정정 이력 참조).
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
5. **카운터 회수** — v4 싱크는 세션이 살아 있는 동안 5초마다 갱신되므로 **언제든 회수 가능**
   (세션 종료 불필요, §4). 경로는 env `LORIE_THREAD1_COUNTERS`로 지정한다.
   run-as 런타임 체인(`omarchy_runtime.py start`)으로 세션을 띄우면 X서버 자식이 SELinux
   `runas_app` 맥락이라 기본 `files/` 루트 쓰기가 거부된다 — start 시
   `env LORIE_THREAD1_COUNTERS=/data/data/com.termux/files/usr/tmp/thread1_counters.json`
   등 쓰기 가능 경로를 지정할 것. 회수:
   ```
   adb exec-out run-as com.termux.x11 cat files/usr/tmp/thread1_counters.json
   adb logcat -s LorieT1C        # 병행 싱크(파일 실패 시에도 확보되는 경로)
   ```
   배포 순서 주의(2026-11-20 실측 중 확인): run-as 체인으로 띄운 X서버 자식은
   PackageManager kill 대상이 아니라 `install -r` 후에도 잔존한다 — 반드시
   runtime stop(§6.4의 2단계) → install → start 순서로 세션을 교체할 것.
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

## 10. 2026-11-20 분해 측정 — **§5 기각 판정** [실측]

대상: Y900-REDACTED, v4 계측 APK(sha `10dbc3da…`, 핀 `fa3a8b4` + 본 디렉터리 패치),
조건 desktop-ready-with-foot-visible·화면 유지(`svc power stayon true` — 화면이 꺼지면
renderer 분리로 CPU가 7.1%까지 급감하는 것을 1차 측정에서 확인해 유지 조건을 전제로 했다).
아티팩트·receipt: `build/diagnostics/termux-x11-thread1-decomp-20261120-01/`.

| 항목 | 값 | 출처 |
| --- | --- | --- |
| X서버 스레드(Thread-2) CPU | **24.4%** of one core / 90s, sys 75% | [실측] `thread1-sample-foot.jsonl` |
| ① present 관리 | present 시도 49/s, 전부 `not_gpu_sampleable` 분기, 분기 체류 6ms/90s | [실측] `thread1_counters.json` 18창 |
| ② 업로드 | EGLImage import 0, raw-FD 업로드 0 — 업로드 경로 자체 미가동 | 동일 |
| ③ fence 대기 | eglClientWaitSyncKHR·xshmfence_await 합계 ≈0 (스캐폴드 §2′ 예측대로 사경로) | 동일 |
| 3항 커버리지 | **≈0%** → §5 기각(50% 미달) — 분해 프레임 폐기, 대안 재검토 | 판정 |
| strace 30s | ioctl이 syscall 시간 82%(4.05s, 3002회, 평균 1.35ms) — **같은 날 저녁 재측정으로 해석 철회** | [실측] `strace-thread2-30s.txt` |

해석(2026-11-20 저녁 정정 — [재측정](../../docs/research/2026-11-20-thread1-idle-cost-remediation.md)):
계측 3경로는 전부 사경로였고, 실제 비용은 (a) rendered frames 0인데도 초당 49회 들어오는
present 커밋의 X-dispatch 처리와 **소프트웨어 fallback 복사(유저스페이스)**에 있다.
같은 날 저녁 stock 세션에서 바쁜 스레드(tid 지정)를 직접 strace한 결과 ioctl은 **0회**,
syscall 시간 95%는 epoll 대기, 안정 상태 28%/core·user 86% — 위 ioctl 82% 표는 다른
스레드/국면 혼입으로 판단(교훈: strace -c는 tid를 정확히 찍을 것). 게스트 체인이
`AQ_SHM_ONLY=1`(SHM 전용)이라 GPU 오프로드가 구조적으로 engages하지 못하는 것이
CPU 경로 직결의 원인이다.

다음 실험 후보(§5 기각에 따른 대안 — [해법 후보 전수](../../docs/research/2026-11-20-thread1-idle-cost-remediation.md)로 이관·확장):
1. idle 커밋 발신자 규명 — `WAYLAND_DEBUG=1`(Hyprland→Weston)·weston-logscope(X11-backend
   present 레이트)로 49/s가 프레임클록(`AQ_WAYLAND_REFRESH_MHZ=60000`) 유래인지
   Weston 자체 repaint 유래인지 분리.
2. 발신자 측 폐기 — damage 빌드 보강/refresh 강등으로 idle present를 0으로.
3. GPU 오프로드 경로 활성화(ahb-wsi 축) — 원인이 SELinux가 아니라 SHM 포맷임은 확정.

## 11. 2026-11-21 A1 — idle 커밋 발신자 규명 [실측]

도구: `device-a1-commit-count.py`(prepare/restore — guest `WAYLAND_DEBUG=1`, native
`WESTON_DEBUG=timeline` 주입, install.json sha·래퍼 pin 갱신 포함, 측정 후 원복·검증 완료).
아티팩트·receipt: `build/diagnostics/termux-x11-a1-commit-count-20261121-01/`.

| 항목 | 값 |
| --- | --- |
| 발신자 | **Hyprland**(aquamarine Wayland 백엔드, wl_surface#3 출력 서피스만 커밋) |
| idle 커밋 | 초당 ~29.8(66.1s 창, WAYLAND_DEBUG 하한 — 비계측 present ~49/s) |
| 정렬 | 커밋 = attach = damage = frame 요청, 매초 1:1; `wl_callback.done` ≈ 커밋 수 |
| damage 내용 | **1966/1966 전부 `damage_buffer(0, 0, 1920, 1280)` 풀스크린** |
| damage 빌드 | `HYPRLAND_SHM_DAMAGE=1` 활성인데도 전면 damage — 제출 단에서 무효 |
| 입력·버퍼 | 무입력(안정 구간); SHM 버퍼 3개 스타트업 1회 생성 후 회전 |

판정: 발신자는 Hyprland로 확정. idle임에도 매 프레임 전면 damage를 담아 커밋하며,
Weston의 프레임 콜백 재공급으로 루프가 자기유지된다. 정적 화면의 정상 상태는 ~0 커밋이므로
**해법의 직접 레버는 A3(damage 빌드의 빈-damage 커밋 스킵 + 전면 damage 발생원 분리)**다.
이후 전개는 [해법 문서](../../docs/research/2026-11-20-thread1-idle-cost-remediation.md) §2·§4 참조.

## 12. 2026-11-21 A3 — SHM buffer age 수리 + 빈 damage readback 스킵 [실측]

아티팩트·receipt: `build/diagnostics/termux-x11-a3-agefix-20261121-01/`.
패치(체인 말단 추가, guarded prepare end-to-end 검증 — graphics_patches 9 / hyprland_patches 7):
`native/omarchy/patches/aquamarine-shm-buffer-age.{patch,json}`,
`native/omarchy/patches/hyprland-shm-readback-skip.{patch,json}`.

| 항목 | A1 기준선 | A3 적용 후(클린 각성 샘플 18:47 KST) |
| --- | --- | --- |
| Hyprland | 54.1 %/core | **4.1 %/core (−92%)** |
| X 앱(lorie, pid 8502) | 4.8 %/core | **0.0 %/core** |
| weston | 6.8 %/core | 8.8 %/core (무손상 커밋 처리 지속) |
| 와이어 damage | 29.76/s, 100% 풀스크린 | **1.66/s, 전부 1920×42 상단바(시계), 풀스크린 0** |
| 커밋 루프 | 자기유지 | **생존**(44/s — 교착 없음, 콜백 정상 응답) |

근본 원인: aquamarine `CSwapchain::next()` SHM 분기의 `*age = 0` 스텁이 Hyprland
`CDamageRing::getBufferDamage()`의 전면 폴백을 매 프레임 발동시켰다. 수리는 슬롯별
실제 age 산출(`frameSeq`/`slotFrameSeq`) + 렌더 영역이 빈 프레임의 `glReadPixels`/BGRA
resolve 스킵(빈 영역 ⟺ 버퍼 이미 최신 — 실제 age가 보장하는 불변식).

병행 실험 **vfr=true 기각**: 마지막 `wl_callback.done` 이후 와이어 완전 정적 —
클라이언트 커밋이 Hyprland 렌더 응답에 게이트된 자기유지 정지(livelock). 시계 같은
수동 갱신이 얼어붙으므로 vfr=false 유지. 재검토는 B1 축(SHM frame-scheduler)이다.

측정 주의(영수증 caveats): 측정 중반 태블릿이 PIN 잠금화면으로 도즈 — 깨어 있던
클린 샘플은 agefix1 하나이고, 이후 샘플은 도즈 상태(루프 생존을 동시 와이어 캡처로
별도 실증). 도즈는 Hyprland→Weston 루프를 멈추지 않는다(44-60 커밋/s 확인).

다음 단계: B2(lorie 안전망)는 A3 실측으로 전제 소멸 — X 앱 0.0 %/core, 잔여 비용은
전부 X 와이어 상류(weston/Hyprland)라 lorie 패치의 사정권 밖. 관측된 잔여 축은
① weston 무손상 커밋 처리 4-9 %/core(업스트림 no-op 커밋 감소/B1 frame-scheduler 재작업)
② B1 ahb-wsi(장기). [해법 문서](../../docs/research/2026-11-20-thread1-idle-cost-remediation.md) §4 참조.

## 13. 2026-11-21 A3 사후 검증 — 지연·스트레스·픽셀 [실측]

아티팩트·receipt: `build/diagnostics/termux-x11-a3-latency-stress-20261121-01/`.
결과 요약은 [해법 문서](../../docs/research/2026-11-20-thread1-idle-cost-remediation.md) §5:
디스패치 반환→첫 반응 15-27 ms(전환·닫기) / 실행류 spawn 지배 172-183 ms,
풀 플러드 Hyprland 46.6-47.0 %/core(stock idle 54.1보다 낮음), 커밋 갭 최대 32 ms로
스톨 0, 픽셀 정합성 idle·중·후 전부 PASS.

측정 도구 계약(이 날 습득, 재사용 시 필수):

- **hyprctl dispatch는 Lua 래핑**: 이 Hyprland-Lua 빌드은 인자를 `hl.dispatch(<args>)`로
  감싼다 — 표준 문법(`dispatch exec foot`)은 파싱/디스패처 오류로 **조용히 실패**.
  올바른 형태는 `android/assets/omarchy-bridge/hyprland_actions.py`의 `hl.dsp.*`
  (`hl.dsp.focus({workspace='2'})`, `hl.dsp.exec_cmd('foot')`, `hl.dsp.window.close()`).
  실패 검출은 stderr 확인 또는 와이어 반응 부재로만 가능 — `2>&1` 침묵 금지.
- **grim 소켓**: Hyprland 자체 디스플레이는 `/data/data/com.termux/lr/`의
  `wayland-N`(세션마다 변동, 동적 발견). `wayland-omaroid`는 Weston 소켓으로
  wlr-screencopy 부재 → "compositor doesn't support the screen capture protocol".
- **시계 정렬**: WAYLAND_DEBUG 로그 타임스탬프는 UTC. 기기(KST=UTC+9)에서 프로브를
  찍을 때 `date -u +%H:%M:%S.%N`로 맞춰야 ms 상관이 성립.
- WAYLAND_DEBUG 세션의 절대 CPU는 직렬화 오버헠드 포함 — 비교는 같은 세션 내
  상대치 또는 클린 세션 CPU 샘플로.

## 14. 2026-11-21 프레임클록 120Hz A/B + 터치 경로 — 측정 계약 추가 [실측]

결과·해석은 [해법 문서](../../docs/research/2026-11-20-thread1-idle-cost-remediation.md) §6,
receipt `build/diagnostics/termux-x11-refresh120-touch-20261121-01/`. 요약: 반응 지연은
클럭이 아니라 렌더+readback 파이프라인(~19-22ms)이 바닥이라 120Hz로 줄지 않고,
처리량만 36→52 커밋/s 상승. idle 무손상 루프는 클럭 비례(120/s), damage 억제 유지.

이 날 습득한 계측 계약(재사용 시 필수):

- **수신 이벤트에 화살표 없음**: 이 빌드의 WAYLAND_DEBUG 출력은 요청(`-> `)만 화살표를
  갖고, 수신 이벤트(wl_pointer.motion 등)는 무화살표다. `<- ` 패턴으로 grep하면 입력
  이벤트를 전부 놓친다 — 방향을 로그 라인 문맥으로 판별할 것.
- **세션 로그 1 MiB 상한**: `sessions/<token>/hyprland.log`가 1 MiB에서 캡처 종료.
  캡처 창은 클럭에 반비례(60000 ~50s, 120000 ~20s) — 세션 준비 직후 프로브를 즉시.
- **디바이스 경로(run-as com.termux 기준)**: prefix `files/usr/…`, 소켓 디렉터리
  `lr/`(data 루트에 위치), 게스트 rootfs `files/usr/var/lib/proot-distro/containers/…`.
  proot-distro 실행·lr 접근은 전부 run-as 필요(plain shell은 permission denied).
- **display-refresh.json**: 소유 검증(st_uid 일치, mode & 0o022 == 0). run-as 생성 시
  umask가 000일 수 있어 chmod 600 후 재시작. 상향(90000/120000/144000)은 설정만으로
  가능 — A2의 불가 판정은 하향(60000 미만)에만 해당.
- **좌표계**: 안드로이드 입력 좌표는 게스트 좌표의 2배(패널 3840×2560 ↔ 세션 1920×1280).
  adb input 좌표를 게스트 대상에 맞출 때 2배할 것.

## 15. 2026-11-21 스케일 1.75 + 프레젠테이션 꼬리 — 측정 계약 추가 [실측]

- **프레젠테이션 측정은 timestats로**: `dumpsys SurfaceFlinger --timestats -enable`
  → `-clear` → 측정 창 → `-maxlayers N -dump` → `-disable`. 레거시 `--latency
  <layer>`는 BLAST 레이어에서 행이 전부 0(첫 줄 리프레시 주기만 유효). 레이어는
  `--list`에서 `SurfaceView[com.termux.x11/…](BLAST)`를 찾을 것(윈도우 레이어 아님).
- **gfxinfo 무용**: 렌더러는 네이티브(lorie)라 HWUI 프레임이 없음. 패키지명으로도
  ("No process found" — 프로세스 comm은 `termux-x11`), pid 지정으로도 빈 출력.
- **input tap은 모션 없음**: `input tap`은 wl_pointer.motion을 만들지 않고
  button만 주입 → 컴포지터는 마지막 포인터 위치의 서피스로 라우팅. "특정 좌표
  클릭 반응" 검증에는 tap을 쓰지 말 것(모션 동반 swipe만 좌표를 옮긴다).
- **디버그 로그 토큰 식별**: restore는 클린 재시작을 만들므로 최신 토큰이 아니라
  **크기 1MiB 근처인 직전 토큰**이 WAYLAND_DEBUG 세션이다.
- **OMARCHY_SCALE repin**: omarchy_commands.py 라인 교체 → install.json
  runtime_files sha 갱신 → `$PREFIX/bin/omaroid` 래퍼 내 구 sha→신 sha 치환.
  Hyprland는 정수 논리 크기로 스냅(1.75→1.6667) — 요청값≠유효값을 항상
  `hyprctl monitors`로 확인할 것.
- **zsh 함정**: 셸 변수에 `-s <serial>`을 담아 전개하면 단어 분할이 안 돼
  `adb: -s requires an argument` — 인라인 직접 기술.

## 16. 2026-11-21 터치 모드 전환 — 측정 계약 추가 [실측]

- **Termux:X11 touchMode 프리퍼런스**: `shared_prefs/com.termux.x11_preferences.xml`
  (run-as com.termux.x11 — 디버그 가능 빌드). 값 TRACKPAD=1 / SIMULATED_TOUCH=2 /
  TOUCH=3. **수정은 am force-stop 후 sed, 이후 세션 재시작**(실행 중 수정은 메모리
  캐시에 묻힘). 모드 1은 탭이 stale 커서 위치를 클릭(손가락 좌표 무시) — 터치
  좌표 검증 프로브는 반드시 모드 2에서.
- **모드 판별(와이어)**: 모드 2는 탭 직전 wl_pointer.motion이 손가락 게스트
  좌표(안드로이드/2)와 일치 + 대상 서피스 enter(바=omarchy-bar surface).
- **run-as 내부 top은 프로세스명 미표시** — CPU 샘플은 plain adb shell top.

## 17. 2026-11-21 B1 GPU 라우트 복원 — 측정 계약 추가 [실측]

- **GPU 시대 바이너리 보관장소(기기)**: `ws-aq-logs/backup-20261118-damage/`
  (Aug-31 Hyprland/hyprctl + libaquamarine 0.14.0). 현행 damage-era 쌍은
  `ws-aq-logs/backup-20261121-gpu-restore/`. 이식 대상 = 게스트
  `/opt/omarchy-android/hyprland/bin/{Hyprland,hyprctl}`(rootfs는 proot-distro
  `containers/<name>/rootfs`). 되돌리기도 동일 복사.
- **dmabuf 경로 판별(3중)**: ① 와이어 `wl_registry.global(…, "zwp_linux_dmabuf_v1",
  3)` + bind 3 + `zwp_linux_buffer_params.create_params` ② weston `/proc/<pid>/fd`
  dmabuf>0·memfd=0(현재 12/0) ③ Hyprland dmabuf fd 6(export 시그니처).
- **AQ_SHM_ONLY=1은 aq 0.14에서 불활성**(리더 없음) — 런타임 env 수정 없이 바이너리만
  교체해도 GPU 라우트가 선다. 반대로 damage-era aq 0.15.1은 v4 게이트
  (parent-versions 패치)로 v3 부모에서 dmabuf 거부.
- **와이어 로그 창(GPU 라우트)**: ~19s(≈107 커밋/s, 1MiB). 운동은 세션 시작 직후
  배치. 탭 반응 측정은 '수신 button 해제 → 최초 **발신** commit(`-> wl_surface`)'.
- **idle 잔여 비용**: 발신 damage_buffer INT32_MAX 매 커밋(aq 0.14 age 스텁) —
  lorie ~48%/core 전면 리컴포지트. A3 패치는 GPU 경로에 없음(융합 과제).
- **run-as HOME 함정**: run-as com.termux 문맥 HOME이 app 루트로 갈림 — 경로는
  files/home 절대경로 기술. adb 원격 명령의 내부 따옴표는 결합 시 벗겨짐(전체를
  겹따옴표로).

## 18. 2026-11-21 GPU 3D 스트레스 — 측정 계약 추가 [실측]

- **게스트 GPU 클라이언트 실행**: 게스트 GPU env 미러링 필수(MESA_LOADER_DRIVER_OVERRIDE=kgsl,
  VK_ICD_FILENAMES=$MESA/freedreno_icd.json, LIBGL_DRIVERS_PATH=$MESA/root/usr/lib/dri,
  LD_LIBRARY_PATH=$MESA/root/usr/lib:$AQUA/lib, FD_KGSL_ENABLE_DMABUF=1 — MESA=/opt/omarchy-android/mesa,
  AQUA=/opt/omarchy-android/aquamarine). 미러링 없으면 zink 폴백 → VK_ERROR_INCOMPATIBLE_DRIVER.
  준비물: /data/local/tmp/gpu-guest-run.sh(위 env 포함 러너).
- **내장 벤치마크**: es2gears_wayland(GLES, -w -h 논리 크기)·vkgears(Vulkan, 자체 fps
  stdout 롤링). 측정 창은 timestats와 동일.
- **GPU 온도**: /sys/class/thermal/thermal_zone32-36 = gpuss-0..4, milli°C, shell 읽기
  가능. kgsl busy%/devfreq는 비노출 — 온도+fps+CPU로 갈음.
- **캐던스 판독 주의**: GPU 클라이언트 FIFO ~100fps면 P2P에 16ms 분획(~18%)이 정상
  혼입 — 체인 병목 판별은 24/25ms 유무와 foot 플러드(순수 프로듀서) 대조로.

### 최대강도 복합 스트레스 계약 (2026-11-21, gpu-stress-max.json)

- **MSAA 상한**: vkgears `-samples 8` 거부("Sample count not supported") — 기기 4가
  상한. 강도 축은 `-samples 4 -present-mailbox -fullscreen`(단독으로도 GPU-bound).
- **스웜 구성**: vkgears MSAA4 mailbox ×3 + es2gears_wayland 1152x768 = GPU 4컨텍스트.
  클라이언트 fps 로그는 호스트 라이브 파이프로 수집(adb shell 백그라운드) — es2gears는
  파이프 연결 시 stdout 블록 버퍼링으로 fps 미플러시(tty 필요), vkgears는 라이브.
- **클라이언트 발진 판별**: 클라이언트 자체 fps 발진(13.7-172.8)은 단독<스웜<복합
  순으로 평균이 상승하면 경합·써멀 아님(mailbox 페이싱 분산) — 체인 전파 여부는
  SF timestats로 별도 판정.
- **프로세스 정리**: plain adb shell(shell 계정)의 kill/kill -9는 타 앱(u0_a323)
  프로세스에 **소리 없이 무효**(권한) — `run-as com.termux kill -9 <pid>`로. 성공은
  ps 재확인으로 검증할 것.
- **foot 원격 실행**: adb shell 직렬 실행 시 foot 포크 자식이 stdout 파이프를 상속해
  adb가 영구 대기 — 기기 측 `&` 백그라운드 또는 세션 분리로 실행할 것.
- **top**: `top -n 1 -b -s 6` 정렬 불안정(0% 행이 상단 혼입) — plain `top -n 1 -b`
  전체 출력 + grep이 정확.
- **장창 timestats**: clear 후 방치 창(~5.5min)도 유효 — 스웜 정상상태 장기 평균은
  오히려 15s 창보다 안정(115.5fps, P2P 8ms 91.8%).

## 19. 2026-11-22 게스트 앱 매트릭스 — 측정 계약 추가 [실측]

- **게스트 앱 실행/검증 프로토콜**: 호스트 백그라운드 기동(`(adb shell … > log &)` +
  sleep) → ps 생존 + top CPU + fd 검사(kgsl-3d0/dmabuf = GPU 경로) → grim 화면(정적
  판정은 sha, 애니메이션 판정은 3초 간격 2장 sha 비교) → `run-as com.termux kill -9`.
- **게스트→호스트 파일 인출**: /data/local/tmp 쓰기는 거부(771 shell:shell) —
  `adb exec-out "run-as com.termux cat $RFS/tmp/<f>"`로. RFS=containers/omaroid/rootfs.
- **게스트 패키지 설치(오프라인 레시피)**: 호스트 `curl -L`(https TLS 실패 시 http;
  mirror 302) → sync DB %SHA256SUM% 대조 → adb push → Android 측 RFS 캐시로 cp →
  **한 호출에 체인** `mkdir -p /var/cache/pacman/pkg; cp …; pacman -U --noconfirm`
  (post-transaction hook이 캐시 디렉터리 자체를 삭제 — 분리 시 ENOENT).
- **ALARM 의존 함정**: Depends가 'nss'처럼 버전 불명시 — 심볼 누락(NSS_3.131)이
  실행 시에만 적발. 신규 패키지 설치 후 1회 실행 검증 필수.
- **코드성 파일 게스트 기입**: adb 따옴표 박리로 user.js가 깨짐('unknown keyword') —
  base64 수송(`echo $B64 | base64 -d > 파일`).
- **firefox/zen(Gecko) 판정**: WebRender 백엔드는 about:support 스크롤 불가 →
  fd(kgsl=0이면 SW)+MOZ_LOG('Failed to create EGLConfig for WebRender')로. UA의
  'X11; Linux x86_64'는 고정 토큰이라 판정에 부적합. 순수 기동(환경변수 0)도 PASS —
  런처 통합에 env 불필요. 프로파일은 ALARM XDG 경로(~/.config/mozilla/firefox).
- **glycin/bwrap 사망 클래스**(GTK SIGABRT): gdk-pixbuf 2.44 → glycin 로더 → bwrap
  → proot user namespace 불가. 증상 = gtkiconhelper.c fatal assertion. 수리 =
  /usr/local/bin/bwrap 심 v2(옵션 arity 표 파싱, --dbus-fd는 로더 뒤에 온 인자까지
  그대로 전달). 원본 로그에 전체 bwrap 커맨드라인이 찍힘(evince-test3.log).
- **Xwayland 인증**: Hyprland `-shm :0 rootless` 구동하나 xauth 쿠키 미노출(XAUTHORITY
  env·파일 전무) — 외부 셸 X11 클라이언트 불가. GTK/Qt는 Wayland 네이티브로 판정.
- **대용량 전송**: adb push는 Tailscale 경로에서 0.2MB/s까지 하락 — 100MB급은 게스트
  직접 curl(~180KB/s)과 병렬 경쟁 후 빠른 쪽.

## 20. 2026-11-22 브라우저 GPU 가속 판정 — 측정 계약 추가 [실측]

- **Gecko 페이지 판독(물리 경로)**: about:support 등 권한 페이지는 marionette
  execute_script 거부 → **게스트 `wtype -P Page_Down/Page_Up` 스크롤 + grim +
  exec-out 인출**로 읽는다. Android `input keyevent 92/93`은 게스트 페이지에
  도달하지 않는다(로리 매핑). 스크롤 맵(net Page_Down from top): +1 Remote
  Processes·+2 Graphics 머리(Compositing 행)·+3 WebGL WSI/Renderer·+5 WebGL
  확장·+8 Environment 꼬리+Decision Log.
- **GPU-live 판정 재계약**: kgsl fd+libvulkan 맵 존재는 "WebGL 기계장 활성"의
  표지이지 합성 가격이 아니다 — about:support만 어댑터 열거를 강제해 live가
  된다(콘텐츠 URL 6/6 dead). 합성 백엔드는 about:support Compositing 행 또는
  MOZ_LOG 실패 사슬(`EGLConfig ×N → RcANGLE(no shared GL) → Fallback WR to
  SW-WR`)로 판정. **MOZ_LOG gfx:5는 GPU 상태 자체를 죽인다** — 진단 암과 상태
  암은 분리.
- **CPU 샘플링 대체**: 중첩 셸에서 게스트 `top -b -n1 -p PID`는 빈 출력 —
  `/proc/PID/stat` 필드 14+15 델타를 두 번 cat해 호스트에서 계산.
- **런치 pid 함정**: nohup 래퍼 직후 pgrep 첫 결과는 env 중간 셸(즉시 소멸) —
  ps aux로 실제 부모를 재확인. `pkill -f`는 래퍼 cmdline 자기 매치(137 자기살상)
  — `[b]racket` 트릭.
- **hyprctl(omarchy Aug-31 빌드) lua 문법**: `hyprctl dispatch
  hl.dsp.window.fullscreen` → ok(베어 함수명). 괄호·exec 계열은 nil 에러 —
  세션 내부 exec가 필요하면 별도 탐사 필요.
- **프로세스 사망 후 grim은 정지 프레임**: 2장 sha 동일이 "애니메이션 정지"가
  아니라 "프로세스 사망"일 수 있다 — 생존 확인 후 판정 프레임 촬영.

## 21. 2026-11-22 실사용 앱 자동 기동 — 측정 계약 추가 [실측]

- **proot 래퍼 PID ≠ 앱 PID**: `gpu-guest-run.sh app`의 pgrep 첫 결과는 proot
  래퍼(예: 27093)다 — maps/fd/CPU는 `ps aux`로 확인한 실제 앱 PID(예: 27102)로.
  래퍼를 측정하면 GL 매핑 0·fd 0의 유사-미가속 오탐이 나온다.
- **GPU-GUI 판정 서명**: kgsl fd ×3 + dmabuf ×2 + libEGL_mesa/libgallium maps +
  `/kgsl-3d0` 디바이스 맵(imv·alacritty 동일 서명). 세션 자식 environ에
  `MESA_LOADER_DRIVER_OVERRIDE` 등이 있으면 세션 내부 기동은 자동 GPU다.
- **wtype 첫 글자 유실**: 초점 경합으로 첫 키가 사라진다 — 희생 키 1개를
  선행 발송하되, 희생 키가 다음 명령에 붙는 부작용('z'+'echo'→'zecho')을
  감안해 판독은 실행 결과(stdout)로 한다.
- **대형 파일 게스트 수송**: adb push 0.2MB/s·공식 CDN 게스트 curl 리다이렉트
  폴백 → **호스트 Tailscale HTTP(`python3 -m http.server --bind <host-ts-ip>`)
  → 게스트 curl + sha256 대조**. ~3MB/s(릴레이=tok 상한).
- **proot 내 대량 파일 tar 추출**: foreground adb 호출은 타임아웃(exit 144) —
  §19 호스트 백그라운드 + `EXTRACT_OK` 신호 grep 대기.
- **Electron 판정 프로토콜**: ① 순수 기동(SIGTRAP=chromium FD-ownership와
  동일 사인) ② `ELECTRON_DISABLE_SANDBOX=1`로 트랩 소멸 확인 ③ ozone은 env
  hint 무시 — CLI `--ozone-platform=wayland`(PATH 심)만 유효 ④ argv.json
  `disable-sandbox`는 무시됨.
- **세션 사망 사인 수집**: weston/hyprland/x11 로그는
  `~/.local/share/omaroid/sessions/<token>/` 아래 — 세션 죽으면 즉시 말미
  인출(`caught signal`·`zink: swapchain` 라인이 사인). 슈퍼바이저는 같은 부팅
  내 start/stop 거부: 재현 시험은 재부팅 1회를 각오하고 설계한다.
