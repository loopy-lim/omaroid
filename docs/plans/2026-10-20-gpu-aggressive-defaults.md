# 그래픽 가속 적극 기본화 — 2026-10-20

요청: "그래픽 가속을 적극적으로 쓰게 해줄 수 있어??" (`/sdd`)
범위 확정(사용자 선택): **① 네이티브 브라우저 기본화 ② GPU 경로 기본화 + 핀 체인 정비 ③ 심층 GPU 연구 착수**. 게스트 브라우저 단기 완화(zero-copy 등)는 제외.

## 목표와 범위

- 사용자 결과: 일상 브라우저가 검증된 GPU 직결 1홉 경로(호스트 네이티브 Chromium)로 열리고, 레포↔기기 핀 체인이 회복되어 검증된 GPU 경로(mailbox 등)가 정상 절차로 기기에 적용되며, 다음 GPU 병목(termux-x11 Thread-1) 연구가 착수된다.
- 제외: 게스트 Chromium zero-copy 등 단기 완화, DRM 노드 대체/Chromium 패치의 구현(연구 착수만), AHB opt-in 구조 변경(설치 선택 사항 유지 — 리서치 문서 비목표 계승).
- 현재 구조(근거):
  - GPU 이미 활성: AHB present offload 435/435, fence hand-off ok=3.37M/fallback=0, mailbox 게스트 env (docs/research/2026-10-20-youtube-tearing-investigation.md)
  - 미커밋 diff: boot peer-stamp 힐(omarchy_boot.py, omarchy_runtime.py, tests), proot guard remount 재작성(omarchy_proot.py), mailbox env(omarchy_commands.py), 핀 갱신(omarchy_install.py, omarchy_terminal.py — **omarchy_commands.py 핀 누락**, 실측 `65d17824…` ≠ 핀 `9198f421…`)
  - 기기: 터미널 91f4b623(10/12 설치본), `omarchy_commands.py` 어제 손배포(`.bak-20261020`) → 다음 터미널 시작이 `terminal-runtime-sha`로 거절 예정(docs/termux-omarchy-current.md 실패 코드 표). 업데이터(`omarchy_runtime_update.py`)는 알려진 세대만 수용 → 손배포 상태에서는 `runtime-update-original-mismatch`
  - 네이티브 브라우저: `omarchy_android.py` NativeBrowser(호스트 chromium, kgsl+mailbox+futex, 프로필 `~/.config/loopy-native-chromium`, prefer-h264 확장 SHA 고정), 게스트 진입점 `loopy-native-browser`(→ `omarchy-proot-settings --browser`) + `loopy-native-browser.desktop`("Chromium (GPU accelerated)") — **기기에는 있으나 레포 설치기 없음(수동 설치)**, 기본 브라우저는 게스트 Chromium
  - 설치기 선례: `omarchy_vscode_install.py` 패턴(SUPPORT SHA 고정, proot guard, 저널, 백업)
- 기준 상태: working tree(HEAD 20e1ead + 미커밋 7파일). 도구: python3, adb(기기 Y900-REDACTED 연결), unittest. 평가자: 위임 가능(Agent code-reviewer), 없으면 self-review 명시.
- 미해결(태스크에서 확정): 기기 명령 채널(RUN_COMMAND intent vs sshd — `tools/test_termux_vm.py`가 allow-external-apps=true 설정 선례), 기기 install.json 실제 세대, 게스트 dock/키바인드의 브라우저 exec 대상.

## 수락 기준

| ID | 관찰할 결과와 적용 조건 | 담당 태스크 | 검증 ID |
|---|---|---|---|
| AC-1 | working tree의 터미널·설치 핀(SOURCE_SHA/PREVIOUS_SOURCE_SHA/RUNTIME_SHA 전수)이 실제 파일 SHA와 일치하고 관련 스위트 PASS | T-B1, T-B3 | V-1 |
| AC-2 | 기기가 정상 절차(손배포 복원 → 터미널 갱신 → 런타임 갱신)로 새 세대 전환: 터미널 시작 거절 0, install.json=새 맵, 게스트 env에 `MESA_VK_WSI_PRESENT_MODE=mailbox` | T-B5, T-B6 | V-4, V-5 |
| AC-3 | 갱신 후 세션 GPU 불변식 유지: AHB present offload N/N, fence handoff fallback=0 | T-B6 | V-6 |
| AC-4 | 게스트에서 URL 열기가 네이티브 브라우저로 라우팅: host chromium(`--class=LoopyNativeBrowser`) 기동 확인 | T-A1, T-A2 | V-7 |
| AC-5 | 네이티브 브라우저에서 한글 입력 1회 + 클립보드 왕복 1회 통과. 실패 시 기각 기록 + mimeapps 롤백 (리서치 수락 관례 준수) | T-A2 | V-8 |
| AC-6 | termux-x11 Thread-1 연구 착수 문서: 실측 비용 분해 + 다음 실험 1건의 수락/기각 기준 결정 | T-C1 | V-9 |
| AC-7 | 모든 기기 변경에 롤백 수단 존재(백업/저널), system Mesa·Termux:X11 APK 비파괴 | T-B5, T-A2 | V-4, V-7 |
| AC-8 | 재진입 지연의 구간 귀속이 가능하다: `loopy-omarchy start` 성공 출력에 `phases`(activityStartMs/ensureMs/totalMs)가 있고 마지막 줄은 런타임 status JSON으로 유지된다 (측정 도구 호환) | T-R1 | V-10 |

## 설계

- **Part B (핀 체인·세대)**: `omarchy_runtime_update.py`에 6번째 저널 세대 추가(선례: 5개 세대). 저널 `runtime-update-heal.json`, 선행 세대 = 기기 세대(`DEVICE_RUNTIME_SHA`, 91f4b623 터미널 픽스처 맵 — T-B2 정정 참조), 변경 집합 = HEAL_SCOPE 7파일. 기존 세대 규칙은 수용집합 확장과 RESOURCES 목표 상수 교정(진짜 10/09 배포본 맵)이 있었으며, 그 근거는 T-B0 추정과 리소스 배포본 대조다. `omarchy_terminal_install.py`의 SOURCE_SHA는 터미널 편집 **후** 재계산, PREVIOUS_SOURCE_SHA는 기기 감사 결과(예상 91f4b623)로 확정. 터미널/설치의 RUNTIME_SHA 두 맵은 동일 값 유지.
- **Part A (브라우저 기본화)**: `omarchy_vscode_install.py` 패턴의 신규 게스트 컴포넌트 설치기. 대상: 게스트 `home/omarchy/.config/mimeapps.list`의 `x-scheme-handler/http(s)` → `loopy-native-browser.desktop`. 진입점 존재+SHA 일치를 선행 요구(기기 관측 SHA를 SUPPORT에 고정). 저널+백업으로 롤백. dock/키바인드가 chromium을 직접 exec하면 기기 실측 후 같은 설치기에 바인딩 변경을 확장. IME 실패 시 mimeapps 백업 복원이 기각 경로.
- **Part C (연구 착수)**: 리서치 문서 1건(레포 관례: [계약]/[실측] 태그). 실측: 세션 tid별 /proc 샘플링으로 Thread-1 비용 분해(AHB present 관리 vs X11 wire 업로드 vs 대기). 후보 비교(DRM 노드 대체 / Chromium dmabuf 폴백 / termux-x11 계측·최적화 / Xwayland DRI3 error 11) 중 다음 실험 1건을 수락/기각 기준과 함께 결정. 레포는 Termux:X11 APK 자체 빌드 선례(experiments/termux-x11-ahb-wsi)가 있어 계측기 삽입이 현실 경로.
- 실패/복구 경계: 세션 실행 중이면 중지 전 사용자에게 알림. 업데이터·설치기는 stopped 상태 요구. 손배포 복원은 `.bak-20261020` 대조 후 원본 SHA 확인. 롤백: 각 저널의 백업 디렉터리.

## 태스크

| ID | 목적·AC | 수정할 파일/경계 | 선행 | 검증 ID | 상태 |
|---|---|---|---|---|---|
| T-B0 | 기기 감사: install.json 세대·터미널 SHA·명령 채널 확보(읽기 전용) | 기기(읽기), 증거는 build/diagnostics/ | 없음 | V-2 | BLOCKED(채널) |
| T-B1 | repo 핀 자기정합 (AC-1) | termux/omarchy_terminal.py, omarchy_install.py, omarchy_terminal_install.py | T-B0(PREVIOUS_SOURCE_SHA 확정) | V-1 | done |
| T-B2 | 런타임 업데이터 6세대 (AC-1) | termux/omarchy_runtime_update.py, tests/test_termux_omarchy_runtime_update.py | T-B1 | V-3 | done |
| T-B3 | 관련 스위트 전수 (AC-1) | 없음(실행) | T-B2 | V-1 | done |
| T-B4 | termux-x11 Thread-1 실측 (AC-6 입력) | 없음(기기 관측), build/diagnostics/에 기록 | T-B0 | V-9 | BLOCKED(채널) |
| T-B5 | 기기 배포: bak 복원→터미널→런타임→시작 (AC-2, AC-7) | 기기(정상 절차만) | T-B3 | V-4 | BLOCKED(채널) |
| T-B6 | 기기 검증: 세션·env·GPU 불변식 (AC-2, AC-3) | 없음(관측) | T-B5 | V-5, V-6 | BLOCKED(채널) |
| T-A1 | 브라우저 기본 설치기 구현 (AC-4) | termux/omarchy_browser_default_install.py(신규)+SUPPORT, tests 추가 | T-B0(SHA 고정값) | V-1(스위트에 포함) | done |
| T-A2 | 기기 배포+실측: 라우팅·한글·클립보드 (AC-4, AC-5, AC-7) | 기기 게스트 mimeapps.list | T-A1, T-B6 | V-7, V-8 | BLOCKED(채널) |
| T-C1 | Thread-1 연구 문서 작성 (AC-6) | docs/research/2026-10-20-termux-x11-thread1.md | T-B4 | V-9 | done(실측 입력은 BLOCKED) |
| T-R1 | 런처 구간 타임스탬프 — 반응성 1번 측정의 귀속 기반 (AC-8) | termux/omarchy.py, tests/test_omarchy_launcher.py | 없음 | V-10 | done |
| T-R2 | 재진입 벽시계+구간 측정 (반응성 1번) | 없음(기기), build/diagnostics/ 수신증 | T-B0, T-R1 | V-11 | BLOCKED(채널) |
| T-R3 | ensure 생략 조건 구현 (반응성 2번) — 문서 게이트: T-R2에서 ensure가 수백 ms 수준이면 하지 않음 | termux/omarchy.py, omarchy_input.py(설계 시 확정) | T-R2 | 미정 | pending(게이트 대기) |

순서: T-B0 → (T-B1 → T-B2 → T-B3) ∥ (T-B4) → T-B5 → T-B6 → T-A1(사실상 T-B0 후 가능) → T-A2 → T-C1. 기기 파일 작업은 모두 순차(단일 기기).

## 진행 기록 (2026-10-20)

- T-B0 부분 결과: 기기 TB522FU ADB 정상. Termux sshd 미기동(8022 즉시 close), 이전 세션 포워드(9222–9228, 18022) 전부 스테일, RUN_COMMAND 인텐트는 `com.termux.permission.RUN_COMMAND` 권한 부재로 거절 — 권한 부여 시도는 분류기 차단(올바른 판정). **기기 파일 작업 채널 = 사용자 결정 필요**(sshd 기동+키 등록 또는 기기 터미널 직접 실행).
- 기기 현재 상태 추정(미검증): 10/12 설치본(터미널 91f4b623 = `PREVIOUS_SOURCE_SHA`와 일치), `omarchy_commands.py` 손배포로 다음 터미널 시작이 `terminal-runtime-sha` 거절 예상. 복구 절차는 T-B5.
- 핀 정합 완료: commands `65d17824…`, terminal `be90f4b1…`(install SOURCE_SHA), 나머지 기존 diff 핀 유지. `git show HEAD` 기준 RESOURCES 세대 맵을 `RESOURCES_RUNTIME_SHA`로 동결.
- 6세대(heal): 선행자=RESOURCES 세대, 변경 집합={proot, runtime, boot, commands} 스코프 강제, 저널 `runtime-update-heal.json`, fresh-RESOURCES(저널 없음) 경로 허용, 기존 5세대 규칙의 target 참조를 상수로 이동. 46/46 PASS.
- 브라우저 기본 설치기: `omarchy_browser_default_install.py` + 테스트 5건 PASS. 진입점 SHA 고정(레포 복사본 기준), 백업+저널+`--restore`, RESTORED 재적용 허용, 드리프트 상단 거절.
- 전체 관련 스위트: 142 실행 / 122 PASS / 20 오류 — 20개 모두 `build/` 수신증 부재 환경 오류(알려진 체크아웃 한계), 회귀 0.
- **세대 정정(T-B2 후속):** 초기 6세대 선행자를 HEAD 맵으로 동결했으나, 기기 터미널(91f4b623 픽스처)의 `context()` 계약상 기기 `install.json`은 픽스처 맵(commands `12ea29e0…`, runtime `976fa75c…`, audio `3cebf98a…`, input `baa10239…`)임이 증명. 이에 따라 ① heal 선행자를 `DEVICE_RUNTIME_SHA`(픽스처 맵)로, ② `RESOURCES_RUNTIME_SHA`를 진짜 10/09 resources 배포본 target 맵으로 정정, ③ heal 변경 집합은 7파일(omarchy.py·audio·boot·commands·input·proot·runtime), ④ 변경 후보를 전체 맵 diff로 확장. 상수를 원본(픽스처·세대 스코프)에 고정하는 무결성 테스트 추가 — 이 테스트가 상수 전재 오류 1건을 실제로 잡아냄. 최종 100/100 PASS.
- **G3 코드 리뷰(위임 평가, 독립): PASS.** F-1(P2, mimeapps 끝개행 부식) 포함 10건 — 수리: F-1(render 정규화+엣지 테스트), F-3(테스트명), F-4(실맵 스코프 단언 — 실행 즉시 proot/omarchy.py 핀 갱신 반영 확인), F-5(setup08 경로 주석), F-7(proot 임시 파일 uuid+정리), F-8/F-9(런북·설계 문서 정정). F-2(증거 무결성)에 따라 수리 후 최종 상태를 해시로 남긴다: terminal `bb874bc4…`, proot `afc958c7…`, omarchy.py `b55fc724…`. F-6/F-10은 인지(미존재 상태).
- **반응성 트랙(사용자 확장 요청):** R1(런처 phases 출력) 구현 완료 — 재진입 측정 도구와 호환(마지막 JSON 줄 유지). R2(기기 측정)는 채널 BLOCKED. R3(ensure 생략)는 리서치 문서의 증거 게이트("ensure가 수백 ms 수준이면 최적화하지 않음")에 따라 R2 이후로 남긴다 — 안전 장치(입력 소유 재증명) 생략이므로 측정 전 구현하지 않는 것이 문서 자체의 설계다. 세션 내 반응성(mailbox·Thread-1·네이티브 브라우저)은 Part A/C와 동일 축.

## 부록: T-B5 배포 런북 (채널 확보 후 실행)

전제: Mac↔Termux SSH 채널(태블릿 Termux에서 `sshd` + Mac `~/.ssh/id_ed25519.pub`를 기기 `~/.ssh/authorized_keys`에 추가, `adb forward tcp:18022 tcp:8022`). 아래 순서를 어김 없이 지킨다. 각 단계의 출력 JSON을 `build/diagnostics/gpu-defaults-deploy-<날짜>/`에 수신증으로 남긴다.

1. **감사(읽기 전용):** 기기 `~/.local/share/loopy-omarchy/install.json`의 `runtime_files`가 `DEVICE_RUNTIME_SHA`(픽스처 맵)와 같은지, `omarchy_commands.py` 실측 SHA가 `65d17824…`(손배포분)인지 확인. 다르면 중단하고 기록.
2. **세션 중단 확인:** `loopy-omarchy stop` → `runtime-state.json`이 `stopped`+`terminationConfirmed`인지. 실행 중이면 업데이터가 스스로 거절한다(정상).
3. **commands 복원:** `.bak-20261020`을 `omarchy_commands.py`로 복원, SHA가 `DEVICE_RUNTIME_SHA['omarchy_commands.py']`(`12ea29e0…`)와 일치 확인.
4. **소스 스테이징:** 레포 `termux/omarchy_runtime_update.py`가 요구하는 11개 런타임 소스의 **작업트리 현재 바이트**를 기기 임시 디렉터리에 복사(scp). `RuntimeSources`가 SHA를 강제하므로 레포 상태 그대로여야 한다.
5. **런타임 업데이트:** `python3 omarchy_runtime_update.py --sources <스테이지>` → 출력 `phase: INSTALLED`, `applied` = HEAL_SCOPE 7파일.
6. **터미널 명령 갱신:** `python3 omarchy_terminal_install.py` → `status: updated`(91f4b623 → 최신 마이그레이션), 백업 디렉터리 수신.
7. **브라우저 기본화(정지 상태에서):** 진입점 2파일 SHA가 `omarchy_browser_default_install.py` SUPPORT와 일치하는지 확인 → `python3 omarchy_browser_default_install.py` → `phase: INSTALLED`. 세션이 멈춰 있어야 게스트 xdg 도구의 동시 쓰기 창(TOCTOU)을 피한다(F-8).
8. **시작:** `loopy-omarchy start` → `doctor` → V-5/V-6 검증(mailbox env, AHB offload N/N, fence fallback 0). 시작 출력의 첫 줄 `phases` JSON이 재진입 구조 기록으로 수신증에 남는다.
9. **URL 라우팅·입력 검증:** URL 오픈 → 네이티브 브라우저 기동(V-7) → 한글 입력·클립보드(V-8). IME 실패 시 `--restore`로 기각 기록.
10. **재진입 측정(반응성 1번):** `python3 tools/measure_termux_reentry.py --runs 10 --output build/diagnostics/y900-reentry.json` — 이제 `phases` 줄로 am/ensure 잔여 구간 귀속 가능.
11. **스레드-1 실측(T-B4):** `/proc/<termux-x11 pid>/task/*/stat` 샘플링 → `docs/research/2026-10-20-termux-x11-thread1.md` §4 공백 채우기.

롤백: 5단계 실패 시 저널 백업 디렉터리로 원본 복원, 7단계 체감 문제 시 `--restore`. system Mesa·Termux:X11 APK는 전 과정에서 비파괴.

## 검증 계획과 결과

| ID | 방법·정의 근거 | cwd·환경 | 기대 결과 | 실제 결과·증거 | 판정 |
|---|---|---|---|---|---|
| V-1 | `python3 -m unittest tests.test_termux_omarchy_runtime_update tests.test_termux_omarchy_terminal tests.test_omarchy_boot tests.test_termux_omarchy_install -v` (stderr 파일 리다이렉트 — 메모 관례) + `shasum` 대조 스크립트 | repo 루트 | 전부 OK, 핀=실측 SHA | 실행: 런타임업데이터 46 OK / 터미널·부트·설치 48 OK / 브라우저기본 5 OK / 광역 122 PASS(20 환경 오류는 build/ 부재). 핀 대조: commands `65d17824…`, terminal `be90f4b1…` 일치 | PASS |
| V-2 | 기기 install.json·파일 SHA 읽기(채널 확정 후), 출력 저장 | 기기 Y900-REDACTED | 세대·SHA 사실 확정 | 미실행 — sshd 미기동, RUN_COMMAND 권한 없음, 포워드 스테일 | BLOCKED |
| V-3 | 신규 세대 분기 단위 테스트(업데이터 스위트 내) | repo 루트 | 6세대 경로 PASS, 기존 세대 회귀 없음 | 실행: heal 4건 포함 46/46 OK | PASS |
| V-4 | 기기: terminal install 출력 JSON + runtime update 출력 JSON + 세션 시작 수신증 | 기기 | status INSTALLED, 터미널 시작 성공 | 미실행 | BLOCKED |
| V-5 | 기기: 게스트 env에 `MESA_VK_WSI_PRESENT_MODE=mailbox` 관측(hl.exec_cmd 또는 /proc/<pid>/environ) | 기기 | 값 존재 | 미실행 | BLOCKED |
| V-6 | 기기: LorieNative present offload N/N + fence handoff fallback=0 (native-browser.log/session 로그) | 기기 | N/N, fallback 0 | 미실행 | BLOCKED |
| V-7 | 기기: 게스트에서 URL 오픈 → `pgrep -f LoopyNativeBrowser`/프로세스 트리 확인 | 기기 | 네이티브 브라우저 기동 | 미실행 | BLOCKED |
| V-8 | 기기: 한글 입력 1회(wtype/키 이벤트) + 클립보드 왕복 1회 결과 관찰 | 기기 | 입력·클립보드 정상 | 미실행 | BLOCKED |
| V-9 | /proc/<pid>/task/<tid>/stat 샘플링 결과 + 문서 내 실측 표 | repo 루트 | Thread-1 비용 분해 수치 존재 | 문서 작성 완료(docs/research/2026-10-20-termux-x11-thread1.md), 수치는 채널 확보 후 | PARTIAL |
| V-10 | 런처 테스트가 phases 줄과 최종 줄 상태를 고정 | repo 루트 | 첫 줄 phases JSON, 끝 줄 runtime status | 실행: test_omarchy_launcher 5/5 OK (109/109 포함) | PASS |
| V-11 | `tools/measure_termux_reentry.py --runs 10` 수신증에 구간 귀속 수치 | 기기 Termux | MEASURED_REENTRY + 구간 ms | 미실행 | BLOCKED |

## 배포 결과 (2026-10-21 실시, 증거는 build/diagnostics/gpu-defaults-deploy-20261020/)

채널: 화면 키 입력으로 기기 Termux의 `sshd` 기동+Mac 공개키 등록(권한 변경 없음) → SSH로 런북 실행. 도중 재부팅이 필요했고(감시자 소실 — 설계상 지정 복구 경로), 재부팅 뒤 죽은 세션의 단말 디렉터리 잔존물(일반파일·미기록 디렉터리·소켓)이 회복 프리플라이트를 막아 수납증을 남기며 정리했다. 추가로 실측이 뒤집은 사실 세 가지: ① 기기는 이미 5세대 체인을 모두 통과한 cccb8ac0 세대였고 저널 기록이 내 상수와 정확히 일치했다, ② `/data` st_dev가 부팅마다 드리프트한다(65084↔65096, inode 불변 — 저널 신원 대조를 inode+uid 소유 판정으로 완화), ③ 어제 세션이 터미널 명령을 저널 없이 교체해 터미널 설치기가 바이트 기준 연쇄 마이그레이션을 지원하도록 확장했다.

| 단계 | 결과 |
|---|---|
| 런타임 heal | INSTALLED, applied = HEAL_SCOPE 6파일 (omarchy.py·audio·commands·input·proot·runtime) |
| 터미널 갱신 | updated (cccb8ac0 → bb874bc4), 백업 디렉터리 수신 |
| 브라우저 기본화 | INSTALLED, mimeapps 3키 → loopy-native-browser.desktop |
| 시작 | ready @ 3840×2560/120Hz KGSL/Turnip, `phases` 첫 줄 출력 (265/136/401ms) |
| GPU 불변식 | LorieNative 117.8 FPS, **527/527 present GPU offload** |
| 재진입 | 5회 전부 ready, **0.40–0.49초**, ensure 136ms — 문서 게이트("수백 ms면 최적화하지 않음")에 따라 R3 미구현 확정 |
| Thread-1 | 10초 창 6.41초 CPU 중 **99.4% 커널 시간**(sys 6.37/user 0.04) — 최적화 지점은 유저스페이스가 아닌 dma-buf/fence/binder 커널 경로 |

잔여: V-7(URL 클릭 경유 라우팅)·V-8(한글 입력·클립보드 체감)은 사용자 확인 항목. 기기 파일 세부 이력은 저널·백업 디렉터리에 보존.

## 평가와 인계

- G3 코드 리뷰: 위임 평가(Agent code-reviewer, 독립). 1차 PASS(F-1 P2 포함 10건) → 수리 후 **델타 재검증 PASS 확정** — 리뷰어가 최종 바이트에서 핀 체인 전수·109 테스트·F-1 수리·R1 phases 경계를 직접 실측. 잔여 F-6/F-10은 미존재 상태로 수용 기록.
- G5 완료 판정: **레포 산출물 PASS / 전체 완료까지 BLOCKED** — 차단 사유는 기기 명령 채널 부재(sshd 미기동, RUN_COMMAND 권한 없음)뿐이다. AC-1·AC-8 PASS, AC-6 문서 완료(분해 수치는 기기 후), AC-2·3·4(기기 검증)·5·7(기기 실행) BLOCKED.
- 다음 행동: 사용자가 채널 선택 — (a) 태블릿 Termux에서 `sshd` 기동 + Mac 공개키를 기기 `~/.ssh/authorized_keys`에 추가 후 `adb forward tcp:18022 tcp:8022`, 또는 (b) 기기 터미널에서 부록 런북을 직접 실행. 채널 개방 즉시 런북(부록) 1–11단계로 V-4~V-11 증거를 수집한다.
- 재개에 필요한 정보: 본 문서의 진행 기록·런북, 리뷰 수령 기록, 핀 체인(terminal `bb874bc4…`, PREVIOUS `91f4b623…` 불변), `docs/research/2026-10-20-termux-x11-thread1.md` §4 공백 목록.
