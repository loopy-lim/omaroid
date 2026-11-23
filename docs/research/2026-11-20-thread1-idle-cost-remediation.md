# Termux:X11 X서버 스레드 상시 비용 — 메커니즘 확정과 해법 후보 전수

조사일: 2026-11-20, 갱신 2026-11-21(A1 완료). 전신: [thread1 3항 계측 실험](../../experiments/termux-x11-thread1-profile/README.md)
(§5 기각 판정), [thread1 계측 문서](2026-10-20-termux-x11-thread1.md). 이 문서는 기각 이후
재측정(syscall·체인 식별)으로 **해석을 정정**하고, 비용을 없애는 모든 접근을 정리한다.

증거 표기: **[실측]** = 기기 관측(아래 receipts), **[계약]** = 핀 소스가 요구하는 동작,
**[추정]** = 근거 있는 가설(실험 전 미확정).

## 1. 해석 정정 (2026-11-20 저녁 재측정)

§10 측정 직후의 잠정 해석 "블로킹 ioctl(KGSL fence)이 지배"는 **철회**한다. 같은 날 저녁,
stock 세션에서 바쁜 스레드(이 날 런치에서는 Thread-1)에 strace를 직접 붙인 결과:

| 관측 | 값 | 출처 |
| --- | --- | --- |
| ioctl (12s, tid 단독 attach) | **0회** | [실측] `termux-x11-thread1-syscall-20261120-02/strace-ioctl-12s.txt` |
| syscall 시간 배분 (10s) | epoll_pwait 95%(대기), writev/recvmsg 각 ~212/s | [실측] 동 `strace-summary-10s.txt` |
| 안정 상태 CPU | 28%/core, **user 86%** (24u+4s ticks/10s) | [실측] 동 receipt |
| 활동 relaunch 직후 | 74%/core 버스트 후 진정(애니메이션 국면 추정) | [실측] 동 receipt |

즉 바쁜 스레드는 ioctl을 거의 쓰지 않고, syscall 시간의 대부분은 epoll 대기다.
**CPU는 syscall 사이의 유저스페이스에서 탄다**: 초당 ~200건의 X 요청 수신·디스패치와
present의 **소프트웨어 fallback 복사**다. 계측 세션에서 본 ioctl 82% 프로파일은 다른
스레드(binder 등) 또는 다른 국면 혼입으로 판단된다 — `-p` 인자가 tgid였을 때 전 스레드가
집계되는 strace 특성이 원인 후보. 3항 기각 판정 자체(커버리지 ≈0)는 영향 없이 유효하다.

교훈(계측 계약에 반영): **strace -c는 tid를 정확히 찍고, 해석은 같은 조건·같은 스레드에서
재현된 프로파일로만 내린다.**

## 2. 확정된 체인과 비용 발생 지점

[실측] (chain.json, pid는 이 날 세션):

```
Hyprland /opt/omarchy-android/hyprland/bin/Hyprland (damage 빌드, proot)
  env: AQ_SHM_ONLY=1, AQ_WAYLAND_REFRESH_MHZ=60000, AQ_NO_KMS_REQUIREMENT=1, …
  ↓ Wayland(SHM) — 소프트웨어 라우트(LIBGL_ALWAYS_SOFTWARE=1 계열)
Weston weston-host (x11-backend + gl-renderer + kiosk-shell, DISPLAY=:20)
  GL: Termux Mesa(libEGL_mesa, libvulkan_freedreno 매핑)
  ↓ X11 (X Present — idle에 ~49 commit/s [실측, 계측 세션])
lorie X 서버 (app_process 자식, run-as 체인, SELinux runas_app)
  Thread-1: 요청 디스패치 + present 처리 ← **비용의 본체(유저스페이스)**
  /dev/kgsl-3d0 개방됨(fd 72) — GPU 노드 접근 불가 아님
  ↓ lorie renderer (앱 프로세스, EGL)
Android Surface
```

핵심 인과 [실측+계약]:
1. 게스트 체인이 **SHM 전용**(`AQ_SHM_ONLY=1`)이므로 Weston의 X 윈도우 픽스맵은
   SHM 기반이고, lorie의 GPU 오프로드 판정 `lorieEnsureGpuSampleable`이 항상 실패한다 —
   계측 세션 18창 전부 `not_gpu_sampleable` [실측]. 오프로드 실패 원인은 SELinux가
   아니라 **버퍼 포맷**이다(kgsl fd는 열려 있음 [실측]).
2. present는 결국 X서버 스레드의 CPU 경로(present_execute 소프트웨어 복사)로 떨어지고,
   idle에도 초당 ~49회 반복된다 [실측].
3. 화면이 꺼지면(renderer 분리) 7.1%로 급감 [실측] — 비용이 present 처리 경로에 결부됨의
   대조 증거.

미해결이던 발신 주체는 **2026-11-21 A1으로 확정: Hyprland**다 [실측,
`termux-x11-a1-commit-count-20261121-01`]. WAYLAND_DEBUG 66.1s 관측: idle에서
초당 ~29.8 커밋(계측 하한, 비계측 ~49/s), 커밋·attach·damage·frame 요청이 매초 1:1.
결정적으로 **damage_buffer 1966/1966 전부 (0,0,1920,1280) 풀스크린** — idle에 매 프레임
전면 damage가 제출되며, `wl_callback.done` ≈ 커밋 수(프레임 콜백 → 렌더 → 커밋 → 재요청의
자기유지 루프). `HYPRLAND_SHM_DAMAGE=1` 활성 상태였으므로 **damage 추적이 제출 단에서
무효**다(내부 렌더 절감 이력과 제출 축은 별개). 발신자가 확정됐으므로 A4(Weston repaint)는
안전망으로 강등, **A3이 발신 억제의 직접 레버**다.

전면 damage의 근본 원인은 **2026-11-21 A3 소스 분리로 확정**: aquamarine
`CSwapchain::next()` SHM 분기가 항상 `*age = 0`을 반환하는 스텁이었다("full repaint
until tracked damage history exists" 주석). Hyprland `CDamageRing::getBufferDamage()는
age ≤ 0을 전면 damage로 해석 → 매 프레임 전면 렌더 + 전면 `glReadPixels`/BGRA readback
(OmaroidShmReadback, damage 스킵 없음) → 매 커밋 `damage_buffer(0,0,1920,1280)`.
즉 idle 상시 비용의 사슬 전체가 이 스텁 하나에서 파생됐다.

## 3. 해법 후보 전수

우선순위 관계: 원칙은 **발생 억제(A) > 처리 경량화(B) > 구조 대안(C)** 이고, 모든 단계에
검증 도구(D)가 붙는다. "기대"는 idle 상시 비용(현재 ~28%/core) 기준 감소 폭 [추정].

### A. present 발생 억제 (발신자 측)

| # | 접근 | 동작 | 기대 | 비용·리스크 | 검증 |
| --- | --- | --- | --- | --- | --- |
| A1 | idle 커밋 발신자 규명 | **완료(2026-11-21)** [실측, `termux-x11-a1-commit-count-20261121-01`]: 발신자 = Hyprland. idle 초당 ~29.8 커밋(하한)·커밋=attach=damage=frame 1:1, `wl_callback.done`≈커밋(콜백 구동 루프), **damage_buffer 100% 풀스크린(0,0,1920,1280)**, 무입력, SHM 버퍼 3개 1회 생성 후 회전. `HYPRLAND_SHM_DAMAGE=1` 활성에도 전면 damage → damage 추적이 제출 단에서 무효. 도구: `experiments/termux-x11-thread1-profile/device-a1-commit-count.py`(prepare/restore, 원복 검증 완료) | 진단 완료 — A3·A5의 근거 | 세션 재시작 필요(`omaroid stop/start`로 롤백) | per-second.json 비교표 |
| A2 | `AQ_WAYLAND_REFRESH_MHZ` 강등 | **2026-11-21 정정**: refresh는 `display-refresh.json` 설정(`termux/omarchy_commands.py:47-59`)에서 오고 검증자가 60000/90000/120000/144000만 허용 — 현재가 이미 최솟값 60000이라 **설정만으로는 강등 불가**, 런타임 패치(검증자+`AQ_WAYLAND_REFRESH_MHZ`/`WESTON_X11_REFRESH_MHZ`)가 필요하다. A1에서 발신자가 Hyprland로 확정되면 A3와 묶어서 패치 | 프레임클록이 원인일 때 절감 [추정] | 런타임 코드 변경; 인터랙션 지연; 발신자가 Weston이면 무효 | 계측 APK 재설치 후 present 창 카운터 비교 |
| A3 | damage 빌드 확장 | **완료(2026-11-21)** [실측, `termux-x11-a3-agefix-20261121-01`]: 발생원 = aquamarine SHM swapchain `next()`의 `*age = 0` 스텁 → Hyprland damage-ring이 매 프레임 전면 복원. 패치 2종으로 수리 — ① `aquamarine-shm-buffer-age`: `frameSeq`/`slotFrameSeq`로 슬롯별 실제 age 산출(미교출 슬롯 0 유지, 간격 64 상한), ② `hyprland-shm-readback-skip`: 렌더 영역이 빈 프레임의 `glReadPixels`/BGRA resolve 스킵(빈 영역 ⟺ 버퍼가 이미 최신 장면, 실제 age가 보장하는 불변식). 결과(클린 각성 샘플): **Hyprland 54.1 → 4.1 %/core (−92%), X 앱 4.8 → 0.0**; 와이어 정상 상태 damage 1.66/s·전부 1920×42 상단바(시계), **풀스크린 damage 0**(A1: 29.76/s 전부 풀스크린), 커밋 루프 생존(교착 없음). vfr=true 병행 실험은 **기각** — 마지막 콜백 후 와이어 완전 정적(클라이언트 커밋이 Hyprland 렌더 응답에 게이트된 자기유지 정지), vfr=false 유지. 잔여: 무손상 커밋 44-60/s로 weston 4-9%/core | 달성 — idle 발신 억제의 본체 해소 | 패치 체인 말단 2종 추가(graphics 9 / hyprland 7), guarded 검증 완료 | wire-vfrfalse.json, cpu-before-after.json |
| A4 | Weston kiosk-shell repaint 정책 | idle에서 damage 없는 repaint 스킵(Weston 설정 또는 weston-host 패치). A1으로 발신자가 Hyprland로 확정됐으므로 **안전망으로 강등**(Weston은 프레임 콜백 재공급 역할) | A3과 동일 축 | weston-host 재빌드 | weston-logscope |
| A5 | 상단 바 시계 등 상시 damage 점검 | Quickshell 시계(1Hz)가 프레임클록을 계속 깨우는지 확인(스크린샷상 시계 존재 [실측]) | 소폭 | 낮음 | 바 제거 A/B |

근거: damage 배포가 idle 36.8%→16.9%로 절반 절감한 이력 [실측,
`damage-deploy-20261118-01`] — 같은 축의 추가 절감 여지.

### B. present 처리 비용 절감 (lorie 측)

| # | 접근 | 동작 | 기대 | 비용·리스크 | 검증 |
| --- | --- | --- | --- | --- | --- |
| B1 | GPU 오프로드 경로 활성화 | Weston gl-renderer가 AHB 기반 버퍼로 present하게 만들어 `not_gpu_sampleable` 탈출 — [termux-x11-ahb-wsi 실험](../../experiments/termux-x11-ahb-wsi/README.md)이 정확히 이 축. 원인이 SHM 포맷임은 오늘 확정 [실측] | 복사가 GPU·renderer 스레드로 이동, X서버 스레드 해소 | 높음(WSI 체인 완성 필요); 게스트 소프트웨어 라우트와의 정합 | 오프로드 분기 카운터(계측 APK 재사용) |
| B2 | 무변화 present 조기 폐기 | lorie present 수신 시 damage가 비어 있으면 소프트웨어 경로 진입 전 드롭(상한 몇 ms 디바운스) | 발신률 그대로면 유지 비용만 절감(중간) | lorie 패치·재빌드(계측 패치 체인 재사용) | 분기 카운터 신설 |
| B3 | present 코얼레싱 | X서버가 present를 vsync 단위로 병합(최종 1장만 처리) | 49/s→~디스플레이 Hz 상한 | 지연 증가 가능 | 동일 |
| B4 | 복사 자체 경량화 | damage rect 단위 복사 확인(전체 프레임 복사 여부), NEON/캐시 힌트 | 소폭~중간 | 파인 튜닝 | 복사 µs 계측 |

### C. 구조 대안

| # | 접근 | 요지 | 판단 |
| --- | --- | --- | --- |
| C1 | Weston 제거(Hyprland↔lorie 직결) | Hyprland는 Wayland, lorie는 X 서버 — 중간 변환계층 필연. aquamarine에 X11 백엔드 없음 [계약, 2026-10-06 조사] | 단기 불가, 기록만 |
| C2 | 화면 꺼짐/백그라운드 시 present 경로 분리 | 화면 off 시 7.1%로 급감 [실측] — 상시 소등 환경에서는 이미 효과 있음 | 동작 확인됨, 별도 작업 불요 |

### D. 검증 도구 (모든 접근의 공통 인프라)

- D1. 계측 APK(v4 패치) — present 분기·업로드·fence 카운터 재사용 가능
  (`experiments/termux-x11-thread1-profile/`, 패치 검증 PASS 상태).
- D2. Perfetto system-wide trace — 커널·GPU 포함 확정이 필요할 때.
- D3. syscall 검증 계약 — §1 교훈 반영: tid 지정 attach, 조건·스레드 명시.

## 4. 권장 순서

1. ~~A1~~ **완료(2026-11-21)**: 발신자 = Hyprland, idle 매 프레임 풀스크린 damage 확정
   (§2). 이후 선택은 A3으로 수렴했다.
2. ~~A3~~ **완료(2026-11-21)**: 발생원(age=0 스텁) 수리 + 빈 damage readback 스킵.
   idle Hyprland 54.1 → 4.1 %/core(클린 샘플), 풀스크린 damage 29.76/s → 0.
   vfr=true은 수동 갱신 동결로 기각(§3-A3). 잔여 idle 축은 weston의 무손상
   커밋 처리(4-9 %/core)와 X 앱 0.0% — 다음 레버는 B2 또는 업스트림
   no-op 커밋 감소.
3. ~~B2~~ **2026-11-21 재평가 — 보류**: A3 실측으로 B2의 전제가 소멸했다. lorie 패치가
   줄이려던 X 앱 스레드 비용이 **0.0 %/core**로 측정됐고, 잔여 idle 비용(weston 4-9 %
   /core의 무손상 커밋 처리, Hyprland 1.4-4.1 %/core)은 전부 X 와이어 상류라 lorie
   패치의 사정권 밖이다. 계측 APK 체인(실험 README §6)은 첫 빌드·APK 서명 배포 승인
   게이트가 있는 다소간 공정인데 측정 이득이 0이다. 재개 조건: 게스트 회귀로 X 앱
   상시 비용이 복원되는 것이 와이어로 관측될 때.
4. **A4** (weston-host): A3으로 발신이 끊기면 불필요 — 보류.
5. **B1** (ahb-wsi 재개, 장기): 구조적 해법 — 게스트 GPU 라우트와 함께 볼 때만 의미.
   vfr=true 재검토도 이 축(SHM frame-scheduler 재작업)에 속한다.

## 5. A3 사후 검증 — 지연·스트레스·픽셀 정합성 [실측, 2026-11-21]

`termux-x11-a3-latency-stress-20261121-01` — A3 적용 빌드가 절감만이 아니라
반응성·한계 부하·정합성을 훼손하지 않는지 확인.

| 검증 | 결과 |
| --- | --- |
| 디스패치→첫 반응 프레임 | hyprctl 반환 후 **15-27 ms**(작업공간 전환·창 닫기 — 60Hz 기준 1-1.5프레임). 실행류(foot spawn)는 172-183 ms로 프로세스 기동이 지배 |
| 풀 스크롤 스트레스(foot yes-flood) | Hyprland **46.6-47.0 %/core**, weston 4.4-4.5, lorie 3.9-4.1 — **stock의 idle(54.1 %/core)보다 낮다**: 가만히 있을 때가 실사용 1창 전체 스크롤보다 무겁던 역전 해소 |
| 스트레스 중 페이싱 | 커밋 36/s, 갭 중앙값 28 ms·**최대 32 ms — 스톨 0**. damage 100% 창 영역(풀스크린 damage 0)으로 스트레스에서도 damage 추적 유지 |
| 픽셀 정합성 | grim 캡처 idle / 플러드 중 / 종료 후 **전부 PASS** — age 기반 readback 스킵이 화면 정합을 훼손하지 않음(시계 라이브 갱신, 잔여 고스트 0) |

측정 계약: 지연은 WAYLAND_DEBUG 와이어(첫 damage_buffer) 대 UTC ms 정렬,
디스패치는 이 빌드의 Lua 래핑(hl.dsp.*) 구문으로 — 표준 hyprctl 문법은 조용히
실패해 와이어 반응 부재로만 검출된다. 터치→렌더 전체 경로는 기기 PIN 잠금으로
미측정(헤드리스 디스패치 경로만). 계측 세션 절대치는 디버그 직렬화 오버헤드
포함(상한 성격).

## 6. 프레임클록 120Hz A/B + 터치 경로 측정 [실측, 2026-11-21]

`termux-x11-refresh120-touch-20261121-01` — 사용자 체감 "느려 보임" 추적. 패널은
120Hz로 동작(SF 활성 120.00001, 144 지원)인데 게스트 가상 클럭만 60000 기본값이었다.
A2의 "강등 불가"는 하향 이야기 — **상향은 `display-refresh.json`(검증자 허용값)만으로 가능**.

| 항목 | 60000 | 120000 |
| --- | --- | --- |
| idle 커밋 | ~60/s | **정확히 120/s** (클럭 비례) |
| idle damage | 0/s | 0/s (A3 억제 유지) |
| idle CPU (%/core) | H 4.1 / W 4.4-8.8 / L 0.0 | H 3.7-3.9 / W 9.7-9.9 / **L 11.3-11.9** |
| 디스패치 반응(반환→첫 damage) | 15-27 ms | **15-27 ms (변화 없음)** |
| 플러드 처리량 | 36.1 커밋/s (갭 최대 32ms) | **51.9 커밋/s (+44%, 갭 최대 23ms)** |
| 플러드 Hyprland | 46.6-47.0 %/core | 63.9 %/core |

**해석**: 반응 지연의 바닥은 프레임 슬롯(16.7→8.3ms)이 아니라 렌더+SHM readback
파이프라인(~19-22ms/프레임, 1920×1280)이다. 120Hz는 지연을 줄이지 않지만 처리량
상한을 올려 애니메이션·스크롤 부드러움을 개선한다(유효 프레임 ~52fps에서 포화).
idle 대가는 weston+lorie 합산 ~+16 %/core. **120000 유지 결정**(체감 우선; 되돌림은
display-refresh.json 60000 또는 파일 삭제 후 재시작).

**터치 경로(잠금 해제 후 최초 실측)**: 주입→와이어 도착 5-7 ms(터치 IC 제외 전 구간),
도착→반영 프레임 15-22 ms(커서 trail damage로 귀속 검증). 게스트 구간 터치→렌더 ≈
20-30 ms — 지각상 즉응 영역. 상단바 클릭 2종은 이벤트 도착에도 반영 없음(미해결).

**시사점**: 해상도 상향은 파이프라인 상한과 직접 상충(픽셀당 비용). UI 축소 요구는
해상도가 아니라 `OMARCHY_SCALE`(현재 1.5 하드코딩) 조정이 렌더 비용 불변 경로다.

## 7. 스케일 1.75 적용 + 프레젠테이션 꼬리 실측 [실측, 2026-11-21]

**스케일**: 사용자 체감('조금 키우면 좋을 것 같은데')으로 `OMARCHY_SCALE` 1.5→1.75
적용(기기 런타임 repin + 레포 소스 반영). Hyprland는 1.75를 **1.6666666(5/3)로 스냅**
(정수 논리 1152x768 확보) — UI 약 +11%, mode 1920x1280@120·reserved 불변. 소수
스케일 렌더 정합성은 grim+비전 검증으로 이상 없음(바 43px, 텍스트 선명, 파손 0).

**프레젠테이션 꼬리(lorie post→패널 광자) 최초 실측** — `dumpsys SurfaceFlinger
--timestats`(레거시 --latency는 BLAST 레이어에서 전부 0, gfxinfo는 네이티브 렌더러라
빈 출력). 플러드(foot yes) 15초: 레이어 averageFPS **49.53**, drop 0, lateAcquire 0,
post2acquire **0ms**(즉시 인계), latch/acquire→present **~10ms**(다음 vsync). 즉
안드로이드 꼬리는 깨끗하고 post→광자 ≈ 10ms — 터치→광자 총 ≈ 30-40ms.

**'느려 보임'의 본체 확정**: 모션 중 P2P 간격이 16ms 396 / 24-25ms 335로 **교대**
(P2P delta ±8-9ms 양봉) — 프로듀서(~19-22ms/프레임, 렌더+SHM readback)가 120Hz
vsync 그리드(8.33ms)와 2:3 얼라이싱. 평균 ~50fps인 데다 간격까지 불균일해 120Hz OLED
에서 뚝뚝 끊김으로 체감. **지연이 아니라 캐던스**가 문제이므로 B1(파이프라인 프레임
상한 완화)이 유일한 실질 레버. idle 대조: 정지 화면에서 damage 0 노오프 커밋이
체인을 그대로 통과해 패널이 **125fps 전부 8ms 균일**로 재생 — B1은 idle 전력(SF·패널
120fps 무의미 트래픽, lorie 11-12%/core)에도 직결.

**상단바 탭 무반응 해명(§6 미해결 해소)**: WAYLAND_DEBUG 상세 — 탭 4종 전부
button 도착(18-22ms)했으나 wl_pointer.motion은 스와이프 구간에만 존재. `input tap`은
좌표 갱신 없이 DOWN/UP만 주입 → 포인터는 마지막 위치(omarchy-background 풀스크린
레이어)에 머물고 button도 그쪽으로 전달, omarchy-bar는 enter 자체를 못 받음.
**컴포지터 버그가 아니라 주입 도구 특성**. 실물 터치(절대 좌표 모션 동반)는 정상
라우팅 추정(원격 미검증). 부수: lorie는 터치 드래그를 현재 커서 위치 기준 상대
모션으로 변환(첫 모션 974,640 vs 부팅 커서 960,640) — 터치로 좌표를 찍는 동작은
구조적으로 성립하지 않음.

## 8. 터치 입력 모드 전환 — trackpad→simulated touch [실측, 2026-11-21]

사용자 보고 '터치 성능이 전혀 제대로 나오지 않는다'의 본체: **Termux:X11 앱
프리퍼런스 touchMode=1(TRACKPAD)**. 소스(TouchInputHandler.java)상 트랙패드
모드의 탭은 커서를 손가락 위치로 옮기지 않고 **현 커서 위치를 클릭**하며 드래그는
상대 이동 — 손가락 탭이 어디를 찍어도 커서가 마지막에 있던 자리가 눌리는 구조.
§6·§7의 '탭 무반응' 관측도 같은 뿌리(모션 없는 탭+stale 커서).

**모드 2(SIMULATED_TOUCH) 전환**(force-stop→prefs XML→재시작)으로 절대 좌표
탭·드래그 성립. 와이어 검증: 탭마다 모션이 정확히 손가락 게스트 좌표(480,350 /
150,10 / 840,10 / 45,10), 라우팅도 ws2→omarchy-bar(첫 관측)·홈→런처 surface
매핑·데스크→배경으로 정상 분기. **탭→시각 반응 28-31ms**(워크스페이스 전환 29 /
런처 풀스크린 31 / 시계 위젯 28) — 터치→광자 ~40ms로 체감 즉응. 제스처 매핑:
1손가락=좌클릭, 2=우클릭, 3=중클릭, 롱프레스=드래그, 2손가락 스크롤.

전환 후 플러드 스트레스: averageFPS 51.97·drop 0·P2P 16/24-25 패턴 동일 —
렌더 파이프라인 무회귀(입력 전략은 렌더와 직교). 캐던스 지터(§7)는 B1 과제로 남음.

## 9. B1 GPU 라우트 복원 — 차단 3단 규명과 Aug-31 바이너리 복구 [실측, 2026-11-21]

사용자 결정("그 비용으로 GPU로 해결")으로 B1을 실행했다. 결론부터: **캐던스 지터의
본체(§7)였던 ~50fps 16/25ms 얼라이싱이 완전 소멸하고 120Hz 정격 8ms 균일·탭 반응
~3×를 회복**했다. 코드 신규 작성 0 — GPU 시대 바이너리 복원만으로.

**차단 원인은 3단이었다.** ① 11-18 damage 배포와 함께 들어간 자체 패치
`aquamarine-parent-versions`가 `zwp_linux_dmabuf_v1` v4 미만 바인딩을 거부
(0.15.1의 initDmabuf는 feedback v4 전용 — 업스트림에서 v3 경로가 빠졌다).
② Weston 부모는 v3만 광고(와이어 실증: `global(14, "zwp_linux_dmabuf_v1", 3)`).
③ 11-18 재빌드가 `HYPRLAND_GL_DMABUF_EXPORT` 패치를 코퍼스에서 상실했다 —
strings 대조로 현 damage-era 빌드에는 `HYPRLAND_EGL_NO_MODIFIERS`만 남고 Aug-31
빌드에 GL_DMABUF_EXPORT/SHM_DAMAGE/SHM_GLFINISH/SHM_PROFILE/EGL_SURFACELESS가
전부 있음을 확인. `AQ_SHM_ONLY=1`(이슈 #13)은 이 우회의 정책 낙인이었다.

**복구 경로**: Aug-31 바이너리쌍(Hyprland c1f642c1… / hyprctl b3a44b05…)이
`ws-aq-logs/backup-20261118-damage/`에 생존했고, `libaquamarine.so.0.14.0`은
게스트에 원존재(11-18 배포가 0.15.1을 추가만 함, `.so.13` 심볼릭 유효). 두 바이너리만
이식했다 — v4 게이트는 패치된 aq의 인공물이라 aq 0.14는 v3으로 그대로 협상한다.
Aug 빌드는 `--watchdog-fd`(start-hyprland 계약)·Lua(바/런처) 모두 보유. 이식 sha가
게스트 SHA256SUMS 기재값과 일치(11-18 배포가 manifest를 안 고쳤으므로 복원이
무결성 일치를 회복). damage-era 쌍은 `ws-aq-logs/backup-20261121-gpu-restore/`에
보존 — 재이식이 즉시 되돌린다.

**스트레스 실측**(touchmode2 §8과 동일 절차): 플러드 averageFPS **123.33**·drop 0·
P2P **8ms=949/962(98.6%)** — SHM 51.97fps/16-24-25 혼재와 대조. 프로듀서 병목
(렌더+readback 19-22ms)이 제거되며 Hyprland 플러드 CPU **66.6→22-26%**. 탭→반응
**8.5-15.7ms**(SHM 28-31ms). grim 픽셀 전환 반영·결정론 PASS, 세션 5회 재시작
무크래시(10월의 데스크톱 크래시 모드 미발현).

**잔여 비용(정직 기록)**: idle에서 발신 damage_buffer가 매 커밋 INT32_MAX 풀스크린
(aq 0.14의 age 스텁 — A3 패치가 GPU 경로엔 없음)이라 weston+lorie가 ~107fps 전면
리컴포지트 — lorie idle ~48%/core는 SHM 시대와 동일. 또한 weston→lorie는 여전히
X11 SHM 복사(AHB 턴ip 드라이버 바이너리 실종, graphics-ahb 미설치). 후속 레버:
① export 패치 코퍼스 복원 + parent-versions 게이트 완화(v3 경로 이식)로 두 시대
장점 융합 ② AHB 리빌드(B1b). 레포 기본값(AQ_SHM_ONLY=1)은 불변 — 재빌드 시
SHM으로 회귀하는 기기-레포 불일치는 영수증이 계약화.

**GPU 3D 스트레스**(같은 날, `gpu-stress.json`): foot 플러드가 2D 텍스트였다면
3D로 직접 압박 — 게스트 내장 es2gears_wayland(GLES 풀스크린 1152×768)·vkgears
(Turnip Vulkan, 자체 97.6-101.7fps)·둘 동시(20s 소크). 전 구간 **drop 0, P2P 8ms
82% + 16ms 18%(24/25ms≈0), GPU 클라이언트 CPU 3.7-7.4%, 온도 피크 50.5°C(+1.1)**,
pid·토큰·dmabuf fd 불변, 소크 후 grim 정상 — 10월 크래시 모드 미발현. 16ms 분획은
클라이언트 ~100fps FIFO 페이싱의 반영(foot 플러드 순수 프로듀서에서는 8ms 98.6%).
GPU 클라이언트 실행 계약: 게스트 GPU env(kgsl 오버라이드·VK_ICD·LIBGL_DRIVERS_PATH)
미러링 필요 — 누락 시 zink 폴백 VK_ERROR_INCOMPATIBLE_DRIVER.

**최대강도 복합**(같은 날, `gpu-stress-max.json`): MSAA4는 기기 상한(-samples 8
거부). vkgears MSAA4 mailbox ×3 + es2gears = **GPU 4컨텍스트 동시 포화** 150s+ 소크
→ 체인 **115.5fps·P2P 8ms 91.8%·drop 0**(~334s 장창 38,493프레임), 온도
49.8-52.1°C. 그 위에 foot yes CPU 플러드를 얹은 **CPU+GPU 최대 복합**에서도
**106-111fps(3연속 창)·drop 0**, Hyprland 22.2%(순수 foot 플러드와 동일), 온도
64.1-69.9°C(+17). 클라이언트 자체 fps는 13.7-172.8로 격발진하지만 부하 증가에
평균이 오히려 상승(단독 44.0 < 스웜 61.6 < 복합 70.6) — **써멀·경합 아닌 mailbox
페이싱 분산이 본체이고 체인에 미전파**. 열 설계는 CPU가 지배(GPU 단독 +1.6°C vs
CPU 복합 +17°C), 전원 킬 후 ~40s 만에 53.2°C로 급냉각. 회복·안정성: 킬 후
89.5fps 수렴(GPU 클럭 램프다운 단면), pid·세션 시그니처·weston dmabuf 12 fd 불변,
grim 정상. 도구 함정: plain shell(shell 계정)의 kill은 타 앱 프로세스에 **은밀
무효** — run-as com.termux kill 필요; adb shell의 foot 실행은 포크가 stdout 파이프를
상속해 행 — 기기 측 &로 회피.

## 10. 게스트 앱 호환성 매트릭스 [실측, 2026-11-22]

GPU 라우트 복원 후 "지원 앱은 최대 지원 + omarchy 내부에서 쉽게" 관점의 전수
사전 테스트. 상세·증거 sha는 `termux-x11-app-matrix-20261122-01/app-matrix.json`.

- **비디오**: hw 디코드는 플랫폼 SELinux(/dev/video32/33)로 구조 차단 —
  SW 디코드 헤드룩(h264 1080p30 10×·hevc 9×·4K30 3.9×) 안에서 mpv=Turnip GPU
  렌더(vo=gpu, 1080p30 CPU 37%), 브라우저=SW 합성 38-39%로 실용선 확보.
- **브라우저**: chromium은 proot fd 소유권 검증과 구조 충돌로 사망(부활 불가).
  **firefox 160 = 표준 브라우저 확정** — 설치는 호스트 다운로드+pacman -U
  레시피(스테일 DB·미러 404 회피), nss 3.134/nspr 4.41 승격 필요(패키지
  Depends에 버전이 없어 실행 시 적발). 순수 기동(어떤 env 없이) PASS, 기본
  브라우저화. WebRender 하드웨어는 'Failed to create EGLConfig'(kgsl·zink 공통,
  안드로이드 mesa EGL 빌드 소인)으로 SW-WebRender 폴백 — 렌더 품질 완전.
  **zen 1.24.3b(aarch64 공식 tar)도 기동·마이그레이션 PASS**(동일 Gecko 제약,
  웰컴 애니메이션은 SW 합성이라 CPU ~94%/core 유발).
- **GTK 앱 전역 장애 1건 수리**: gdk-pixbuf 2.44는 이미지 로딩을 glycin 로더 →
  bwrap 샌드박스로 위임하는데 proot는 user namespace 불가 → 로더 사망 → GTK
  fatal assertion(evince SIGABRT 포함, SVG 아이콘 쓰는 앱 공통). `/usr/local/bin/
  bwrap` 심 v2(옵션 인자수 파싱·--setenv 반영·첫 비옵션 인자 exec)로 게스트
  전역 수리. evince PDF 렌더·imv(kgsl×3+dmabuf)·nautilus(kgsl+dmabuf×8) PASS.
- **X11**: Xwayland는 Hyprland 소유로 구동(`-shm :0 -rootless`)하나 xauth
  쿠키가 미노출 — 외부 셸 X11 클라이언트는 인증 거부. GTK/Qt는 Wayland
  네이티브로 전부 동작해 실용 제약 없음.
- **통합 갭**: bwrap 심·mpv 계약·zen.desktop은 기기 단 아티팩트(재프로비저닝
  시 소실) — 게스트 오버레이 편입 과제. 브리지 browser_inside_route는 여전히
  chromium.desktop→안드로이드 Chrome 인텐트 위임 설계.

## 11. receipts

- `build/diagnostics/termux-x11-guest-realuse-20261122-02/` — 실사용 자동 기동 검증
  (alacritty GPU PASS·VS Code 조건부·세션 아키텍처 해명·zink 세션 크래시 사건·
  수송 레시피·재현 시험 BLOCKED 인계) (receipt.json, realuse.json; 원본 로그·PNG sha 위임).
- `build/diagnostics/termux-x11-browser-gpuwr-20261122-01/` — 브라우저 GPU 가속 판정
  (부분 GPU 모델·실패 사슬 전문·레버 3종·zen 재실측 불가) (receipt.json, gpuwr.json;
  원본 로그·PNG sha 위임).
- `build/diagnostics/termux-x11-app-matrix-20261122-01/` — 게스트 앱 전수 매트릭스
  (비디오·firefox/zen·glycin-bwrap 수리·Xwayland) (receipt.json, app-matrix.json;
  원본 로그·PNG sha 위임).
- `build/diagnostics/termux-x11-gpu-restore-20261121-01/` — B1 GPU 라우트 복원
  (차단 3단 규명·Aug-31 바이너리 복구·스트레스) (receipt.json, restore.json,
  stress.json, gpu-stress.json, gpu-stress-max.json; 원본 로그 sha 위임).
- `build/diagnostics/termux-x11-touchmode2-20261121-01/` — 터치 모드 전환
  원인·검증·스트레스 (receipt.json, touchmode.json, stress.json; 원본 sha 위임).
- `build/diagnostics/termux-x11-scale175-presentation-20261121-01/` — 스케일 1.75
  적용 + 프레젠테이션 꼬리/캐던스 + 탭 무반응 해명 (receipt.json, scale.json,
  presentation.json, deadzone.json; 원본 sha 위임).
- `build/diagnostics/termux-x11-refresh120-touch-20261121-01/` — 프레임클록 120Hz A/B
  + 터치 경로 측정 (receipt.json, refresh-ab.json, touch.json; 원본 sha 위임).
- `build/diagnostics/termux-x11-a3-latency-stress-20261121-01/` — A3 사후 검증
  (receipt.json, latency.json, stress.json; 원본 로그·PNG sha 위임).
- `build/diagnostics/termux-x11-a3-agefix-20261121-01/` — A3 수리 측정
  (receipt.json, cpu-before-after.json, wire-vfrfalse.json, wire-vfrtrue.json,
  build-deploy.json; 원본 로그 sha 위임).
- `build/diagnostics/termux-x11-a1-commit-count-20261121-01/` — A1 발신자 규명 측정
  (receipt.json, per-second.json; 원본 로그 sha 위임).
- `build/diagnostics/termux-x11-thread1-syscall-20261120-02/` — 이 문서의 [실측] 전부
  (receipt.json, chain.json, strace 2종).
- `build/diagnostics/termux-x11-thread1-decomp-20261120-01/` — 3항 기각 측정 원본.
- `build/diagnostics/damage-deploy-20261118-01/receipt.json` — damage 배포 절감 이력.
- `build/diagnostics/thread1-baseline-20261118-01/` — 비계측 기준선 36.8%.

## 12. 브라우저 GPU 가속 종결 — 부분 GPU 모델 확정 [실측, 2026-11-22]

"그거 성능 가능하게 하는 방법 없어?"에 대한 최종 판정. 상세·전문·해시는
`termux-x11-browser-gpuwr-20261122-01/gpuwr.json`.

- **부분 GPU 모델**: zink 풀env GPU-live 암(kgsl fd+libvulkan 맵)의 about:support
  실측 — **WebGL 1·2 = 하드웨어**(`Mesa -- zink Vulkan 1.4(Adreno (TM) 830v1
  (MESA_TURNIP))`, WSI EGL 1.5 Mesa Project), **합성 = `WebRender (Software)`**.
  "kgsl fd는 gfxInfo 프로브 잔상" 가설 기각 — fd는 실재하는 WebGL 기계장이며,
  about:support만 GPU-live인 상관의 본체(그 페이지만 어댑터 열거 강제).
- **합성 HW화 불가 확정**: 실패 사슬 전문(로그) `Failed to create EGLConfig for
  WebRender! ×13 → Failed GL context creation for WebRender: 0 →
  RcANGLE(no shared GL) → Fallback WR to SW-WR`. 원점은 eglChooseConfig 0개로
  안드로이드 mesa kgsl·arch mesa zink 양 스택 공통, GPU 프로세스 무효화로도
  동일 — 우회로 없음. A/B 동률(비디오 GPU 48-56% ≈ SW 53.8-56%, CSS 애니
  100-124% ≈ 103-119%)도 합성 SW 양쪽으로 완전 설명.
- **실용 결론**: 일상 브라우징(스크롤·CSS·비디오)은 SW-WR 그대로가 상한.
  WebGL 콘텐츠만 하드웨어 이득 — 주 사용처가 아니므로 env 상시 적용 불필요.
  순수 기동(무 env)이 표준인 §10 결정 유지.
- **zen 재실측 불가**: 5회 런치(GPU-env·SW-env·래퍼 기본·기본 페이지) 전부
  조용한 조기 사망(<10s~<65s, 로그 무크래시 메시지, RAM 여유 충분). 전일
  매트릭스 PASS와 불일치 — 기기 상태 드리프트 의심, 재부팅 후 재확인 과제.

## 13. 실사용 수준 — native GPU GUI·Electron 자동 기동 [실측, 2026-11-22]

"실사용 수준까지 올리고 싶다 — native shell(Rust GUI·GPU 계열)과 Electron
계열이 자동으로 잘 되는지"에 대한 검증. 상세·전문·해시는
`termux-x11-guest-realuse-20261122-02/realuse.json`.

- **세션 아키텍처 전모 해명**: state.json·세션 자식 environ 실측으로 체인
  확정 — `termux-x11(X :20) → weston(kiosk·gl) → proot-guard → dbus-run-session
  → omaroid-hyprland → 게스트 앱(wayland-1)`. 슈퍼바이저
  `omarchy_runtime.py _supervise`는 비정상 사망 시 같은 부팅 내 start/stop를
  설계상 거부(복구는 재부팅 후 복구 증명 재실행이 유일 경로). 세션은 GPU
  스택 전량을 export(`MESA_LOADER_DRIVER_OVERRIDE=kgsl`,
  `FD_KGSL_ENABLE_DMABUF=1`, `LIBGL_DRIVERS_PATH`, 120Hz mailbox present) —
  **세션 내부 사용자 기동은 env 주입 없이 자동 GPU**.
- **alacritty(Rust GPU GUI 대표) = PASS**: kgsl fd×3+dmabuf×2(imv 동일 서명),
  libEGL_mesa/libgallium maps 407개, `/kgsl-3d0` 직접 매핑. wtype 타이핑→bash
  실행→출력 렌더 완전 상호작용, 4000자 버스트 렌더 CPU 6틱, idle 극저.
  `pacman -S alacritty` 1회 설치로 실사용 준비 완료.
- **VS Code(Electron 대표) = 조건부 작동**: 순수 기동은 chromium과 동일
  SIGTRAP(FD-ownership, proot 구조 제약의 Electron판). 우회 체계:
  `ELECTRON_DISABLE_SANDBOX=1`(profile.d 전역)이 SIGTRAP을 소멸시키고
  `--ozone-platform=wayland`(PATH 심)로 풀 렌더 — SW 합성 폴백이라 §12
  firefox와 동일 부분-GPU 모델. argv.json `disable-sandbox`는 무시됨,
  신형 Electron은 `ELECTRON_OZONE_PLATFORM_HINT` env도 무시(CLI만 유효).
- **대형 파일 수송 레시피**: VS Code 387MB — code.visualstudio.com 게스트
  직접 curl은 HTML 폴백, adb push는 0.2MB/s. **호스트 Tailscale HTTP 서빙 →
  게스트 curl**이 sha 완전 일치 평균 ~3MB/s(릴레이=tok 경유 상한).
- **Electron 세션 크래시 사건(22:36:54)**: 2회째 wayland 런치 중
  `MESA: error: zink: swapchain killed` 직후 weston SIGTERM → 세션 전체
  사망(첫 런치는 렌더 성공). 슈퍼바이저 설계상 재부팅 복구뿐. 재부팅 후
  클린 세션 재현 시험 결과는 realuse.json `post_reboot_repro_test`.
