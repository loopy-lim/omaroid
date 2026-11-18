# Weston native patches

대상: weston 14.0.2 (기기 실측 확정, `build/diagnostics/bootloader-weston-version-20261114-01/`).
소스: `https://gitlab.freedesktop.org/wayland/weston/-/archive/14.0.2/weston-14.0.2.tar.gz`
아카이브 sha256: `633f4e0f232ad150300c95ffcbc646fedf1349487bf389dbd2045fa69013d6e2`

## occlusion-repaint-suppress.patch

sha256: `6e06d03d84e0bb5601e4046178a78e1e91693aceb2768db41464f7e733f3e015`

GitHub 이슈 #3-2. 데스크톱 모드에서 Android 화면이 Termux:X11 창을 완전히 가린 동안
Weston이 계속 합성·present하는 것(실측 ~90건/5s, termux-x11은 drop하지만 Weston은 계속 그림)을 끊는다.

- `struct weston_output`에 `repaint_suppressed` 추가 — 억제 중 damage는 paint node에 계류되고,
  해제 시 `weston_output_damage()` + `weston_output_schedule_repaint()`로 전체 재합성.
- `weston_output_check_repaint` / `weston_output_schedule_repaint`에서 억제 조기 반환
  (기존 `WESTON_OUTPUT_POWER_FORCED_OFF` 게이트와 동일한 자리 — power_state는 뷰 할당·DPMS와
  얽혀 있어 재사용하지 않는다).
- x11 백엔드: 이벤트 마스크에 `XCB_EVENT_MASK_VISIBILITY_CHANGE` 추가(Termux bionic 헤더로
  실측: `XCB_EVENT_MASK_VISIBILITY_NOTIFY`는 존재하지 않는 상수였음 — 에뮬레이터 빌드에서 적발),
  `XCB_VISIBILITY_NOTIFY` 처리(`FULLY_OBSCURED` ↔ 가시 전환 로그 포함),
  `x11_output_start_repaint_loop` 진입 게이트.

불변식: 억제는 "새 repaint 시작"만 막는다. 진행 중 프레임은 완결되며, 프레임 콜백이 멈추면
중첩 클라이언트(Hyprland) 렌더 루프도 스스로 대기한다 — freeze lease와 같은 자가 정지 형태.

### 에뮬레이터 실증 결과 (2026-11-15, `experiments/weston-occlusion-emu/`)

패치 기계 동작(마스크 상수·수신 경로)은 정상이나, **Termux:X11(Lorie)은 호스트 수준
가림을 X 클라이언트에 전혀 알리지 않는다** — xcb 프로브가 map 시 최초 1회(state=0)
외 VisibilityNotify 0건, 복귀 시 Expose도 0건; Lorie 소스 대조상 surface 파괴는
렌더러 휴면으로만 귀결되고 dix 재스택 경로가 없다. 결과: 가림 중에도 weston repaint
지속(CPU 0.8% vs 무부하 바닥 0.0%, x86 에뮬레이터 1024x600). **이 패치는 Termux:X11
호스트 하에서는 발동하지 않는다**(진짜 X11 호스트 — 다른 X 윈도우가 가리는 환경 — 에서는
유효). #3-2의 실현은 호스트 측 신호(Lorie 루트 프로퍼티 등)가 필요하다 — 대안 목록은
실험 README §6.

## termux-optional-libinput.patch

sha256: `5e52dc8ff4efc59db63c0b447f24f83fcdea766abe4f9833303e88cf956a54ab`

빌드 전용 패치(동작 무변경). Termux 저장소(aarch64·x86_64 모두)에 `libinput`/`libudev` 패키지가
없어 weston 14.0.2의 무조건 의존(`meson.build:150`-151, `libweston/meson.build` libinput-backend
정적 라이브러리)이 빌드를 차단한다. Termux 공식 weston 16.0.2 패키지도 libinput 없이 링크되므로
동일한 제약. x11 백엔드 빌드(-Dbackend-drm=false)에서 libinput은 런타임에 미사용:
입력은 X 이벤트 → xkbcommon-x11 경로로 들어온다.

- 루트 `meson.build`: 두 의존을 `required: false`로, 둘 다 있을 때만 `HAVE_LIBINPUT` 정의.
  drm 백엔드 빌드 시 libinput 부재면 명시 error(원본 보존).
- `libweston/meson.build`: `libinput-backend` 정적 라이브러리를 `if dep_libinput.found()`로 랩.
  원래 이 라이브러리는 backend-drm만 링크하므로 drm=false 빌드에서는 도달 불가.
- `frontend/main.c`: `#include <libinput.h>/<libevdev/libevdev.h>`와 weston.ini [libinput]
  장치 설정 함수 3개(`configure_input_device{,_accel,_scroll}`), `load_drm_backend` 안의
  `config.configure_device` 대입을 `#ifdef HAVE_LIBINPUT`으로 가드. libinput이 있는 환경에서는
  전처리 결과가 원본과 동일.
- `clients/meson.build`: simple-clients 표의 `dependency('libudev')` 평가를 선택 여부와
  연동(gbm 디스에이블러와 동일한 `required:` 조건). simple-clients=damage 빌드에서
  dmabuf-feedback용 libudev 조회가 무조건 실패하던 것을 고친다.
- `shared/xalloc.h`·`clients/touch-calibrator.c`·`clients/desktop-shell.c`: bionic에는
  `program_invocation_short_name`이 없으므로 `__ANDROID__`에서 `getprogname()`으로 대체(로그 출력).
- `libweston/input.c`: 사용하는 심볼 없이 포함된 glibc 전용 `values.h`를 `__ANDROID__`에서 제외.
- 루트 `meson.build` memfd_create 탐지: `cc.has_function()`은 자체 프로토타입으로 링크만
  확인하므로 bionic에서 헤더에 선언 없는 심볼까지 HAVE_MEMFD_CREATE로 잡힌다. sys/mman.h
  선언 여부로 검사하고, 없으면 XDG_RUNTIME_DIR tmpfile 폴백(원본 경로)을 탄다.

빌드·배포(예정): Termux 네이티브 환경에서 weston 14.0.2 + 본 패치 재빌드 → 기존
`weston-host` payload 레이아웃(bin/lib/lib/weston)으로 수납 → `termux/omarchy_host_install.py`
manifest 갱신. 현재 payload는 lfdevs/anland-termux 5.13.3 사전 빌드 deb(sha 고정)이므로
교체 시 manifest·저널 체인을 함께 재생성해야 한다.

## Termux 실행 시 주의 (2026-11-15 에뮬레이터 실측, `experiments/weston-occlusion-emu/` §5)

1. **MIT-SHM은 앱 도메인에서만 동작**: Termux `libandroid-shmem`은 `/dev/ashmem` 경로
   (API<26 빌드)이며, `adb shell run-as`(shell 도메인)에서는 SELinux EACCES로
   `shmget`이 실패해 x11 백엔드가 "failed to allocate SHM segment"로 죽는다.
   앱 프로세스(Termux 앱 세션)에서는 정상 — 기기 정상 사용 경로는 영향 없음.
2. `-Ddesktop-shell-client-default=none` 금지(문자열 "none"이 그대로 셸 클라이언트가 됨).
   기본값 유지 또는 weston.ini `[shell] client=<libexec>/weston-desktop-shell`.
3. wayland 소켓명은 `wayland-0`로 가정하지 말고 XDG_RUNTIME_DIR에서 탐색할 것.

