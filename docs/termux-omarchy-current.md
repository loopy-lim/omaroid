# Y900 Termux Omarchy 사용 안내

**2026-10-13 로컬 후속 수정:** 주사율 일관성·그래픽 환경 분리·오디오 유휴 절전과 배터리 비교 도구를 준비했다. 기기 미연결로 아래10월12일 설치본에는 아직 반영하지 않았다. [수정 범위와 재연결 검증](validation/2026-10-12-scroll-responsiveness.md#2026-10-13-연결-전-후속-수정--아직-기기-미적용).

**2026-10-12 최신 실제 스크롤 검증:** 3840×2560/120Hz/2.5배 HiDPI에서 휠 단위를 보정하고 native Chromium에 MAILBOX를 적용했다. YouTube1080p60이 실제 보이는 유효5구간·1,280회 휠 입력에서 앱 rAF 간격 p95는 Notion16.7ms, Code8.4ms였다. 영상 손실은105/8,298(1.27%)이며 드문41.7–83.4ms 간격은 남았다. 마지막 구간은 영상이 끝나 제외했다. 저장 시간을 스크롤 지연으로 취급하지 않는다. [실제 스크롤 측정·수정·한계](validation/2026-10-12-scroll-responsiveness.md)를 우선한다.

**2026-10-12 앞선 저장·영상 검증:** native/guest libxshmfence 공유 ABI를 맞춘 뒤, 4K HiDPI에서 YouTube1080p60 약3분 + Web Code 실제20회 저장 + 미리보기 동시 시험이 **10,965frame/87drop(0.7934%)**로 통과했다. Notion은 로그인된 idle 상태였고 영상 디코딩은 software다. [최신 검증·이전 잘못된 PASS의 정정·남은 패키징 범위](validation/2026-10-12-native-fence-desktop.md)를 우선한다. 아래 기존 guest Chromium/Electron 수치와 당시 미달 판정은 이전 단계의 이력이다. 무지연·무손실 주장은 하지 않는다.

후속 production stop/start와 browser stale-lock 복구·폰트 확인은 최신 검증 문서에 별도 기록했다. [현재 소스·receipt의 scoped manifest](validation/2026-10-12-native-fence-reproducibility.json)는 재현 증거 목록이며 범용 installer 완료를 뜻하지 않는다.

**2026-10-12 업데이트:** 연결 감시 참조 누수 수정 APK `37f6474d…`, 종료된 입양 프로세스 회수, 유튜브 H.264 선택 확장을 실제 Y900에 적용했다. 개인 설정과 기존 확장을 보존했다. 새 설치본의 실제 수치와 남은 원격 인증·입력·장시간 검증은 [성능 개선 기록](validation/2026-10-12-termux-performance.md)을 참고한다. 아래 10월 10일의 APK·단축키 수락은 이전 검증 이력이며 새 APK의 모든 물리 입력 수락으로 합치지 않는다.

**GPU 출력 추가 개선:** native Weston→Termux:X11 화면 복사를 AHardwareBuffer/GPU 경로로 전환했다. YouTube1080p60+기존 Code 편집15회+미리보기+Notion 열린 상태의 약3분 시험은 손실0.69%, 로컬 영상 동시 시험은0.20%였다. 앱 시작 순간과 원격 연결·실제 Notion 편집·장시간 무손실을 보장하는 수치는 아니다. 세부 증거는 위 성능 기록에 있다.

**로컬 개발 확인:** 태블릿에 Bun 1.4.3과 `~/Projects/tablet-dev-lab`을 설치했다. `cd ~/Projects/tablet-dev-lab && bun run dev`로 실행하고 `http://127.0.0.1:4173`에서 확인한다. VS Code의 실제 입력·저장 5회와 브라우저 반영, 로컬 영상 동시 재생을 확인했다. 자세한 범위와 수치는 위 성능 개선 기록을 참고한다.

2026-10-10 기준, Lenovo Y900 `Y900-REDACTED`에서 실제 설치·확인한 내용이다. Android의 Termux:X11 안에서 **native Weston → Arch ARM64 Hyprland → 원본 Omarchy shell**을 실행한다. 창 관리자는 Wayland이며 Chromium은 Xwayland, 현재 VS Code는 native Wayland를 사용한다. Android 위에서 실행하므로 root·systemd·직접 장치 제어가 필요한 기능은 Android 연결 기능이나 원격 서버로 연결한다.

## 다음부터 열기

1. Android에서 **Termux 앱**을 연다.
2. 기본 Termux 터미널에서 아래 명령을 실행한다.

```sh
omaroid
```

이미 Linux가 켜져 있으면 기존 세션으로 복귀하며, 종료된 상태면 새 세션을 시작하는 명령이다. Linux 내부 Foot 터미널이나 별도로 들어간 PRoot 셸 대신 기본 Termux에서 실행한다. Android로 잠시 나왔을 때는 Termux:X11 앱으로 돌아가거나 같은 명령을 실행한다.

| 목적 | 기본 Termux에서 실행 |
| --- | --- |
| 열기·복귀 | `omaroid` 또는 `omaroid start` |
| 상태 확인 | `omaroid status` |
| 진단 | `omaroid doctor` |
| 완전히 종료 | 작업을 저장한 뒤 `omaroid stop` |

[최신 시작 명령 확인](../build/diagnostics/termux-omarchy-terminal-foreground-start-device-20261009-01/receipt.json)에서 Termux를 앞에 띄운 뒤 기본 명령을 실행해 exit 0·같은 세션 ready·기존 Chromium/Code 창·키보드 설정 보존을 확인했다. 이 확인은 실행 중인 세션으로 복귀하는 흐름이며 태블릿 재부팅 후 새 시작의 추가 수락과 구분한다.

백그라운드에서 Android 화면을 열려던 이전 시험에는 `Activity not started, unknown error code 102`가 있었다. 오류를 무시하도록 바꾸지 않았다. Termux 앱을 직접 연 상태에서 명령을 실행하는 경로를 사용한다. 반복되면 터미널의 정확한 오류와 `omaroid status` 결과로 확인한다.

### 시작 실패 코드와 복구 (2026-10-19 정리)

`omaroid`가 Termux 터미널에 `{"schema":1,"status":"failed","reason":"..."}` 한 줄로 끝날 때, reason 코드는 고정된 공개 코드이고 각 코드의 경계는 소스와 테스트로 고정돼 있다. `omaroid status`와 `doctor`는 2026-10-19부터 세션 상태에서 도출한 `recovery` 필드를 함께 응답한다. `recover`면 `omaroid recover`로 같은 감독 프로세스에 정리를 다시 요청한다. `inspect-cleanup`이면 `operationEvidence`와 `cleanupEvidence`를 확인하고 상태 파일을 보존한다. 실패 응답은 `status`·`doctor`에서도 종료 코드 1을 반환한다. 두 조회는 동시에 할 수 있지만 시작·종료·업데이트와 경합하면 `control-busy`가 나올 수 있다.

| reason | 의미 | 복구 |
| --- | --- | --- |
| `previous-cleanup-unconfirmed` / `supervisor-lost-cleanup-unconfirmed` | 같은 부팅 안에서 감시자 프로세스가 Android에 정리돼 종료 확인이 남지 않은 상태. 태블릿을 며칠 두면 Android가 백그라운드 Termux 프로세스를 정리하므로 다음 시작 때 이 코드가 나온다. omarchy_boot의 설계상 같은 부팅 복구는 거부하며, 다른 커널 부팅만이 이전 프로세스 부재를 증명한다 | **태블릿을 재부팅**한 뒤 Termux를 앞에 두고 `omaroid`. 다른 부팅 증명 위의 복구 경로(장부 대조·미기록 `lr` 격리·소켓·잠금 정리)가 실행된다 |
| `boot-regular-unrecorded` / `boot-regular-changed` 외 잔여 `boot-` 코드 | 재부팅 복구 중 **장부에 있던 파일이 다른 inode로 교체**됐거나 프로세스 증인이 불명확한 상태. 2026-11-18부터 장부에 **없는** quickshell/Chromium 잔여는 삭제하지 않고 `.local/share/omaroid/.boot-quarantine-*`로 옮긴 뒤 정리를 계속한다 | `bootQuarantine`이 status/state에 있으면 격리는 정상. `boot-regular-changed`만 반복되면 상태를 지우지 말고 `omaroid status`와 함께 기록한다 |
| `launcher-activity-unavailable` | Termux:X11 활동 시작이 1회 재시도 후에도 거부됨 | Termux를 앞에 둔 상태에서 재실행. 반복되면 Termux:X11 앱 상태를 확인한다 |
| `input-query-unavailable` / `launcher-input-unavailable` | Termux:X11 설정을 조회하지 못함 | 냉시작 중이면 몇 초 뒤 재실행 |
| `input-owned-profile-changed` / `input-separate-display-preferences` | 관리하던 설정이 달라졌거나 별도 외부 화면 설정이 활성화됨 | 사용자 변경을 덮어쓰지 않는다. Termux:X11 설정과 저장된 프로필을 비교한다 |
| `launcher-input-unconfirmed` | 설정 도우미 응답을 확인하지 못함 | 도우미 버전과 설치 상태 확인 |
| `terminal-` 접두사 | 설치 신원·런타임 해시 불일치. 설치된 파일을 임의로 바꾸면 나온다 | 임의 수정 없이 설치·업데이트 절차를 다시 실행한다 |

2026-10-19 소스 수정: 첫 시작의 냉시작 경합에 대해 활동 시작과 첫 설정 조회에 각 1회 재시도를 추가했다. 상한은 활동 2회(2초 간격), 설정 조회 2회(1.5초 간격)이며 읽기 전용 질의만 재시도한다. 이 수정은 다음 터미널 명령·런타임 업데이트를 기기에 적용한 뒤부터 효과가 있다.

2026-10-20 소스 준비: 같은 부팅 복구가 남긴 빈 프로세스+피어 스탬프 장부를 힐하는 boot/runtime 수정과 remount 뒤 proot-guard 재작성 허용, 게스트 Vulkan present mode mailbox 기본화(`MESA_VK_WSI_PRESENT_MODE`)가 미커밋으로 쌓여 있다. 런타임 업데이터에 6번째 세대(`runtime-update-heal.json`)를 추가해 91f4b623 터미널 세대(픽스처 맵)에서 새 세대로의 정식 마이그레이션 경로를 만들었고, 게스트 기본 브라우저를 네이티브 GPU 직결 경로로 라우팅하는 `omarchy_browser_default_install.py`(저널+백업+`--restore`)를 추가했다. 기기의 `omarchy_commands.py`는 2026-10-20 세션에서 임의 수정돼 다음 터미널 시작이 `terminal-runtime-sha`로 거절될 것으로 보인다(→ **2026-10-21 해소, 아래 단락**). 복구 순서는 commands 복원 → 런타임 업데이트 → 터미널 명령 업데이트 → 시작이며, 기기 명령 채널(sshd 기동+키 등록 또는 기기 터미널 직접 실행)이 확보된 뒤 실행한다.

2026-10-21 해소: 위 `terminal-runtime-sha` 경고는 2026-10-21 배포에서 해소됐다. 런타임 heal이 적용(HEAL_SCOPE 6파일: `omarchy.py`·audio·commands·input·proot·runtime — 모두 INSTALLED)됐고 터미널 명령이 `cccb8ac0` → `bb874bc4`로 갱신됐다. 근거: [GPU aggressive defaults 배포 기록](plans/2026-10-20-gpu-aggressive-defaults.md) §배포 결과(영수증은 기기 `build/diagnostics/gpu-defaults-deploy-20261020/` — [보관 정책](validation/receipt-policy.md) 참조).

## 키보드와 트랙패드

Termux:X11의 키보드 서비스가 예약 키를 Linux로 전달하고, Caps 조합은 현재 Android KeyBridge가 변환한다. Linux로 돌아온 뒤 포인터가 잡히지 않으면 화면의 빈 곳을 손가락으로 한 번 터치한 뒤 움직여 본다.

일반 키는 되는데 Caps 조합만 안 되면 Android KeyBridge 설정을 열어 **ADB 키 전송 연결됨** 상태를 확인하고 Termux:X11로 돌아온다. 설치된 KeyBridge는 설정 화면으로 돌아올 때 연결을 확인하고, 연결이 끊겼으며 연결 시도도 진행 중이 아닐 때 다시 연결을 시도한다. 이미 연결된 상태를 강제로 재설정하는 동작은 아니며, 이번 정상 동작의 원인이 이 재연결이었는지는 확정하지 않았다. [설치 APK의 연결 동작 확인](../build/diagnostics/termux-omarchy-keybridge-reconnect-host-20261010-01/report.md)

| 조합·입력 | 동작 | 확인 범위 |
| --- | --- | --- |
| Alt+Space | Omarchy 메뉴 | 앞선 사용자 확인·현재 개인 binding 유지 |
| Alt+Tab / Alt+Shift+Tab | Linux 창 전환 / 역방향 전환 | 직접 입력 수정 APK(64ed1782…)에서도 사용자 정상 확인 |
| Meta+1…0 | 작업공간 전환 | 현재 Omarchy 설정·앞선 검사 |
| Meta+Shift+1…0 | 현재 창 보내기 | 현재 Omarchy 설정·앞선 검사 |
| Alt+1…0 | tmux 창 전환 | 개인 tmux 설정·실제 PTY 검사 |
| Alt+C / Alt+V | 복사 / 붙여넣기 | 현재 Foot·Hypr 설정 등록; 현재 Termux 경로의 앱 간 clipboard 확인은 별도 |
| Alt+- / Alt++ 또는 Alt+= | Foot 글자 축소 / 확대 | 실제 Foot 검사·현재 개인 설정 유지 |
| Ctrl+0 | Foot 글자 크기 초기화 | 현재 개인 설정 |
| Ctrl+A | tmux prefix | 실제 PTY 검사 |
| Caps+H/J/K/L | 왼쪽 / 아래 / 위 / 오른쪽 | 이전 Caps 호환 APK(01c788af…)에서 사용자 정상 확인·확인 창에 네 방향 입력 도착 |
| Caps+Shift+H/J/K/L | 방향키로 글자 선택 | 기존 KeyBridge 설정에 등록; 현재 물리 전달 미확인 |
| Alt+Caps+H / L | Home / End, 줄 처음·끝 | VS Code에서 네 조합 모두 사용자 정상 확인 |
| Alt+Caps+K / J | Ctrl+Home / Ctrl+End, 문서 처음·끝 | VS Code에서 네 조합 모두 사용자 정상 확인 |
| Meta+Caps+H/J/K/L | 방향에 있는 창으로 포커스 이동 | 잠금 차단 적용 뒤 H/L 창 이동 사용자 정상 확인; J/K는 이번 실제 키 시험에 포함하지 않음 |
| Meta+L | Android 화면 잠금 차단 | 현재 Y900의 설정 0 적용 뒤 물리 Meta+L로 Linux 화면 유지 사용자 확인 |
| Caps+D / Caps+F | 이전 / 다음 기존 작업공간 | 직접 입력 수정 APK(64ed1782…)에서 관찰 도구 없이 반복 전환 정상 사용자 확인 |
| Caps 단독 탭 | 한/영 전환 | 기존 KeyBridge `tap=language` 유지; 현재 물리 전달 미확인 |
| 물리 한/영 키 | 한/영 전환 | 앞선 Chromium 사용자 시험에서 한글·영문 모두 정상 |
| 물리 Esc | Linux에 Esc 전달 | 앞선 사용자 확인·전달 구현 보존 |
| 트랙패드 이동·두 손가락 스크롤·딸깍 클릭 | 포인터 이동 / 스크롤 / 물리 클릭 | 직접 입력 수정 APK(64ed1782…)에서 이동·스크롤 후 이동 정상 사용자 확인; 딸깍 클릭은 이전 APK 수락 |

Caps+D/F는 존재하는 작업공간을 이전·다음으로 순환하는 설정이다. 창이 있는 작업공간이 하나뿐이면 같은 화면에 머물 수 있다. Android KeyBridge의 F13/F14 변환이 키맵에서 다른 이름으로 해석되는 차이를 피하도록 `code:191`/`code:192`에 각각 한 번 등록한다. [후속 설정 적용 확인](../build/diagnostics/termux-omarchy-caps-df-update-device-20261009-02/receipt.json)은 두 코드 등록·설정 오류 없음·Linux와 열린 앱 및 기존 설정 보존을 확인했다. 재시작하지 않고 정상 개인 프로필 설치 API로 적용했고 자동 백업을 남겼다. [개인 binding](../termux/profile/bindings.lua)

[Caps 호환 수정 전 실제 시험](../build/diagnostics/termux-omarchy-caps-check-device-20261009-01/physical-report.json)은 방향키·작업공간 모두 정상 사용이 안 된다는 사용자 응답으로 실패다. 확인 창에는 방향키 3개와 예상 밖 입력이 도착했으므로 입력이 전혀 없었다거나 원본·변환 입력의 중복이 원인이라고 단정하지 않는다. Meta+L 또는 Alt+L로 Android PIN·지문 잠금 화면이 열린다는 보고도 추가됐고 당시 정확한 물리 modifier는 미확인이었다. 당시 잠금 문제는 미해결이었으며 후속 변경은 아래 기록으로 구분한다. 확인용 창 두 개는 정상 종료·제거하고 원래 VS Code 작업공간·focus를 복원했다.

[앞선 Android 잠금 검토](../build/diagnostics/termux-omarchy-android-lock-host-20261010-01/report.md)는 AOSP의 Meta+L 잠금 처리와 Lenovo의 Win+L 안내를 확인했지만 당시에는 검증된 설정을 찾지 못했다. 후속 사용자 응답에서 실제 조합은 Meta+L이라고 확인했다. 이후 [현재 Y900 펌웨어 확인](../build/diagnostics/termux-omarchy-android-lock-device-20261010-01/firmware-snapshot.json)에서 `Settings.System`의 `keyboard_combo_win_l`을 실제로 읽는 OEM 코드를 찾았다. 설정이 없으면 기본값 1로 켜져 있었고, 0이면 Meta+L의 전원 키 주입을 건너뛴다. [설정 적용](../build/diagnostics/termux-omarchy-android-lock-device-20261010-01/apply-receipt.json)에서 현재 Android 사용자 0에 0을 저장·재조회하고 같은 Linux 세션·Termux PID·UID 유지도 확인했다. 앱 재시작·APK 교체·KeyBridge 설정 변경은 없었다. 이 변경은 Linux 포커스에 한정되지 않고 현재 Android 사용자 전체에 적용되며 전원 버튼 잠금은 유지한다. [실제 키 사용자 확인](../build/diagnostics/termux-omarchy-android-lock-device-20261010-01/physical-report.json)에서 **Meta+L로 잠기지 않고 Linux 화면 유지**, **Meta+Caps+H/L 창 이동 정상**을 각각 수락했다. 원래 설정은 없었으므로 [원본 백업](../build/diagnostics/termux-omarchy-android-lock-device-20261010-01/setting-backup.json) 기준 원복은 해당 row 삭제다. 재부팅 후 유지 여부는 아직 시험하지 않았다.

[Home/End 설정 적용](../build/diagnostics/termux-omarchy-navigation-update-device-20261010-02/receipt.json)은 앱 재시작 없이 새 네 binding 등록·설정 오류 없음·기존 앱과 창·focus·설정 보존을 확인했다. KeyBridge가 Alt+Caps 방향키를 Alt+방향키로 전달하므로 물리 Alt+방향키에도 같은 이동이 적용된다. Alt+방향키 작업공간 전환은 추가하지 않았다. 현재 개인 binding SHA-256은 `1741cc7a078a1747f759e71f2ab3a245ab8c5e9ea25cf18ed5a4dfdb9a22e39e`이며 [VS Code 실제 시험](../build/diagnostics/termux-omarchy-navigation-update-device-20261010-02/physical-report.json)에서 네 조합 모두 정상이라는 사용자 확인을 받았다.

기존 native Termux `.zshrc`, Android KeyBridge 설정과 Linux 개인 rc를 보존했다. 모든 앱에서 모든 단축키가 검증된 것으로 확대하지 않는다.

## Linux 안에서 앱 열기

Alt+Space 메뉴에서 앱 이름을 검색한다. 아래 명령은 **Linux 안의 Foot 터미널**에서 사용한다. 앞의 `omaroid` 시작 명령과 실행 위치가 다르다.

| 목적 | Linux 터미널에서 실행 |
| --- | --- |
| Chromium | `gtk-launch chromium` |
| VS Code | `omaroid-vscode` |
| SSH 개발 서버를 VS Code로 열기 | `omaroid-vscode --folder-uri vscode-remote://ssh-remote+example-development/home/loopy` |
| SSH 터미널 접속 | `ssh example-development` |
| Notion 독립 창 | `omaroid-launch-webapp https://www.notion.so` |
| Figma 독립 창 | `omaroid-launch-webapp https://www.figma.com` |
| 원격 연결 | `omarchy-remote ssh 호스트` 또는 `omarchy-remote wayland 호스트 프로그램` |
| Android Wi-Fi 설정 열기 | `omarchy-proot-settings wifi` |

새 setup09 세션은 `/run/omaroid-bin`을 PATH 마지막에 추가한다. 개인 설치 명령이 있으면 우선 사용하고, 없으면 기본 `code`와 Chromium에 연결한다. 로그인 셸이 PATH를 재설정했다면 `/run/omaroid-bin/omaroid-vscode`처럼 절대 경로를 사용한다. 이 기능은 VS Code 본체, Remote SSH 확장, 개인 SSH 별칭이나 인증 정보를 설치하지 않는다. 인자 없는 `omarchy-remote` 선택 메뉴와 아래의 과거 검증은 개인 설치본 기준이다.

기본 웹 앱 명령은 Wayland를 지정한다. 기본 VS Code 명령은 `/etc/profile.d/electron.sh`에 `export ELECTRON_DISABLE_SANDBOX=1`이 명시되고 호출자가 값을 지정하지 않은 경우에만 그 설정을 반영한다. 해당 Y900 번들에서는 Electron과 Chromium 샌드박스가 꺼져 있으므로 신뢰할 수 없는 프로젝트나 사이트를 열지 않는다.

Notion·Figma는 같은 Chromium 프로필을 사용하는 주소창 없는 웹 앱 창이다. 로그인은 태블릿에서 직접 진행한다. SSH 접속은 Android Tailscale 연결과 서버 접근이 준비돼 있어야 하며 비밀번호·인증을 우회하지 않는다. [앱·원격 실행 확인](validation/2026-10-09-termux-webapps-vscode-ssh-device.md), [원격 연결 명령](../termux/omarchy-remote)

## 10월 10일 설치본과 당시 실제 입력 확인

10월 10일 설치본은 [직접 입력 수정 APK](../build/termux-x11-keybridge-direct-input-20261010-01/artifact/Omaroid-TermuxX11-keybridge-direct-input-candidate-20261010-01.apk), SHA-256 `64ed17827121d6118bb001ce1bc85ba030d475a5f32f6f57a695d83abaa7fd71`다. [업데이트 설치](../build/diagnostics/termux-omarchy-direct-input-update-device-20261010-03/install-receipt.json)는 데이터·UID·기존 opt-in marker 보존과 같은 설치 해시를 확인했다. [정상 시작](../build/diagnostics/termux-omarchy-direct-input-update-device-20261010-03/start-receipt.json)은 새 세션 `00000000-0000-4000-8000-000000000000`·bar/background·화면 1920×1280·개인 설정 보존을 확인했다. Caps+D/F의 새 APK 실제 입력 수락은 아래 후속 시험으로 구분한다.

직접 입력 수정 전 설치본은 [Caps 호환 수정 APK](../build/termux-x11-keybridge-handoff-20261009-01/artifact07/Omaroid-TermuxX11-keybridge-handoff-candidate-20261009-01.apk)다. SHA-256 `01c788af1397604aa8a9b8d1f215afcff7693eb5296d85740d686b714ac35049`. [설치 확인](../build/diagnostics/termux-omarchy-keybridge-handoff-install-device-20261009-01/receipt.json)은 데이터 삭제 없이 업데이트·UID 유지·현재 KeyBridge 설정 보존을 확인했다. [새 시작 확인](../build/diagnostics/termux-omarchy-keybridge-handoff-start-device-20261009-02/receipt.json)은 세션 `00000000-0000-4000-8000-000000000000`·원본 바와 배경·개인 설정·화면과 키보드 설정 보존을 확인했다. [새 APK 실제 입력 확인](../build/diagnostics/termux-omarchy-caps-check-device-20261009-02/physical-report.json)에서 Caps 방향키·트랙패드·Alt+Tab은 정상이며 Caps+D/F 전환은 실패했다. 확인 창의 방향키 counts는 왼쪽 7·아래 5·위 4·오른쪽 8, 예상 밖 입력 0이다. 확인 창 두 개는 정상 종료·제거하고 기존 작업공간과 focus를 복원했다. Caps+Shift와 단독 한/영 탭은 이번 수락 범위에 없다.

[이전 Caps 호환 APK 세션의 앱 복구](../build/diagnostics/termux-omarchy-keybridge-handoff-apps-start-device-20261009-01/receipt.json)는 기존 프로필의 Chromium(Xwayland)·Code(native Wayland) 창을 다시 열고 같은 PID·생성 시각과 창을 20.984초 유지했음을 확인했다. 런타임·개인 설정·화면과 입력 설정을 보존했다. 새 공개 프로필이나 GPU 시험을 실행한 결과가 아니다.

[최신 앱 복구](../build/diagnostics/termux-omarchy-direct-input-apps-start-device-20261010-01/receipt.json)는 현재 세션에서 기존 Chromium·Code 프로필을 유지하고 두 창의 PID/birth·표시를 20.048초 확인했다. [수정 후 Android 입력 검사](../build/diagnostics/termux-omarchy-caps-android-pair-device-20261010-04/receipt.json)는 Android 184·183의 DOWN/UP을 보낸 뒤 실제 작업공간과 확인 창 focus가 1→2→1로 전환됨을 확인했다. 이전 설치본의 같은 시험은 실패했다. 이는 합성 입력의 전달 확인이며 물리 Caps 조합 수락·지연 측정과 구분한다. [현재 APK 사용자 시험](../build/diagnostics/termux-omarchy-caps-check-device-20261010-07/physical-report.json)은 Caps+D/F만 동작하지 않는다는 응답으로 실패다. 같은 응답에서 Alt+Tab·트랙패드 이동과 스크롤 후 이동은 정상으로 수락했다. [확인 창 정리](../build/diagnostics/termux-omarchy-caps-check-device-20261010-07/cleanup-receipt.json)는 자체 창의 deadline 종료·파일 제거·기존 Code focus 복원을 확인했다.

[후속 KeyBridge 설정 확인](../build/diagnostics/termux-omarchy-keybridge-current-device-20261010-01/receipt.json)은 설정 편집 화면에서 저장된 TOML을 읽어 Caps+D/F가 F13/F14로 등록돼 있고, 설정 SHA가 기존 opt-in marker와 일치함을 확인했다. 저장·설정 변경·APK 재설치는 없었다. 새 A/B 확인 창을 띄운 뒤 [키 전달 관찰](../build/diagnostics/termux-omarchy-caps-key-metadata-observer-host-20261010-01/receipt.json)에서 물리 Caps/D/F와 변환된 F13/F14의 DOWN/UP이 정상 형식으로 도착했고, [관찰 중 사용자 응답](../build/diagnostics/termux-omarchy-caps-check-device-20261010-08/physical-observer-report.json)은 모두 동작한다는 보고다. 이 관찰은 이벤트 처리를 잠깐 멈추므로 일반 사용 중 수락이나 지연 측정으로 해석하지 않는다. 관찰기·디버그 지점을 제거한 뒤 [일반 상태 반복 확인](../build/diagnostics/termux-omarchy-caps-check-device-20261010-08/physical-report.json)에서 **“관찰 없이도 계속 정상”**이라는 사용자 확인을 받았다. Caps+D/F 작업공간 전환은 현재 APK·세션에서 수락됐지만 최초 실패와 복구 원인·장시간 안정성·지연은 미확정이다. [확인 창 08 정리](../build/diagnostics/termux-omarchy-caps-check-device-20261010-08/cleanup-receipt.json)는 자체 창 종료·파일 제거·원래 작업공간과 Code focus 복원을 확인했다.

2026-10-10 Home/End 추가 전 Caps+D/F 설정의 SHA-256은 `a26499b94237655f75a2185ffe4e04c2a3080332b29d05c08ea7d744109e5b40`다. APK를 다시 설치하지 않고 `bindings.lua`만 변경했다. 호스트 실제 Lua 프로필 검사 4개와 설정 조회 parser 검사 14개는 통과했지만 [사용자 재시험 03](../build/diagnostics/termux-omarchy-caps-check-device-20261009-03/physical-report.json)은 작업공간이 전환되지 않고 창 전환처럼 보인다는 보고로 실패다. 두 확인 창은 자동 종료됐고 후속 정리에서 파일 제거·원래 작업공간과 focus 복구를 확인했다. 키 등록·reload 성공을 실제 전환 성공으로 표시하지 않는다.

[직접 입력 수정 후보](../build/termux-x11-keybridge-direct-input-20261010-01/artifact/receipt.json)는 Android가 접근성 필터를 거치지 않고 보낸 F13/F14도 공통 listener에서 처리하도록 연결했다. 호스트 53개 검사·실제 DEX 연결·기존 그래픽/트랙패드 코드 보존을 확인했고 위 설치 기록으로 기기에 적용했다. 설치 SHA-256은 `64ed17827121d6118bb001ce1bc85ba030d475a5f32f6f57a695d83abaa7fd71`이다. [직접 입력 수정 APK](../build/termux-x11-keybridge-direct-input-20261010-01/artifact/Omaroid-TermuxX11-keybridge-direct-input-candidate-20261010-01.apk)는 사용자의 작업 저장·업데이트 승인 후 적용했다. 설치 전 점검 실패와 정상 종료 재시도 이력은 상세 검증 기록에 보존한다.

[Caps 수정 검사](../build/termux-x11-keybridge-handoff-20261009-01/artifact07/receipt.json)는 호스트 29사례와 실제 APK의 helper 연결·기존 클래스 1,663개 decoded-identical·payload 493개 중 492개 바이트 보존을 확인했다. KeyInterceptor의 호출 하나만 교체하고 helper 클래스 4개를 추가했다. 이전 트랙패드 클래스·native·manifest는 보존했다. 기본 동작은 꺼져 있고, 현재 기기는 검토한 KeyBridge 설정의 SHA를 담은 private marker로 호환 처리를 켰다. 이는 해당 설정의 명시적 적용 기록이며 다른 앱의 설정 변경을 실시간 추적하지 않는다. 이후 KeyBridge의 Caps 매핑을 변경하면 이 호환 설정도 재검토해야 한다. Android 잠금 조합은 변경하지 않았다.

앞서 실제 트랙패드 수락을 받은 APK는 [입력 상태 재발 방어 수정본](../build/termux-x11-trackpad-lifecycle-20261009-01/artifact/Omaroid-TermuxX11-trackpad-lifecycle-candidate-20261009-01.apk)이다.

- APK SHA-256: `dd801ee0ae7132144b14a8af93f9bed834733cd8ea65fb070f3db75d0924dc24`.
- 당시 설치 후 세션: `00000000-0000-4000-8000-000000000000`.
- 한 접촉 MOVE에서 이동 억제를 풀고 최종 UP/CANCEL 뒤 제스처 상태를 정리한다. 기존 클릭·키보드·화면 구현은 유지했다.
- 호스트 16개 그룹·93개 이벤트와 실제 APK 경로 37개·기존 스크롤 18개·줌 10개를 확인했다. 다른 클래스 1,662개와 APK payload 493개 중 492개를 보존했고 `classes.dex`만 변경했다.

[업데이트 설치](../build/diagnostics/termux-omarchy-trackpad-lifecycle-install-device-20261009-01/receipt.json)는 앱 제거·데이터 삭제 없이 같은 APK SHA와 native UID 10323을 확인했다. [시작 재확인](../build/diagnostics/termux-omarchy-trackpad-lifecycle-start-recheck-device-20261009-01/receipt.json)은 원본 bar/background·화면·개인 설정 보존을 확인했다. 초기 3초의 background alpha 0 검사 실패도 상세 이력에 보존했다. [앱 시작](../build/diagnostics/termux-omarchy-trackpad-lifecycle-apps-start-device-20261009-01/receipt.json)은 Chromium·Code 표시와 20초간 같은 세션 유지를 확인했다.

관찰 도구를 모두 종료한 뒤 [사용자 실제 시험](../build/diagnostics/termux-omarchy-trackpad-lifecycle-install-device-20261009-01/physical-report.json)에서 **“이동·스크롤·클릭·Alt+Tab 모두 정상”**을 확인했다. 이전 입력 수정본의 해당 기능 수락이며 새 Caps APK·장시간·절전·회전·복귀 안정성까지 입증하지 않는다. 앞선 실패·외장 마우스 혼입·일시 캡처 복구와 해당 수락은 [상세 이력](validation/2026-10-09-termux-final-followup.md)에 구분했다.

## 지금까지 확인한 기능

| 항목 | 확인한 결과 | 추가 확인 범위 |
| --- | --- | --- |
| 데스크톱 | 원본 Omarchy bar/background 표시·설정 오류 없음 | 전체 메뉴·모든 앱·장시간 복귀 |
| 화면 | X11 1920×1280, Hyprland 배율 1.25, compositor 보고 60 Hz | 물리 FPS·144 Hz·확대 재발 |
| Chromium·VS Code | 최신 세션에서 두 앱 창 표시·유지, 기존 프로필 보존 | 장시간 사용·입력 지연 |
| Notion·Figma | 주소창 없는 별도 Chromium 앱 창 실행 경로 | 실제 로그인·문서 편집 |
| 원격 개발 | Remote-SSH 별칭 `example-development` → `user@example.invalid`, 앞선 사용자 연결 확인·성공 로그; 기본 SSH Include 복구 | 현재 세션 재인증·원격 파일 편집 |
| 개인 VS Code | 설정 수신, Xcode Theme 5.2.0·Material Icon Theme 5.39.0 설치, 개인 테마 선택·pin 해제 | 실제 테마 표시·모든 확장 기능 |
| 확장 복구 | 등록 확장 116개 manifest 확인, 복구 대상 108개 중 102개 설치, 추가 설치 가능한 필수 누락 없음 | CLI에서 찾지 못한 6개·의도적 보류 5개는 유지 |
| VS Code 빈 쓰기 | 원본 provider 9사례 중 3개 EFAULT 재현, 54바이트 수정 후 9개 통과 | 발생원 미확정 renderer EFAULT 1회 |
| 확장 서명 | 검증기 자식의 GC 한도 수정 후 정상 서명 성공·변조 패키지 거부, 전역 검증 유지 | 전체 확장의 실제 사용 |
| 프로세스 제한 | Android 설정과 ActivityManager 적용값 4096 확인 | 무제한·4096개 실부하·재부팅 지속성 |
| 종료 방지 | 300개 자식·FIFO 4개를 8초 유지, 관찰 최대 자손 336개; 사용자 동기화·설치 중 세션 유지 확인 | 장시간·다양한 부하 |
| 터미널 | zsh·tmux·nvim·Git·SSH·fzf·fd·bat·eza·zoxide·Yazi·Foot, PTY alias·입력 제안·문법 강조 | 모든 개인 도구의 전체 기능 |
| 개인 Neovim | AstroNvim 설정·잠금 plugin 81개 오프라인 설치, Astro/Lazy 로딩 | GUI 편집·plugin build script·LSP |
| 인터넷 | 신고 후 native·guest 공개 5개 주소 DNS·인증서 검증 HTTPS 도달 | 간헐적 전체 단절·웹 종료는 미해결 |
| Android 연결 | 설정 연결 서비스·Wi-Fi 등 Android 설정 진입 경로 | 실제 Wi-Fi 재연결·절전 복귀 |
| 소리 | [setup09 OpenSL ES 출력](y900-setup09.md#유휴-상태에서의-세션과-소리), 30초 유휴 후 무음 재생과 패널 볼륨·음소거 확인 | 실제 소리 청취·장시간 연속 재생 |

VS Code 확장은 사용자 요청대로 추가 동기화를 강제하지 않고 현재 설치 결과를 유지한다. 개인 설정 수신·설치와 각 확장의 실제 기능 성공은 구분한다. [개인 설정과 도구](termux-omarchy-personal-profile.md), [VS Code 복구·검증 근거](validation/2026-10-09-termux-final-followup.md#확장-동기화-재점검과-복구), [원격·웹 앱 확인](validation/2026-10-09-termux-webapps-vscode-ssh-device.md)

## GPU 가속과 속도

다음은 앞선 실기기 검사에서 확인한 실제 가속 경로다. 환경변수나 설치만 보고 가속 성공으로 표시한 것이 아니며 최신 세션의 지속 FPS 측정과 구분한다.

| 구간 | 현재 경로 | 실제 확인 |
| --- | --- | --- |
| native Weston | Zink → Turnip → Adreno 830 | [native GPU 검사](../build/diagnostics/termux-omarchy-native-gpu-20261009-02/receipt.json): Vulkan 장치·GL renderer·녹색 픽셀 통과 |
| Arch PRoot | Freedreno KGSL → Adreno 830v1 | [guest GPU 검사](../build/diagnostics/termux-omarchy-guest-gpu-20261009-01/host-receipt.json): 직접 renderer·녹색 픽셀 통과 |
| Chromium Xwayland | ANGLE Vulkan → Turnip | [Chromium GPU 검사](../build/diagnostics/termux-omarchy-chromium-xwayland-device-20261009-02/receipt.json): GPU 합성·WebGL enabled·공개 픽셀 통과 |
| VS Code | 현재 native Wayland | 현재 앱과 분리된 공개 프로필에서 Wayland·X11/ANGLE을 비교했으나 상태 정보가 반환되지 않아 가속 여부 미확정 |

native Zink와 guest KGSL 설정은 서로 다른 실행 구간에 맞춰져 있다. Chromium의 기존 가속 경로와 사용자 프로필을 보존하며 전체 환경변수를 일괄 변경하지 않는다. 영상 인코딩·디코딩은 앞선 Chromium 검사에서 software였고, 이를 하드웨어 가속으로 표시하지 않는다.

현재 디스플레이 요청은 60 Hz다. 실제 60 FPS 유지·입력 지연·144 FPS·지속 zero-copy는 별도 측정이 필요하다. [VS Code 공개 프로필 비교](../build/diagnostics/termux-omarchy-vscode-gpu-public-trial-device-20261009-01/receipt.json)에서는 두 경로 모두 상태 명령이 exit 0으로 종료됐지만 GPU 정보가 없었다. 이를 가속 성공으로 판정하지 않는다. 시험 자식은 정리했고 기존 Code·설정·창·세션을 보존했다. 기존 앱의 실행 옵션은 변경하지 않았다. [설치된 실행 설정](../termux/omarchy_commands.py), [VS Code 실행 경로](../termux/omaroid-vscode)

이후 별도 공개 프로필의 GPU 정보 조회 시험 중 Linux 전체가 종료됐다. [종료 조사](../build/diagnostics/termux-omarchy-gpu-trial-unexpected-exit-device-20261009-01/host-candidate-safety-audit.md)에서 시험 프로필을 감시되는 임시 경로에 남긴 위험을 확인했다. 종료 후 일반 파일은 258개로 운영 함수의 256개 제한을 넘었다. 종료 신호는 남았지만 최초 종료를 확정할 오류 기록은 없어 원인 추정과 구분한다. 두 GPU 시험 실행기는 재실행을 차단했다. [복구 기록](../build/diagnostics/termux-omarchy-gpu-trial-unexpected-exit-device-20261009-01/recovery-receipt02.json)은 이전 파일·상태를 삭제하거나 성공 상태로 고치지 않고 별도 경로에 보존했으며, 이후 정상 런타임 시작으로 당시 `044bceeb…` 세션을 복구했다. 이 시험으로 가속 개선을 주장하지 않는다.

## 설치 묶음과 후속 변경

| 자료 | 포함 범위 |
| --- | --- |
| [setup08](../build/deliverables/Omaroid-Termux-native-setup-20261009-08.tar.gz) | 앞선 PRoot 임시 경로 수정·단축키. SHA-256 `e6e1c4805d3be31a4f22efb31b2e5b73a1d3ae51604ea7bb4ff208dc75335d0f` |
| [resources-update01](../build/deliverables/Omaroid-Termux-resources-update-20261009-01.tar.gz) | 후속 자원 감시·프로세스 추적·대응 터미널 명령. SHA-256 `fbc1f982600e1187d670456a33ff6c75528d97efea0e8d010cefa73d9f6f5cff` |
| [통합 workflow·개발 도구 확인](termux-omarchy-installation.md#현재-개발-도구까지-통합한-묶음) | 별도 빈 container에서 서명 도구 29개 신규 transaction·workflow 15개 적용·새 PTY 확인. native bootstrap·새 GUI·전체 새 기기 수락은 별도 |
| 최신 Termux:X11 APK | 위 직접 입력 수정본과 현재 설정의 private opt-in marker. setup08과 별도 적용; 설치 receipt의 SHA로 구분 |
| 후속 Caps 작업공간 설정 | `bindings.lua`의 `code:191`/`code:192` 연결. 현재 기기에 별도 적용했으며 고정 setup08에는 포함되지 않음 |
| Android Meta+L 잠금 차단 | 현재 Y900의 Android 사용자 0에 OEM 단축키 설정을 별도 적용. setup08에 포함되지 않음 |
| 후속 앱 수정 | VS Code 빈 쓰기 guard·서명 검증기 GC 설정·개인 설정·추가 확장·Neovim은 별도 적용 |

setup08은 후속 변경 전체나 외부 base bundle·개인 도구 전체를 담은 새 기기 완전 설치 묶음이 아니다. 현재 기기 업데이트와 새 기기 설치를 구분하며 실행 중인 세션에 기존 설치 명령을 덮어 실행하지 않는다.

[상세 설치·복구](termux-omarchy-installation.md), [현재 개인 터미널 설정](termux-omarchy-personal-profile.md), [실제 종료·복구·입력·앱 검증 이력](validation/2026-10-09-termux-final-followup.md)

2026-10-05~08의 APK·Sway·내부 Android 앱 화면 전송 시험은 이전 개발 이력이며 현재 Termux 경로의 성능 측정으로 사용하지 않는다.

## 4K HiDPI 상태 (2026-10-12)

Y9003840×2560 / 2.5배율을 실제 적용했으며, Chromium도 devicePixelRatio2.5로 렌더링한다. 논리 작업 영역은 기존과 같은1536×1024다. native AHB GPU 출력은 4K에서도 동작한다. 다만 YouTube1080p60+Code 편집의 영상 누락4.293%로 기존1920출력0.690%보다 악화되어 **4K 무지연은 아직 수락하지 않았다**. VFR 후보3.864%도 채택하지 않았다. [구성과 실측 한계](validation/2026-10-12-y900-hidpi.md)에 원자료를 기록했다.
