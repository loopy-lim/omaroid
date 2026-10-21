# 비디오 freeze lease 패치 — Weston 잔여 38% 제거 (2026-10-21)

전제 문서: `2026-10-21-input-responsiveness-under-video.md`(원인), `2026-10-21-gap-closing-overhead.md`(우선순위).
이 문서는 1홉 직결의 잔여 오버헤드(Weston 38.2%)를 제거한 패치 세트의 설계와 근거를 남긴다.

## SIGSTOP이 수거된 원인 조사

4998a58이 제거한 프로세스 정지(SIGSTOP)의 실패 지점을 레포 전수 조사했다.

- `supervise()`(`termux/omarchy_runtime.py`)의 감시 루프는 `c.poll()`로 **종료**만 본다. SIGSTOP('T' 상태)은 `waitpid`가 보고하지 않으므로 순수 호스트 측 감시는 정지를 볼 수 없다.
- `termux/` 어디에도 정지 프로세스를 무응답 판정해 죽이는 코드가 없다(`processes.py` identity는 'T'를 산 존재로 취급, `capture()`/`live_peer()`는 procfs 메타·SO_PEERCRED만 확인 — 커널이 백로그로 완결하므로 정지 리스너도 통과).
- 대조적으로 **Hyprland는 proot 안에서 실행**된다(`omarchy_commands.py` `commands()`: `proot-distro login … -- Hyprland`, `PROOT_EXITKILL=1`). proot는 ptrace 기반이라 tracee의 SIGSTOP은 tracer에 먼저 전달되고, proot의 정지 처리는 stop-safe가 아니다. 관측된 "데스크톱이 사라짐"은 감독 트리(proot/트리)가 죽으며 `session-child-exited` → `retire()` 전체 철거로 귀결된 것과 유일하게 일치한다.

판정 [코드 전수 조사 + 실측 실패(4998a58 커밋 메시지) 정합]: 프로세스 정지는 **proot/ptrace 경계 때문에** 사용할 수 없다. 면제 표식(lease)으로 워치독을 우회하는 대신, 정지 지점 자체를 **damage 원천(Aquamarine SHM 출력 제출)**으로 옮겼다.

## freeze lease 설계 (적용 완료)

측정 근거: Weston 잔여 38.2%는 프레임 콜백 스레드밀 — Hyprland가 매 커밋에 풀프레임 damage를 찍으면(`Wayland.cpp` `sendDamageBuffer(0, 0, INT32_MAX, INT32_MAX)`) Weston이 가려져도 전체 4K를 재합성한다. Hyprland가 제출을 멈추면 damage가 0이 되어 Weston·termux-x11 모두 정지한다(1홉 실측 x11 1.8%와 동일한 성격).

1. **`native/omarchy/patches/aquamarine-video-freeze.patch`** (+`.json`, `third_party/omarchy.lock.json` 등록)
   - `CWaylandBackend`에 `loopyLeasePath`(=`$XDG_RUNTIME_DIR/video-direct.lease`, `AQ_SHM_ONLY=1`일 때만 해석) 추가.
   - `CWaylandOutput::commit()`: 버퍼 커밋인데 lease가 존재하면 `events.commit.emit()` + `state->consume()`만 하고 **attach/damage/commit/frame 요청을 생략**한다(null-buffer 경로와 동일한 소비 형태).
   - 루프 자기 제한은 기존 불변식 그대로: 커밋이 frame callback을 등록하지 않으면 다음 done이 없어 정지한다(`onFrameDone` 주석 참조). 해제 후 첫 입력 damage가 보통 경로로 재개 — 바쁜 루프 없음.
   - 상태 전용 커밋(enable/disable/mode)은 lease가 있어도 통과시킨다(세션 철거 경로 보존).
   - 업스트림 f31c47a1 + 기존 6패치 체인 위 preimage/patched SHA256 고정, `patch -p1 -F 0` 계약 준수. ARM VM 빌드(`tools/build_omarchy_graphics.py`)가 다음 생성에서 소비한다.
2. **lease 수명주기** (`termux/omarchy_android.py` `VideoDirect`)
   - `freeze()`: `O_CREAT|O_EXCL|O_NOFOLLOW`, 0o600, 내용 없는 존재 신호. EEXIST면 라이브 재생 소유자 검사 후 없으면 교체(stale), 있으면 `video-busy`.
   - `thaw()`: 서비스 finally · 루프 상시 재개 검사(lease 활성인데 `running()`이 아니면 해제 — 이전 SIGCONT 감시 폴링과 동일한 자리) · `serve()` 진입 시 stale 정리. 부팅 회복 프리플라이트도 장부 없는 일반파일을 정리하므로 이중 안전망.
   - 배선: `open()`은 chromium 기동 직전 freeze, 기동 실패 시 thaw.
3. **업데이터 9세대** (`runtime-update-freeze.json`): `DIRECT_RUNTIME_SHA`(8세대 스냅샷) 선행, 스코프 `omarchy_android.py` 단일. 터미널 임베디드 맵·`omarchy_install.py` 맵·`omarchy_terminal_install.py` SOURCE/PREVIOUS 체인·픽스처(`omarchy-terminal-684c2365.py`) 동기화 완료.

예상 효과 [gap-closing 실측 기반 추정]: 재생 중 Weston 38.2%·termux-x11 잔여 present → 컴포지터 오버헤드 ~0%(Chromium 자체 Viz 9%만 잔여). 프로세스 상태를 건드리지 않으므로 워치독 회수 실패가 재현되지 않는다. 해제는 즉시(파일 삭제) — SIGCONT 복귀 지연 없음.

배포 결과(2026-10-21 오후, 수납증 `build/diagnostics/video-freeze-deploy-20261021/`): 재부팅 → lr 잔존물(quickshell 트리 소켓·심링크 포함, voxtype) 정리 → start 치유(confirmed-stopped) → **9세대 런타임 업데이터 INSTALLED(applied = omarchy_android.py 단일)** → 터미널 명령 `ab2ffaa9…` 갱신 → 새 터미널로 세션 기동 검증(ready, xReady·hyprlandReady). Python 쪽 lease 수명주기는 기기에 반영 완료.

**AQ_SHM_ONLY 미스터리 해소(실기기 environ 확인):** 라이브 Hyprland 환경에 `AQ_SHM_ONLY`는 없었고, Weston fd 분석(memfd 0·dmabuf 24)으로 **실제 중첩 출력은 dmabuf 경로**임이 확인됐다 — 연구 문서들의 "SHM" 호칭은 구세대 잔어. 이에 따라 freeze 패치의 `shmOnly` 게이트를 **제거**하고 재생성했다(patch_sha256 `e69dad92…`, 게이트는 lease 존재 자체만). 게이트가 남아 있었다면 기기에서 패치가 영원히 발화하지 않았을 것이다. lock 체인 7/7 재검증 완료. C++ 커밋 경로는 ARM VM 재빌드 + 그래픽 배포 후에야 기기에서 활성화된다(Python lease 수명주기는 반영됨 — 바이너리 교체 전까지 lease 생성·삭제만 일어난다).

## damage 전파 스코프 (창 모드 레버 — 다음 코딩 스텝 설계 확정)

- 현재: Hyprland 정기 커밋 경로(`Monitor.cpp` `CMonitorState::commit`)는 `state->addDamage`를 호출하지 않고(스캔아웃 경로만 호출, `Monitor.cpp:2194`) Aquamarine이 커밋마다 풀프레임 damage를 찍는다.
- Aquamarine에는 플러밍이 이미 있다: `COutputState::addDamage`(`Output.hpp:121`), region 누적·소비(`Output.cpp:150,158`).
- 정확도 제약: SHM 스왑체인은 버퍼를 로테이션하므로 "Weston이 마지막으로 본 이 버퍼 이후의 누적 damage"(버퍼별 accumulator, `CWaylandBuffer` 단위)가 필요하다. 프레임 단위 damage를 그대로 찍으면 artifact. → 버퍼별 accumulator + `CMonitorState::commit`의 m_damage 연결 + `commit()`의 `sendDamageBuffer` 실영역 교체 3점 세트로 설계 확정. 기기 시각 수용(artifact 검증)이 선행 조건이므로 이번 생성에서 제외했다.
- 이번 freeze로 비디오 모드의 풀프레임 재합성은 소멸하므로, 이 레버의 범위는 1홉 미사용 창 모드로 명확해진다.

## Weston occlusion 패치 포인트 (확정 — weston 14.0.2 원본 대조)

`libweston/backend-x11/x11.c`:
- 출력 창 이벤트 마스크(967–985행): `EXPOSURE | STRUCTURE_NOTIFY`(+입력 마스크) — **`XCB_EVENT_MASK_VISIBILITY_NOTIFY` 없음**.
- 이벤트 스위치(`x11_backend_handle_event`, 1601행대): KEY/BUTTON/MOTION/EXPOSE/ENTER/LEAVE/CLIENT_MESSAGE/CONFIGURE_NOTIFY/FOCUS — **`XCB_VISIBILITY_NOTIFY` 사례 전무**(14.0.2 전체에서 VisibilityNotify 문자열 0건).
- 설계 스케치: 마스크에 VISIBILITY_NOTIFY 추가 → 스위치에 사례 추가(`x11_backend_find_output`으로 출력 매칭, `XCB_VISIBILITY_FULLY_OBSCURED`에서 출력 렌더 억제 플래그, 다시 보이면 재개) → 프레임 타이머/paint 경로에서 플래그 게이트. libweston 내부 repaint 스케줄링과의 상호작용 검증이 필요해 **weston payload 재빌드**(현재 lfdevs/anland-termux deb 핀, `omarchy_host_install.py` 14.0.2)와 기기 반복이 따르는 작업이다.
- 적용 범위가 달라졌다: freeze로 비디오 모드는 Weston 정지가 불필요. 이 패치의 목표는 **데스크톱 모드에서 Android 화면에 가려진 경우**(가려진 상태 present ~90건/5초 실측 — termux-x11은 drop, Weston은 계속 그림)다.

## 다음 코딩 스텝

1. ARM VM에서 `aquamarine-video-freeze` 포함 그래픽 생성 빌드 → 기기 배포 → 재생 중 Weston/x11 CPU 재측정(38.2%→0 검증)과 freeze→thaw 전환 체감 확인.
2. Weston 14.0.2 payload 재빌드 파이프라인에서 occlusion 패치(위 포인트) 시도 — 데스크톱 모드 가림 오버헤드 제거.
3. damage 전파 3점 세트(버퍼별 accumulator) — 창 모드 절감, 시각 수용 게이트.
