# Omaroid Lite · Android 클라이언트

[사용 안내](../../docs/desktop-quickstart-ko.md) · [APK 검증과 빌드](PUBLIC.md) · [전체 문서](../../docs/README.md)

## 설치와 실행

1. [SoloActivity](src/SoloActivity.java)가 첫 설치를 확인하고 [DesktopService](src/DesktopService.java)를 시작합니다. 일반 실행에서는 이미 저장한 설치 목록을 사용합니다.
2. [RemoteImages](src/RemoteImages.java)가 `latest/download/channel.txt`의 RSA 서명과 버전 순서를 확인합니다. 공개판의 설치 목록에는 릴리스 태그가 서명되어 있어 복구할 때도 해당 버전의 레시피를 찾습니다. 같은 시퀀스의 다른 내용이나 이전 버전은 거부합니다.
3. [ImageStore](src/ImageStore.java)와 [UpstreamFiles](src/UpstreamFiles.java)가 `arch`, `surface`, 선택 항목인 `tools`를 준비합니다. 원본 다운로드의 길이·SHA-256을 대조하고 XZ에서 지정된 파일만 추출합니다. 임시 디렉터리에서 검증한 뒤 완성된 이미지를 옮깁니다.
4. [DesktopRuntime](src/DesktopRuntime.java)이 홈과 세션 임시 파일을 분리하고 [네이티브 실행기](start.cpp)를 통해 PRoot를 실행합니다. [게스트 시작 스크립트](guest/start.sh)가 PulseAudio와 Hyprland를 띄웁니다. [준비 검사](guest/desktop.sh)는 터미널, 패널, 배경과 입력·오디오 소켓을 확인합니다. 그 후에만 새 목록을 활성화합니다.
5. [Android 출력 백엔드](../../experiments/y900-android-output/Android.cpp)와 [표시기](../../experiments/y900-android-output/host.cpp)가 화면을 연결합니다. 창 단축키는 [desktop.lua](guest/desktop.lua), Android 메뉴와 입력은 [SurfaceActivity](../../experiments/y900-android-output/SurfaceActivity.java)에 있습니다. 소프트 키보드가 하단 인셋을 차지하는 동안만 그 위에 Esc·Tab·Ctrl·Alt·방향키 행을 띄우고, Ctrl·Alt는 IME가 조합 중이 아닌 다음 영문 글자나 Backspace에 한 번 조합됩니다. 행의 키는 조합 중이라도 래치를 씁니다. foot가 CSI 27;…로 인코딩해 셸이 글자로 보여 주는 Enter·숫자·기호에는 조합을 붙이지 않으며, 소프트 키보드의 Enter는 래치를 해제하고 숫자·기호는 래치를 유지한다. 물리 Enter는 키 이벤트로 전달되며 래치를 해제하지 않는다. 소프트 키보드의 Enter는 키가 아니라 IME 채널에 캐리지 리턴(`\r`) 커밋으로 보내어 바로 앞선 확정과 도착 순서가 뒤바뀌지 않게 한다. nano는 `\n` 커밋은 받지 않지만 `\r`은 줄 나눔으로 받는다. 보조 키와 물리 키보드가 같은 수정 키를 눌러도 [Controls](../../experiments/y900-android-output/Controls.java)의 소유 카운트로 먼저 뗀 쪽이 다른 쪽을 끊지 않는다. scan code가 없는 키 이벤트는 [Controls](../../experiments/y900-android-output/Controls.java)의 표로 바꿉니다.
6. [DesktopRuntime](src/DesktopRuntime.java)이 매 시작 때 Arch 이미지의 `/etc/skel` 최상위 파일 중 홈에 없는 파일만 만들고 `시작하기.txt`가 없으면 씁니다. 이미 있는 파일은 건드리지 않습니다.

## 선택 설치와 브라우저

[CodeEditor](src/CodeEditor.java)는 사용자가 동의한 경우에만 Microsoft에서 별도로 받는 VS Code의 URL·길이·SHA-256을 고정합니다. 다운로드 검증 후 게스트 `bsdtar`로 임시 폴더에 풀고 필수 파일을 확인한 다음 설치 위치로 옮깁니다. [실행 스크립트](guest/code)는 Wayland를 사용하며 Electron 샌드박스와 GPU 가속을 끕니다. 편집기 본체는 APK와 설치 레시피에 포함되지 않습니다.

`Check`의 `enable`·`disable`은 개발 도구와 편집기 활성 상태를 변경합니다. `editor`는 별도 홈에서 VS Code에 문자를 입력하고 저장한 파일을 확인합니다. `offline`은 임시 경로의 손상된 편집기와 선택 도구를 해제한 기본 세션 시작을 검사합니다. 실제 사용자 패키지 대신 격리한 테스트 패키지를 사용하세요.

[BrowserActivity](src/BrowserActivity.java)는 WebView의 파일·콘텐츠 URL 접근을 끈 채 Android 시스템 파일 선택기에서 받은 문서만 업로드에 넘깁니다. 공개 HTTPS 파일은 사용자 확인 후 Android 다운로드 관리자에 요청합니다. `browser`는 주소 제한과 전체 화면 복귀를, `browser-ui`는 수동으로 파일 선택과 다운로드를 시험할 수 있는 테스트 페이지를 제공합니다.

## 파일 전송과 클립보드

[HomeActivity](src/HomeActivity.java)는 데스크톱이 종료된 뒤 Android 파일 선택기에서 사용자가 고른 문서만 읽거나 씁니다. [HomeFiles](src/HomeFiles.java)는 런타임과 같은 `session.lock`을 사용합니다. 홈을 외부 앱에 공개하지 않으며, 가져오기와 복원은 임시 경로에 쓴 뒤 새 이름으로 옮깁니다. ZIP 복원은 형식, 경로, 개수, 크기와 CRC를 검사합니다. 일반 파일과 디렉터리만 지원합니다.

[WaylandClipboard](src/WaylandClipboard.java)는 메뉴를 누를 때만 현재 런타임의 Wayland 소켓에 `wl-copy` 또는 `wl-paste`로 접근합니다. 텍스트는 인자가 아닌 표준 입출력으로 전달합니다. `Check`의 `files`, `manage`, `clipboard` 검사는 각각 임시 홈 전송과 복원, 데스크톱에서 파일 관리로 전환, Wayland 텍스트 왕복을 검사합니다. Android의 실제 클립보드 내용은 바꾸지 않습니다.

## 호스트 검사

저장소 루트에서 Python 3.11 이상과 OpenSSL로 실행합니다. 첫 두 검사는 실제 태블릿이나 배포 키가 필요 없습니다.

```sh
python3 -B android/standalone/test_pack.py
python3 -B android/standalone/test_release.py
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
