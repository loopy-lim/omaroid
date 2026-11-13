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

| 축 | 위치 | 무엇을 세는가 |
| --- | --- | --- |
| (공통) 5초 창 집계 | `InitOutput.c:563-572` `gpuCopyAttempts/gpuCopyOffloads` + 로그 | 기존 present 통계와 같은 창·같은 리셋 패턴을 재사용한다. 로그 I/O 왜곡 완화를 위해 파일 싱크는 세션 종료 시 덤프(§4) |
| ① AHB present 관리 | `InitOutput.c:923,929,935,959,966,1011` (`gpuCopyAttempts++` 분기들) | present 시도·경로별 분기 횟수, 분기별 소요 µs(clock_gettime MONOTONIC) |
| ② wire·texture 업로드 | `buffer.c:448,456`(EGLImage import) vs `buffer.c:464-470` `LorieBuffer_bindTexture`의 `glTexSubImage2D`(raw FD CPU 업로드) 분기 | 업로드 경로별 횟수·bytes(stride×height)·µs |
| ②′ AHB handle 수신 | `buffer.c:371-380` `LorieBuffer_sendHandleToUnixSocket` | 소켓 수신 횟수·µs (binder 인접 경로) |
| ③ AHB 수명 | `buffer.c:182,310,430` `AHardwareBuffer_release` (획득은 refcount 전달로 분산) | release 횟수·µs — ioctl 밀도의 근사 |
| ③′ fence | `xshmfence.c` + present 경로의 fence 대기 지점 | 대기 횟수·µs (빌드 시점에 정확한 대기 함수 대조 후 확정 — 아래 게이트) |

주의 [계약]: `AHardwareBuffer_acquire/release`는 커널 ioctl을 직접 호출하지 않는다(refcount).
ioctl 밀도의 실측은 계측 빌드에서 `strace -c -p <tid>`를 병행한다(thread1 §4 지침).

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

## 6. 빌드·배포 경로 [미구현 — 게이트]

1. 이 저장소의 Termux:X11 APK 자체 패치·배포 선례(keybridge 시리즈 artifact)와
   Mesa AHB WSI 빌드 체인(`../termux-x11-ahb-wsi/`)을 조합한다. APK 본체 빌드 레시피는
   이 스캐폴드에 아직 없다 — 빌드 세대 결정 시 이 항목을 채운 뒤 진행한다.
2. 계측 패치 작성 전제: 위 핀 커밋 전체 소스를 받아 `lorie/` 원본과 대조 후
   `patch --dry-run -F 0`으로 preimage 검증(레포 `patch -p1 -F 0` 계약).
3. 배포 전 조건: 세션 stopped, 현재 APK SHA 백업, receipt를 `build/diagnostics/`에 남긴다.

## 7. `sample_thread1.py` [도구]

기기 측 보조 샘플러. 계측 빌드와 무관하게 `/proc/<pid>/task/<tid>/{stat,wchan}`을
일정 간격으로 읽어 JSONL로 남긴다(thread1 §4의 수동 샘플링 재사용).
성능 수치를 만들지 않는다 — 관측 기록만 한다. 사용법은 스크립트 `--help` 참조.
