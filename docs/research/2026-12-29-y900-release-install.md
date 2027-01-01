# Y900 · Omaroid Lite v0.1.0 공개 경로 실설치 (2026-12-29)

[사용 안내](../desktop-quickstart-ko.md) · [결과](../../build/diagnostics/y900-release-install-20261229-01/result.json) · [이전 원격 설치 시험](2026-12-29-y900-standalone-lite.md)

앞선 시험은 무선 ADB reverse로 연결한 PC의 루프백 서버에서 설치 목록과 레시피를 받았다. 이번에는 공개 GitHub Releases에서 익명으로 내려받은 APK와 앱의 기본 설치 위치 그대로 TB522FU(Android 16, 사용자 0, 화면 잠금 해제, SELinux Enforcing, AC 연결)에 설치했다. 계측 APK 없이 `adb shell input`과 소프트 키보드로만 조작했다.

## 내려받은 파일

`latest/download/Omaroid-Lite.apk`는 1,397,946바이트이고 SHA-256은 `a729beafdba5e22b3c3ee3cf50048e90446c9b1ebebbad3bb06bae639e96b9f1`이다. `SHA256SUMS`, [PUBLIC.md](../../android/standalone/PUBLIC.md)의 APK 값과 서명 인증서 `951cf1a7…`가 모두 일치한다. 서명은 v3만 있다. `channel.txt`(825바이트, `9a724eb8…`)는 앞선 시험이 쓴 시퀀스 10 목록과 바이트 단위로 같다.

## 같은 서명 업데이트

시험 빌드(`906bf31c…`, 18:32 설치) 위에 `adb install -r`로 공개 APK를 덮었다. 설치본 base.apk 해시가 공개 값과 같고 최초 설치 시각과 데이터 inode는 유지됐다. 실행 12초 뒤 PRoot·Hyprland·foot·QuickShell·PulseAudio·입력기가 모두 앱 UID였고 화면은 패널·배경·터미널이었다. 뒤로 가기 메뉴 14항목, 메뉴의 웹 브라우저, 메뉴의 데스크톱 종료까지 동작했다.

## 신규 설치와 GitHub Releases 설치

시험 설치본은 삭제했다. usagestats에 사람이 연 기록은 없고 마지막 실행은 19:49:35의 정리 스크립트였다. `pm uninstall` 뒤 `pm list packages -u`에 남은 항목이 없다. 같은 APK를 새로 설치하면 UID 10354, 최초 설치 23:43:03이다. 전체판(`565daa7f…`), Surface Lab(`9f9cb986…`), Termux의 APK 해시와 세션은 앞뒤가 같다.

처음 실행하면 "Arch Linux 설치" 대화상자에 설치 위치 GitHub Releases, 개발 도구 꺼짐, 취소·설치가 있다. 23:44:26에 설치를 눌렀다. 호스트 셸에서 github.com 핑 6ms, Wi-Fi 6(2401Mbps) 환경이다.

| 경과 | 상태 |
|---:|---|
| 2초 | Arch Linux 다운로드 중 · 7% |
| 59초 | Arch Linux 다운로드 중 · 86% |
| 69초 | Arch Linux 설치 중 · 0% |
| 121초 | Arch Linux 설치 중 · 26% |
| 146초 | Arch Linux 설치 중 · 60% |
| 187초 | 데스크톱 준비 중… |
| 194초 | 오버레이가 사라지고 데스크톱 표시 |

약 5초 간격 `uiautomator dump` 샘플이라 데스크톱 레시피 구간은 보이지 않는다. 앱 UID 프로세스 17개, 앱 오류 로그 없음, Thermal Status 0, 배터리 32.0 °C였다. `/data` 여유는 107 GB에서 112 GB로 늘었다. 시험 설치본이 여러 세대 이미지를 담고 있었기 때문이다.

- 메뉴 > 터미널로 foot 2개가 좌우로 나뉘었다. `adb shell input text`는 scan code가 0이어서 게스트에 전달되지 않았다. 앱이 scan code 0을 무시하는 설계다.
- 메뉴 > 키보드 표시 뒤 소프트 키보드를 영문으로 바꾸고 `pwd`를 입력하면 `/home/omarchy`가 나왔다.
- 메뉴 > 시스템 업데이트…는 GitHub Releases와 꺼진 개발 도구를 보였다. 업데이트 예약 → 데스크톱 종료 → 다시 열기에서 3초에 "데스크톱 준비 중…", 6초에 데스크톱이 떴고 다시 받지 않았다.

## 발견한 두 가지

- **첫 화면 정렬**: 제목 "Omaroid Lite"와 상태 텍스트가 화면 왼쪽 끝에 붙고 진행 막대만 가운데 있다. `uiautomator`로 본 두 TextView는 폭이 0–3840이다. 세로 `LinearLayout`의 기본 자식 폭이 match_parent이고 TextView 텍스트는 start 정렬이다. `SoloActivity.onCreate`에서 두 TextView를 wrap_content로 두거나 가운데 정렬하면 된다.
- **게스트 시계**: 태블릿은 Asia/Seoul인데 패널 시계와 `date`가 UTC다. 23:51에 `Tue Dec 29 14:51:34 UTC 2026`가 나왔다. `DesktopRuntime.launch`가 넘기는 환경 변수 목록에는 TZ가 없다. 게스트의 `/etc/localtime`은 직접 보지 않았다.

## v0.1.1에서 고친 두 가지

두 문제를 고쳐 v0.1.1(커밋 `66622ad`, 태그 `v0.1.1`, 설치 목록 시퀀스 11)로 냈다. [결과](../../build/diagnostics/y900-release-v011-20261230-01/result.json)를 남겼다.

- **첫 화면 정렬**: `SoloActivity.onCreate`의 제목·상태 TextView에 `Gravity.CENTER_HORIZONTAL`을 줬다. 실행 오버레이와 첫 설치 진행 화면에서 제목·막대·상태가 가운데 온다.
- **게스트 시계**: `DesktopRuntime.launch`가 태블릿의 시간대 ID를 확인해 이미지에 `usr/share/zoneinfo/<ID>` 파일이 있으면 `TZ=<ID>`로 넘긴다. 없으면 `TZ=UTC`다. Arch 이미지에 zoneinfo 1,865개 항목이 있다. 패널 시계가 `Wednesday 00:14`, 게스트 `date`가 `Wed Dec 30 00:15:56 KST 2026`(호스트 00:15:54)다.

시스템 이미지는 바뀌지 않았다. 레시피를 다시 만들어도 세 .gz와 pin이 v0.1.0과 바이트 단위로 같았다. APK는 같은 인증서로 서명했고 공개 소스 묶음에서 빈 디렉터리 재빌드하면 서명 파일만 다른 APK가 나왔다. 태블릿에서는 세 경로를 봤다. v0.1.0 위에 덮어설치하면 최초 설치 시각과 데이터가 유지됐다. 시스템 업데이트 예약 뒤 다시 열면 첫 프레임에 "설치 파일 확인 중…"이 잡히고 약 2초 뒤 데스크톱이 떴으며 다시 받은 파일은 없었다. GitHub에서 익명으로 받은 APK로 신규 설치하면 설치 버튼 159초 뒤에 데스크톱이 떴다.

## v0.1.1 남은 검증과 v0.1.2

[결과](../../build/diagnostics/y900-usability-20261230-01/result.json)에 낱건별 증거가 있다. 무선 ADB는 그대로 두고 `cmd connectivity set-package-networking-enabled false`로 앱만 오프라인으로 만들었다. 개발 도구 포함은 GitHub Releases에서 73초에 끝났고 `omaroid-dev`가 통과했다. 오프라인 시작은 5초, 오프라인 업데이트 예약은 오류 창, 복구는 약 1.5 GB를 다시 받아 홈을 유지한 채 끝났다. 복구 중 18%에서 네트워크를 끊으면 21초 뒤 오류 창이 뜨고, 다시 복구하면 녹화 첫 프레임이 18%부터 이어받았다. 화면 잠금·물리 키보드·외부 화면·스피커는 기기 조건으로 확인하지 못했다. Tab Pen Pro 2만 쌍으로 연결돼 있었다.

### 실사용에서 막힌 것

- Gboard에 Ctrl·Esc·Tab·방향키가 없어 nano를 저장·종료할 수 없었다. 키보드의 Enter는 "\n" 텍스트로 전달돼 nano가 받지 않았다.
- 손가락 드래그는 멀티터치를 끄면 글자 선택, 켜면 스크롤이다. 설정은 실행마다 초기화됐고 안내가 없었다.
- Android와 리눅스 홈 사이에 파일을 옮길 방법이 없었다. `curl`·`git`·`python3`은 있지만 `wget`·`zip`·`unzip`은 없다.
- 새 홈에 `/etc/skel` 파일이 없어 색상·별칭이 없었고, 게스트 시계는 UTC였다.

### v0.1.2에서 고친 것

태블릿에서 모두 확인했다.

- `SurfaceActivity`가 키보드 위에 Esc·Tab·Ctrl·Alt·Home·End·PgUp·PgDn·방향키 행을 띄운다. Ctrl·Alt는 한 번 누르면 다음 영문 글자·Backspace·행의 키에 조합되고 소프트 키보드 Enter, 한글, 숫자·기호, 키보드 숨김·포커스 상실에서 풀린다. foot는 Ctrl+Enter나 Ctrl+기호를 `CSI 27;…~`로 인코딩해 셸이 글자로 보여 주므로 뺐다. 소프트 키보드의 Enter는 Return 키가 아니라 다른 확정과 같은 IME 채널로 캐리지 리턴(`\r`) 커밋을 보낸다. nano는 `\n` 커밋은 받지 않지만 `\r`은 줄 나눔으로 받고, 셸에서는 pty가 실제 Enter처럼 CR을 NL로 바꾼다. 처음에는 Return 키를 80 ms 늦춰 순서를 맞춰다가 14차 검토에서 `a → Enter → b`가 `a → b → Return`으로 뒤집히는 것을 보이고 바꿨다. Gboard가 조합 중인 글자를 커밋할 때는 래치를 쓰지 않는다. 물리 Enter는 키 이벤트로 전달되며 래치를 건드리지 않는다. scan code가 없는 키 이벤트는 `Controls`의 표로 바꾸는데 `adb shell input text`의 버스트는 호스트 입력 큐가 넘쳐 글자가 빠진다. 30 ms 간격이면 빠지지 않는다.
- Android와 홈 사이 파일 교환은 **v0.1.2에서 뺐다.** `HomeDocumentsProvider`를 만들어 11차 검토까지 돌렸다. 검토가 남긴 것은 디렉터리 FD 기반(`homefiles.cpp`, `openat(O_DIRECTORY|O_NOFOLLOW)`, `renameat2(RENAME_NOREPLACE)`)으로 바꾼 뒤에도 (1) 경로 ID에 묶인 SAF 권한이 리눅스 쪽 파일 교체 뒤 다른 파일을 가리키는 문제, (2) 폴더 삭제·이름 변경 때 사라진 하위 문서의 권한을 되돌릴 수 없고 삭제에 실패하면 남은 문서의 권한까지 거두는 문제, (3) 재귀 삭제 중 같은 UID나 쓰기 권한을 가진 앱이 디렉터리를 옮기면 내용이 지워지는 경쟁이다. 아이노디 기반 ID나 비공개 위치로 먼저 옮기는 삭제 같은 설계가 필요해 다음 릴리스로 미뤘다. 그 사이 확인한 것은 `ImageStore.directory`의 `EEXIST` 재확인(남김), `cat -v`로 본 foot의 Ctrl 조합 인코딩, 그리고 계측 테스트가 잡은 `../이름` ID 오류다.
- `DesktopRuntime`이 매 시작 때 `/etc/skel` 중 홈에 없는 파일만 만들고 `시작하기.txt`가 없으면 쓴다. 배타적 생성이라 기존 파일을 덮지 않는다.
- 멀티터치 설정은 `ui` 환경설정에 보존된다.
- `build/solo/device.py`·`build/github/run.py`·`close.py`는 UID를 `pm list packages -U`로, 시리얼은 `OMAROID_SERIAL`·`ANDROID_SERIAL`·TB522FU 자동 탐지로 구한다.
- 테스트 12개 모듈은 git에 없는 10월 빌드 증거가 없을 때만 건너뛴다. 전체 1269개 중 58개 건너뜀, 실패 없음. 증거가 있지만 내용이 다르면 전처럼 실패한다. `checked_provenance`는 번들이 없어도 추적 중인 아카이브에서 항목·모드·해시·링크와 `materialized_bytes`를 다시 만들어 인벤토리와 바이트 단위로 대조하고, 중복 경로나 지원하지 않는 멤버는 거부한다.

### 검토

1차 독립 검토가 파일 제공자의 검증·사용 경로 분리와 루트 ID 충돌, 래치 잔류, F11·F12 매핑, 초기화 경합, 테스트 가드의 추적 파일 검사 누락, `curl` 문서 오류를 찾았다. 2차 검토는 읽기 전용 권한으로도 `O_TRUNC`가 걸리던 점과 홈 안의 링크를 따라가면 선택한 폴더 밖으로 벗어날 수 있던 점을 막았고, 3차 검토는 정규 경로 문자열 비교 대신 요소별 `lstat` 검사, 합성 Shift 참조카운트, 같은 이름 이름 변경, 조합 중 Enter·Backspace를 고쳤다. 파일 제공자는 4~11차 검토에서 ID 중복, 홈 생성 경쟁, 호스트 테스트 회귀, 경로 기반 경쟁 조건, 하위 권한 회수, 동시 삭제를 걸렸고 v0.1.2에서 제외했다. 그 밖의 변경(보조 키 행, Enter·scan code, 홈 초기화, 멀티터치 설정, 테스트 가드)은 6차 검토부터 매 차수 확인 완료였다. 14차 검토는 늦춘 Return이 뒤따르는 입력에게 앞서는 차단 결함과 기기 제거 때 터치 취소 패킷 중복, 문서 오류를 찾았고, Enter를 `\r` 커밋으로 바꾸고 `Controls.forget`으로 나눴다. 15~17차 검토는 Enter의 실패 복구 경로, 번들 없는 인벤토리 본문 대조, 중복·미지원 멤버와 `materialized_bytes` 검사, 소프트·물리 Enter의 문서 구분을 채웠고 18차 검토에서 통과했다. 호스트 OpenJDK에서 `caf\xe9.txt`·`caf\xe8.txt`는 건너뛰고 진짜 U+FFFD 이름은 목록에 남는 것을 확인했다. 보조 키 조합도 `Controls`의 소유 카운트를 지나가게 해 물리 키보드가 누른 수정 키를 먼저 놓지 않게 했다.  같은 UID로 도는 PRoot 게스트와 제공자 사이의 경로 확인 뒤 경합은 남아 있지만, 게스트는 이미 그 UID의 파일 접근 권한을 모두 가지므로 제공자가 새 권한을 주지는 않는다.

## 범위

v0.1.2 게시 뒤 남은 항목을 다시 시험했다. 마우스는 adb의 `input mouse`로 포인터 이동과 휠 스크롤(foot 스크롤백)까지 확인했고, `tap`·`draganddrop`은 `buttonState=0`이라 좌클릭·드래그·포인터 캡처는 확인하지 못했다. 외부 화면은 scrcpy 5.2 `--new-display`로 1920×1080 공개 가상 디스플레이를 만들어 메뉴에서 선택했고 약 2.5초 뒤 Hyprland 바탕화면과 패널이 그쪽에 렌더링됐다. 디스플레이가 사라져도 데스크톱은 유지됐다. USB-C DP 대체 모드의 실제 HWC 경로는 그대로다. 스피커는 게스트 `paplay`이 앱 `AudioTrack`으로 403456 프레임을 전달했고 출력 장치는 스피커뿐이었지만 미디어 볼륨이 3/15(−42 dB)라 소리 크기는 확인하지 못했다. 화면 끔 뒤 데스크톱 프로세스는 유지됐고 깨어나면 보안 잠금 화면이 떠서 해제는 사용자가 해야 한다. 물리 키보드는 연결되지 않았고 `input keycombination`은 scan code가 없어 Ctrl 조합을 시험할 수 없었다. Tab Pen Pro 2의 실제 움직임과 장시간 배터리 사용은 확인하지 않았다. Alt 조합과 PgUp·PgDn·↑·↓는 같은 경로의 Home·←·→만 확인했다. 파일 앱에서의 열기·수정·삭제는 계측으로만 확인했고 선택기로는 생성만 했다.
