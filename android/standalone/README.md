# Omaroid Lite · Android 클라이언트

[사용 안내](../../docs/desktop-quickstart-ko.md) · [APK 검증과 빌드](PUBLIC.md) · [전체 문서](../../docs/README.md)

## 설치와 실행

1. [SoloActivity](src/SoloActivity.java)가 첫 설치를 확인하고 [DesktopService](src/DesktopService.java)를 시작합니다. 일반 실행에서는 이미 저장한 설치 목록을 사용합니다.
2. [RemoteImages](src/RemoteImages.java)가 `latest/download/channel.txt`의 RSA 서명과 버전 순서를 확인합니다. 공개판의 설치 목록에는 릴리스 태그가 서명되어 있어 복구할 때도 해당 버전의 레시피를 찾습니다. 같은 시퀀스의 다른 내용이나 이전 버전은 거부합니다.
3. [ImageStore](src/ImageStore.java)와 [UpstreamFiles](src/UpstreamFiles.java)가 `arch`, `surface`를 준비합니다. 원본 다운로드의 길이·SHA-256을 대조하고 XZ에서 지정된 파일만 추출합니다. 임시 디렉터리에서 검증한 뒤 완성된 이미지를 옮깁니다.
4. [DesktopRuntime](src/DesktopRuntime.java)이 홈과 세션 임시 파일을 분리하고 [네이티브 실행기](start.cpp)를 통해 PRoot를 실행합니다. [게스트 시작 스크립트](guest/start.sh)가 PulseAudio와 Hyprland를 띄웁니다. [준비 검사](guest/desktop.sh)는 터미널, 패널, 배경과 입력·오디오 소켓을 확인합니다. 그 후에만 새 목록을 활성화합니다.
5. [Android 출력 백엔드](../../experiments/y900-android-output/Android.cpp)와 [표시기](../../experiments/y900-android-output/host.cpp)가 화면을 연결합니다. 창 단축키는 [desktop.lua](guest/desktop.lua), Android 메뉴와 입력은 [SurfaceActivity](../../experiments/y900-android-output/SurfaceActivity.java)에 있습니다. 소프트 키보드가 하단 인셋을 차지하는 동안만 그 위에 Esc·Tab·Ctrl·Alt·방향키 행을 띄우고, Ctrl·Alt는 IME가 조합 중이 아닌 다음 영문 글자나 Backspace에 한 번 조합됩니다. 행의 키는 조합 중이라도 래치를 씁니다. foot가 CSI 27;…로 인코딩해 셸이 글자로 보여 주는 Enter·숫자·기호에는 조합을 붙이지 않으며, 소프트 키보드의 Enter는 래치를 해제하고 숫자·기호는 래치를 유지한다. 물리 Enter는 키 이벤트로 전달되며 래치를 해제하지 않는다. 소프트 키보드의 Enter는 키가 아니라 IME 채널에 캐리지 리턴(`\r`) 커밋으로 보내어 바로 앞선 확정과 도착 순서가 뒤바뀌지 않게 한다. nano는 `\n` 커밋은 받지 않지만 `\r`은 줄 나눔으로 받는다. 보조 키와 물리 키보드가 같은 수정 키를 눌러도 [Controls](../../experiments/y900-android-output/Controls.java)의 소유 카운트로 먼저 뗀 쪽이 다른 쪽을 끊지 않는다. scan code가 없는 키 이벤트는 [Controls](../../experiments/y900-android-output/Controls.java)의 표로 바꿉니다.
6. [DesktopRuntime](src/DesktopRuntime.java)이 매 시작 때 Arch 이미지의 `/etc/skel` 최상위 파일 중 홈에 없는 파일만 만들고 `시작하기.txt`가 없으면 씁니다. 이미 있는 파일은 건드리지 않습니다.

## 선택 설치와 브라우저

[CodeEditor](src/CodeEditor.java)는 사용자가 동의한 경우에만 Microsoft에서 별도로 받는 VS Code의 URL·길이·SHA-256을 고정합니다. 다운로드 검증 후 게스트 `bsdtar`로 임시 폴더에 풀고 필수 파일을 확인한 다음 설치 위치로 옮깁니다. [실행 스크립트](guest/code)는 Wayland를 사용하며 Electron 샌드박스와 GPU 가속을 끕니다. 편집기 본체는 APK와 설치 레시피에 포함되지 않습니다.

`Check`의 `enable`·`disable`은 편집기 활성 상태를 변경합니다. `editor`는 별도 홈에서 VS Code에 문자를 입력하고 저장한 파일을 확인합니다. `offline`은 임시 경로의 손상된 편집기를 해제한 기본 세션 시작을 검사합니다. 실제 사용자 패키지 대신 격리한 테스트 패키지를 사용하세요.

[BrowserActivity](src/BrowserActivity.java)는 WebView의 파일·콘텐츠 URL 접근을 끈 채 Android 시스템 파일 선택기에서 받은 문서만 업로드에 넘깁니다. 공개 HTTPS 파일은 사용자 확인 후 Android 다운로드 관리자에 요청합니다. `browser`는 주소 제한과 전체 화면 복귀를, `browser-ui`는 수동으로 파일 선택과 다운로드를 시험할 수 있는 테스트 페이지를 제공합니다.

## 파일 전송과 클립보드

[HomeActivity](src/HomeActivity.java)는 데스크톱이 종료된 뒤 Android 파일 선택기에서 사용자가 고른 문서만 읽거나 씁니다. [HomeFiles](src/HomeFiles.java)는 런타임과 같은 `session.lock`을 사용합니다. 홈을 외부 앱에 공개하지 않으며, 가져오기와 복원은 임시 경로에 쓴 뒤 새 이름으로 옮깁니다. ZIP 복원은 형식, 경로, 개수, 크기와 CRC를 검사합니다. 일반 파일과 디렉터리만 지원합니다.

[WaylandClipboard](src/WaylandClipboard.java)는 메뉴를 누를 때만 현재 런타임의 Wayland 소켓에 `wl-copy` 또는 `wl-paste`로 접근합니다. 텍스트는 인자가 아닌 표준 입출력으로 전달합니다. `Check`의 `files`, `manage`, `clipboard` 검사는 각각 임시 홈 전송과 복원, 데스크톱에서 파일 관리로 전환, Wayland 텍스트 왕복을 검사합니다. Android의 실제 클립보드 내용은 바꾸지 않습니다.

## 개발판의 Linux 앱과 작업 검사

[omaroid-open](guest/omaroid-open)은 로컬 경로를 받아 폴더는 Nautilus, 일반 텍스트는 nano, PDF는 Evince, 이미지와 미디어는 imv와 mpv로 엽니다. [세션](guest/start.sh)의 `XDG_DATA_DIRS`에 [파일 연결](guest/applications/mimeapps.list)을 추가합니다. 사용자의 홈 설정은 덮어쓰지 않습니다. `Super+F`와 Android의 **Linux 파일 관리자**가 같은 명령을 사용합니다. 새 실행 파일이 있는 Lite 세션에서만 메뉴가 표시됩니다.

Y900의 PRoot에서는 GTK 3이 아이콘을 읽을 때 glycin의 별도 프로세스를 시작하지 못해 Evince가 종료됐습니다. [pdf-icons.py](guest/pdf-icons.py)는 첫 PDF를 열 때 시스템 Adwaita SVG만 librsvg로 읽고 [기존 GTK 캐시 작성기](../../tools/omarchy_remote_icons.py)로 세션 임시 경로에 저장합니다. Evince의 프로세스에서만 이 경로를 사용합니다. 시스템 아이콘, 이미지 로더의 샌드박스 설정과 사용자 PDF는 바꾸지 않습니다.

격리된 시험 패키지에서 `Check`의 `apps`는 `Super+F`를 보내고 GIO로 PNG·PDF·MP4·텍스트 예제를 열어 활성 창의 클래스와 제목을 확인합니다. `workloads`는 pacman으로 `base-devel rust nodejs`를 받은 뒤 [omaroid-check](guest/omaroid-check)를 실행합니다. 두 검사 모두 새 데스크톱 이미지가 필요합니다. [확인한 작업과 한계](../../docs/desktop-quickstart-ko.md#개발판에서-확인한-작업)

### pacman과 실기기 검사

[omaroid-packages](guest/omaroid-packages)는 `pacman`과 `sudo pacman` 명령입니다. Arch Linux ARM 패키지를 `/opt/omaroid-packages`에 설치하고 기본 이미지는 바꾸지 않습니다. 저장소 목록과 서명 검증용 `fakeroot`는 처음에 내려받으며, fakeroot와 패키지 서명은 Arch Linux ARM 마스터 키로 확인합니다. [user-env.sh](guest/user-env.sh)가 저장소의 `usr/bin`과 라이브러리, 데이터 경로를 모든 셸에 넣습니다. `--noscriptlet`과 `NoExtract`로 설치 스크립트와 pacman 훅을 막고, 대신 GLib 스키마·아이콘·데스크톱 캐시를 저장소 안에 다시 만듭니다.

기본 이미지에 없는 저장소 파일은 `/etc`, `/usr/lib`, `/usr/share` 등의 같은 경로로 연결하고 목록을 `/.omaroid-view.list`에 남깁니다. 세션 시작 때 끊어진 연결을 지웁니다. 저장소 패키지가 기본 이미지보다 새 라이브러리를 필요로 하면 그 패키지도 저장소에 받습니다. 이때 기본 패키지가 계속 의존하는 soname은 기본 이미지가 제공하므로 `--assume-installed`로 pacman에 알립니다. 분할 패키지(`poppler`와 `poppler-glib`)는 함께 갱신하도록 대상에 추가합니다. 설치한 ELF 파일이 어디에도 없는 라이브러리를 필요로 하면 추가한 패키지를 다시 제거합니다. `glibc`, `filesystem`, `pacman`은 바꾸지 않습니다.

`usr/bin`의 실행 파일은 저장소의 `launch` 디렉터리에 분류별 실행 스크립트를 둡니다. X11 전용 ELF는 `/run/ao/x11.sh`로 XWayland 창을 열고, x86 ELF는 `qemu-user`로 실행하며, `chrome-sandbox`·`icudtl.dat`가 있는 Chromium 계열은 `--no-sandbox --disable-dev-shm-usage --disable-gpu`를 붙입니다. 나머지는 저장소의 `usr/bin`을 PATH에서 직접 찾습니다.

`Check`의 다음 작업은 **격리한 시험 패키지 전용**입니다. `packages`는 `check-packages-<이미지>` 저장소에 ripgrep·fd·curl·tmux·Neovim·Node.js·Bun·xeyes를 설치·제거·갱신하고 기본 이미지의 패키지 목록이 같은지 확인합니다. `persist`는 `packages` 뒤에 새 세션에서 `kept`를 실행해 같은 저장소가 유지되는지 확인하고 저장소를 지웁니다. `project`는 새 임시 홈에서 실행합니다.

- `project`: 인터넷과 VS Code가 필요합니다. 고정한 Git 리비전의 `site`에서 실제 편집·저장, 잠금 파일 기반 설치, 빌드 후 WebView에서 수정된 메타데이터와 React 제목을 확인합니다.
- `extras`, `productivity`, `inkscape`: 제거한 묶음 방식의 검사입니다. 같은 프로그램은 pacman으로 설치합니다.
- `browser`: 직접 입력한 IPv4·IPv6 루프백 URL로 연결해 스크립트 결과를 확인합니다. WebView의 요청 필터는 완전한 네트워크 격리를 제공하지 않습니다.
- `linux-firefox`, `linux-chromium`: `omaroid-extra install browsers`가 필요합니다. [검사 페이지](guest/check-browser.py)의 JavaScript가 그린 녹색 화면, `k` 입력 후 주황색 화면과 브라우저별 HTTP 콜백을 확인합니다. `requestMs`는 실행부터 첫 페이지 요청까지, `inputMs`는 같은 시작점부터 클릭·키 입력 콜백까지의 시간입니다. 후자는 자동 입력 전 대기 시간도 포함하며 순수 키 입력 지연이 아닙니다. Android WebView의 `browser` 검사와 별개입니다.
- `reuse-firefox`, `reuse-chromium`: 같은 로컬 포트로 `--reuse`를 두 번 실행합니다. 첫 창과 새 탭 각각 녹색→주황색 화면, 실제 입력과 HTTP 콜백을 요구합니다(`stage=4`). 두 번째 탭에서 첫 페이지가 저장한 `localStorage`와 동작 줄이기 설정을 확인합니다. `LINUX_BROWSER_OK`가 첫 실행, `REUSE_OK`가 두 번째 명령의 시간입니다.
- `profile-firefox`, `profile-chromium`: [프로필 검사](guest/check-profile.py)는 검사 전용 임시 디스크에 영속 쿠키와 localStorage 값을 기록합니다. 브라우저 종료 후 같은 출처에 새 VM으로 접속해 두 값과 화면 전환을 확인합니다. 외부 시간 제한은 14분 이상으로 설정하세요.
- `media`: 선택기와 녹음 시작 조건만 확인하며 마이크를 열지 않습니다. `CHECK_VIDEO=1`로 빌드하면 호스트 FFmpeg로 만든 무음 영상을 **검사 APK에만** 추가합니다. `decode`는 1080p H.264 하드웨어 디코더와 ImageReader 출력을 확인합니다. 시스템 플레이어 시험과는 별개입니다.
- `dual`: 두 번째 ImageReader에서 녹색 화면을 확인하고 출력 연결을 끊은 뒤 기본 화면의 주황색 전환을 확인합니다. 실제 USB-C 디스플레이 시험은 아닙니다.

### 지속 동작과 배터리 검사

격리한 검사 APK에서 `am instrument`에 `-e task soak -e minutes 30` 또는 `-e task battery -e minutes 30`을 넘깁니다. 1~240분을 지정할 수 있으며 기본값은 30분입니다. 실행 명령의 외부 타임아웃은 지정한 시간보다 2분 이상 길게 잡으세요. 한 세션에서 녹색→주황색 그리기를 반복하고 화면·입력·오디오 소켓과 배터리·발열 상태를 확인합니다. 마지막 색 전환 이후 45초간 전환이 없거나 Android 발열 제한이 심함 이상, 배터리 온도 43°C 이상, 잔량 15% 미만이면 중단합니다. 배터리 잔량·온도 정보가 없어도 중단합니다.

[omaroid-extra](guest/omaroid-extra)는 Linux 브라우저 실험판만 남습니다. 서명된 데스크톱 이미지에 든 [목록](guest/extras.json)의 크기와 SHA-256을 대조한 뒤 임시 경로에 풉니다. APK가 `files/extras`를 `/opt/omaroid-extras`로 연결하므로 `/usr`를 덮어쓰지 않습니다. 목록 갱신 시 Arch Linux ARM 원본은 `tools/prepare_omarchy_remote.py`의 `verify_signatures`로 서명과 해시를 먼저 확인하세요. 미러의 파일 보존은 보장되지 않습니다.

### Linux 브라우저 첫 실행

Y900(TB522FU, Android 16)에서 로컬 페이지를 여는 데 걸린 시간입니다. 각 칸은 5회 중앙값(최소–최대), 단위는 초입니다.

| 브라우저 | 첫 요청 전 → 후 | 클릭·키 입력 확인 전 → 후 |
|---|---|---|
| Firefox 162.0.2 | 101.6 (100.0–118.8) → 52.4 (45.2–54.8) | 245.8 (221.5–267.6) → 68.6 (59.3–71.6) |
| Chromium 159.0.8154.112 | 27.1 (26.4–29.6) → 22.6 (19.8–25.4) | 35.6 (34.0–38.3) → 29.6 (26.5–35.3) |

충전 중인 같은 기기에서 기존 설정과 후보 설정을 번갈아 실행했습니다. 매번 새 VM과 일회용 프로필을 사용했고 Android 파일 캐시는 비우지 않았습니다. 일부 측정 중 별도 시험 앱도 실행되어 기기 부하는 일정하지 않았습니다. 두 설정 모두 검사 제한을 355초로 늘려 측정했고 20회 모두 본문 응답(200), 입력 콜백(204)과 화면 전환을 확인했습니다. 별도로 파비콘 404가 10건, 요청을 읽던 중 연결 시간 초과가 12건 있었습니다. Firefox는 1 vCPU를 유지하고 소프트웨어 WebRender와 동작 줄이기를 설정한 뒤 새 탭·콘텐츠 프로세스 미리 시작을 껐습니다. Chromium은 TCG 가상 CPU를 4개에서 2개로 줄였습니다. 이 결과는 외부 사이트나 장시간 사용 성능을 나타내지 않습니다.

### Linux 브라우저 세션

`--reuse`를 붙이면 같은 데스크톱·설치 버전·브라우저·저장 모드·로컬 포트(인터넷은 0)에 한해 실행 중인 VM에 주소를 전달합니다. XWayland 임시 디렉터리의 한 쌍의 FIFO와 virtio 직렬 포트를 사용하며 네트워크 포트를 추가하지 않습니다. 첫 창이 생기기 전에는 요청을 거절하고, 동시에 들어온 요청은 중복 전송하지 않습니다. VM이 바뀌거나 응답이 없으면 새 VM에 자동으로 재전송하지 않습니다. 응답은 브라우저 명령이 반환됐다는 뜻이지 웹사이트의 응답이 아닙니다. 종료 후 대기하는 VM은 없습니다.

Y900(TB522FU, Android 16)에서 같은 로컬 시험 페이지를 `reuse-firefox`, `reuse-chromium`으로 5쌍씩 열었습니다. 각 칸은 5회 중앙값(최소–최대), 단위는 초입니다.

| 브라우저 | 첫 요청 첫 실행 → 새 탭 | 클릭·키 입력 확인 첫 실행 → 새 탭 |
|---|---|---|
| Firefox 162.0.2 | 59.2 (51.4–61.3) → 10.5 (7.8–14.9) | 78.9 (65.3–80.6) → 24.5 (19.0–32.5) |
| Chromium 159.0.8154.112 | 22.7 (21.4–31.9) → 2.7 (2.5–3.4) | 28.6 (27.3–39.8) → 8.1 (7.7–10.5) |

한 쌍 안에서 첫 실행과 새 탭을 이어서 측정했습니다. 충전 중인 같은 기기에서 450ms 간격으로 화면을 기록하는 검사 APK로 측정했고 10회 모두 본문 응답(200), 입력 콜백(204), 화면 전환, 같은 VM의 `localStorage`와 동작 줄이기 설정을 확인했습니다. 화면 기록을 끈 최종 빌드에서 1쌍씩 다시 측정한 값(Firefox 65.7 → 18.5, Chromium 29.4 → 7.8, 입력 확인 기준)도 같은 범위 안이었습니다. 새 탭에 남는 시간에는 게스트 안에서 새 프로세스가 시작되어 기존 브라우저에 주소를 전달하는 단계가 포함됩니다. 이 결과는 외부 사이트 로딩 시간을 나타내지 않습니다.

[Linux 브라우저 실행기](guest/browser-vm.py)는 [읽기 전용 디스크](guest/browser-disk.sh)와 VM마다 새로 만든 인증 정보를 사용합니다. [게스트](guest/browser-init)는 일반 사용자로 브라우저를 실행합니다. 홈은 메모리에만 두고 `--persist`일 때만 `files/extras/profiles`의 브라우저별·네트워크별 ext4 디스크를 `/tmp/profile`에 `nodev,nosuid,noexec`로 연결합니다. 같은 디스크의 실행과 삭제는 배타 잠금으로 직렬화합니다. 설치된 브라우저를 갱신하거나 제거해도 프로필은 남습니다. [사용 및 삭제 방법](../../docs/desktop-quickstart-ko.md#linux용-브라우저-실험판)을 참고하세요. QEMU의 `restrict=on`을 두 모드 모두 유지합니다. XWayland 외에는 사용자가 지정한 루프백 포트 하나 또는 [CONNECT 프록시](guest/browser-connect.py) 중 하나만 전달합니다. 프록시는 DNS 결과를 확인한 뒤 같은 숫자 주소로 연결하며 TLS는 브라우저에서 처리합니다.

`soak`는 충전 중에도 실행하는 동작 검사입니다. `battery`는 시작할 때와 이후 10초 간격의 표본에서 외부 전력이 감지되면 실패합니다. `observedMs`, `cycles`, `batteryOnly`, `startPercent`, `endPercent`, `peakBatteryTenthsC`, `peakThermal`을 함께 확인하세요. 실제 패널 밝기·키보드·앱 사용을 재현하지 않는 ImageReader 검사이므로 사용자 작업 시간이나 완전 방전 시간을 나타내지 않습니다.

## 호스트 검사

저장소 루트에서 Python 3.11 이상과 OpenSSL로 실행합니다. 네 검사 모두 실제 태블릿이나 배포 키가 필요 없습니다. `test_extras.py`와 `test_packages.py`의 일부는 Linux의 `bsdtar`, `cc`, GLib이 있어야 하고, 의존성 계획 검사는 호스트의 pacman과 `/tmp/sim` 모의 저장소가 있을 때만 실행됩니다.

```sh
python3 -B android/standalone/test_pack.py
python3 -B android/standalone/test_release.py
python3 -B android/standalone/test_extras.py
python3 -B android/standalone/test_packages.py
```

실제 채널을 확인하려면 한 릴리스의 `channel.txt`와 해시 이름 `.gz` 세 개만 `channel/`에 넣고 같은 버전의 APK를 준비하세요.

```sh
python3 -B android/standalone/check_recipes.py Omaroid-Lite.apk channel v0.1.5
```

이 검사는 서명, 태그, 레시피 해시, 경로, 참조 범위와 선언된 크기를 확인합니다. 실제 네트워크나 기기 실행을 시험하는 명령은 아닙니다.

## 빌드 종류

| 명령 | 용도 |
| --- | --- |
| `CLIENT_ONLY=1 bash android/standalone/build.sh --github` | [공개 소스](PUBLIC.md)로 클라이언트만 빌드 |
| `build.sh --github` | 배포자용 v2 레시피·서명 목록 생성. `RELEASE`는 증가하는 정수이며 Git 태그와 별개입니다. |
| `build.sh --lite` | 과거 로컬 v1 채널 재현 전용 |
| `build.sh` | 이미지 내장형 `org.omaroid.desktop` 시험판. Lite와 별도 앱입니다. |

과거 이미지, 전체판 APK, 실험용 설치 서버와 계측 APK는 공개 릴리스에 포함하지 않습니다. Git에 없는 로컬 빌드 입력을 전제로 한 예전 실험 절차는 공개판 빌드 방법이 아닙니다. 서버의 루트로 빌드 폴더를 통째로 쓰지 마세요.
