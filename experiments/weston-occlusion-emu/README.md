# #3-2 weston occlusion 억제 — 에뮬레이터 실증 (2026-11-15)

목적: 이슈 #3-2의 전제 — "Termux:X11(Lorie)가 가림(occlusion)을 X 클라이언트에
`VisibilityNotify`로 전달하고, `occlusion-repaint-suppress.patch`가 repaint를 억제한다" —
를 실기기 대신 **x86_64 에뮬레이터**에서 판정한다. 실기기 네트워크 이탈 중 대체 수단으로
수행했다(사용자 지시: "시뮬레이터에서 실험").

표기: **[실측]** = 이 실험 관측(raw/ 참조). **[소스]** = 업스트림/벤더 소스 대조.
**[추론]** = 관측+소스로부터의 해석.

## 0. 판정 요약

| 항목 | 결과 |
| --- | --- |
| 패치 기계 동작(마스크·핸들러) | ✅ 정상 — VisibilityNotify 수신 자체는 가능 [실측] |
| Lorie가 호스트 가림을 X 이벤트로 전달 | ❌ **전달 안 함(사건 0건)** [실측+소스] |
| 가림 중 repaint 억제 발동 | ❌ 미발동 — 가림 중에도 repaint 지속 [실측] |
| #3-2 결론 | VisibilityNotify 경로는 Termux:X11 호스트 하에서 **불발**. 호스트 측 신호 없이는 억제 불가 |

## 1. 환경 [실측]

- Android 에뮬레이터 x86_64, API 35, 커널 6.6.50-android15
- Termux(x86_64) + x11-repo. weston 14.0.2 = `native/weston/` 패치 2종 적용 후
  Termux clang으로 셀프 빌드·설치:
  - `occlusion-repaint-suppress.patch` (sha256 `6e06d03d…`, v2 — 상수 수정본)
  - `termux-optional-libinput.patch` (sha256 `5e52dc8f…`, v3)
  - meson: `-Dbackend-x11=true -Drenderer-gl=false -Dsimple-clients=damage …`
    (빌드 기록은 `native/weston/README.md` 참조)
- Termux:X11 앱 1.03.01-488dbbd + 컴패니언 `termux-x11-nightly` 1.03.01-6
  (`termux-x11 :0` = app_process + loader.apk 브리지; 셸 스크립트 원본
  `shell-loader/scripts/termux-x11.in` 대조 [소스])
- 실행 체인: Termux 앱 터미널 → `termux-x11 :0` 브리지 → weston
  (`--backend=x11-backend.so --renderer=pixman --idle-time=0`, 출력 1024x600 SHM)
  → weston-desktop-shell + weston-simple-damage(연속 damage)
- 렌더 확인: `raw/screen-weston-visible.png` [실측]

## 2. 실험 A — VisibilityNotify 전달 여부 (핵심) [실측]

독립 xcb 프로브(`scripts/emu-visprobe.c`, 200x200 창,
`EXPOSURE|STRUCTURE_NOTIFY|VISIBILITY_CHANGE` 선택)를 :0에 띄우고
앱 전환 사이클(가림→복귀→가림→복귀, 각 6s)을 관측했다.

`raw/visprobe.txt` 전문(이벤트 전량):

```
START 1794676371
MAP/UNMAP type=19 at 1794676371
VISIBILITY state=0 at 1794676371      ← map 시 최초 1회 (dix 표준 동작)
EXPOSE at 1794676371
```

- 사이클 전체에서 **추가 이벤트 0건**: VisibilityNotify는커녕 복귀 시 Expose도 없다.
- 프로브는 map 시 `state=0`(Unobscured)을 받았다 → 이벤트 마스크 상수
  `XCB_EVENT_MASK_VISIBILITY_CHANGE`는 올바르며(v2 수정 확정), 수신 경로는 동작한다.
  침묵은 수신 쪽 문제가 아니라 **발신 부재**다.
- 패치가 적용된 weston(창 마스크 동일)도 동일 사이클에서 로그 1줄도 없음
  (`raw/weston-emu.log` — "obscured/visible by host window stacking" 0건).
  패치 문자열이 설치 바이너리에 존재함은 strings로 확인(패치 미적용 빌드 아님).

## 3. 실험 B — 가림 중 repaint 지속 여부 (CPU) [실측]

weston pid 5740, `/proc/pid/stat` utime+stime (tick=10ms), 10초 창.
`raw/cpu-measurements.txt`:

| 상태 | ticks/10s | CPU | 조건 |
| --- | --- | --- | --- |
| BASELINE_VISIBLE | 16 | ≈1.6% | Termux:X11 포그라운드, damage 애니메이션 |
| OCCLUDED | 8 | ≈0.8% | Termux 앱으로 가림, damage 애니메이션 유지 |
| RESTORED_VISIBLE | 14 | ≈1.4% | 복귀 |
| OCCLUDED_IDLE_FLOOR | **0** | **0.0%** | 가림 상태에서 damage 클라이언트 kill |

- 대조군(IDLE_FLOOR)=0이므로, OCCLUDED의 8 ticks는 **전부 가려진 출력을 향한
  repaint 파이프라인 작업**이다. 억제 미발동을 수치로 확정.
- 절대치가 작은 것은 x86 에뮬레이터 + 1024x600 창 탓. 실기기(Y900)에서는
  동일 미억제 상태가 weston 38.2% CPU로 관측된 바 있다(이슈 원본 동기).
- com.termux.x11(Lorie X 서버 보유 앱)은 가림 중에도 프로세스 state=S
  (Android freezer 미적용) → X 서버는 요청을 계속 처리하며, weston은 막힘 없이
  계속 그린다 [실측].

## 4. Lorie 소스 대조 — 왜 이벤트가 없는가 [소스]

termux/termux-x11(서브모듈 lorie = Xorg xserver 벤더링) 대조:

| 지점 | 내용 |
| --- | --- |
| `lorie/src/main/java/…/MainActivity.java:875-889` `onPause` | 키보드 숨김·리스너 해제만. X 알림 없음 |
| `lorie/src/main/java/…/LorieView.java:309-310` `surfaceDestroyed` | `windowChanged(null)` 전달이 전부 |
| `cpp/lorie/cmdentrypoint.cpp:546-548` `windowChanged` | `renderer.setWindow(env, surface)`만 |
| `cpp/lorie/renderer.cpp:424-453` `setWindow` + `:784-786` `shouldWait` | surface=null → 렌더러 스레드 휴면. **dix 재스택/visibility 재계산 경로 없음** |
| `cpp/lorie/cmdentrypoint.cpp:550-555` `DDXNotifyFocusChanged` | 로더 커넥션(fd) 전용 통보 — X 클라이언트로의 이벤트 아님 |
| `cpp/xserver/dix/window.c` | VisibilityNotify는 X 수준 map/unmap/restack에서만 발생 — Lorie는 안드로이드 가림을 이 경로에 넣지 않는다 |

즉 Lorie의 X 의미론은 "X 화면은 항상 mapped·보임"이며, 안드로이드 수준 가림은
X 클라이언트에게 **관측 불가능**하다(렌더러가 조용히 소비를 멈출 뿐).

## 5. 부산 실측 (기기 빌드·실행에 반영 필요)

1. **libandroid-shmem 0.6/0.7(x86_64)은 `__ANDROID_API__<26` 빌드** → `/dev/ashmem`
   open 경로. `adb shell run-as`(shell 도메인)에서는 SELinux EACCES로
   `shmget` 실패 → weston x11 백엔드 `x11shm: failed to allocate SHM segment`.
   **앱 도메인(untrusted_app_27)에서는 정상**(`rc-probe` [실측]).
   실기기 사용(= Termux 앱 세션)은 앱 도메인이라 영향 없으나,
   run-as/디버그 세션에서 weston-x11 실험 시 반드시 앱 프로세스로 실행할 것.
2. `-Ddesktop-shell-client-default=none`은 문자열 그대로 셸 클라이언트가 되어
   weston이 즉사("libexec/none cannot run"). 런타임 우회:
   weston.ini `[shell] client=<libexec>/weston-desktop-shell` (`scripts/emu-weston-ini-setup.sh`).
3. weston wayland 소켓이 `wayland-0` 아닌 `wayland-1`로 잡힐 수 있음 — 클라이언트는
   소켓 명을 탐색해서 쓸 것(`scripts/emu-damage-start.sh`).
4. (빌드 단계 적발·수정 완료) `XCB_EVENT_MASK_VISIBILITY_NOTIFY`는 존재하지 않는
   상수 — `XCB_EVENT_MASK_VISIBILITY_CHANGE`로 교체(패치 v2). 이 에뮬레이터
   빌드가 실기기 빌드 전에 버그를 잡아줬다.

## 6. #3-2 이후 방향 (제안, 미결정)

VisibilityNotify 경로 폐기 판정을 전제로, 호스트 가림 신호를 얻는 대안:

- **(a) Lorie 측 루트 프로퍼티**: 가림/복귀 시 루트 윈도우 프로퍼티(예:
  `LORIE_OCCLUDED`)를 설정하고, weston 패치는 PropertyChangeMask로 구독해 억제.
  양측 변경이 작고 X 표준 기구만 쓴다. 단 Termux:X11 **APK 리빌드·재배포**가
  필요하다(제품 결정 사항).
- **(b) Termux 측 감시 데몬**: 안드로이드 포커스/화면 상태(dumpsys·브로드캐스트)를
  감시해 그래픽 스택(weston 이하)에 SIGSTOP/CONT. APK 불필요, 신호가 조잡하고
  복귀 지연 가능.
- **(c) 화면꺼짐만 타깃**: ACTION_SCREEN_OFF 수신 시에만 (b) 적용.

현재 패치(`occlusion-repaint-suppress.patch`)는 진짜 X11 호스트(다른 X 윈도우가
가리는 환경)에서는 유효하므로 유지하되, Termux:X11 하 효과는 없음을 문서로 못박는다.

## 7. 재현

스크립트는 `scripts/`(디바이스 /data/local/tmp 로 push 후 Termux 앱 터미널에서 실행).
핵심 순서: deps 설치 → weston 빌드(`native/weston/README.md`) →
`emu-weston-ini-setup.sh` → Termux:X11 앱 실행 → `emu-run-driver.sh` →
`emu-build-visprobe.sh` → 앱 토글하며 `emu-cpu-sample.sh`.
