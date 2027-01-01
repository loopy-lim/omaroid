# Omaroid

Lenovo Y900에서 Android를 종료하지 않고 **Arch Linux ARM64 데스크톱**을 실행합니다. Omaroid Lite는 Hyprland와 Omarchy를 Android 화면에 직접 표시합니다. 루팅, Termux, 별도 X 서버나 PC가 필요 없습니다.

**[Omaroid Lite APK 다운로드](https://github.com/loopy-lim/omaroid/releases/latest/download/Omaroid-Lite.apk)** · [설치와 사용법](docs/desktop-quickstart-ko.md) · [릴리스와 체크섬](https://github.com/loopy-lim/omaroid/releases/latest)

## 시작하기

1. **Wi-Fi와 내부 여유 공간 6 GB 이상**을 준비합니다. 시험 기기는 Lenovo Y900(TB522FU, Android 16, Adreno 830)입니다. 다른 ARM64 기기에서는 동작을 확인하지 않았습니다.
2. `Omaroid-Lite.apk`(약 1.42 MB)를 설치하고 **Omaroid Lite**를 엽니다. 기본 설치 위치인 GitHub Releases는 그대로 둡니다.
3. 필요한 항목만 선택하고 **설치**를 누릅니다. 기본 다운로드는 약 0.96 GB입니다. VS Code(약 340 MB)는 선택 항목입니다. 컴파일러·Node.js·Rust 같은 프로그램은 설치 뒤 터미널에서 `sudo pacman -S 이름`으로 받습니다.
4. Omarchy 패널과 터미널이 나타나면 사용할 수 있습니다. Android **뒤로 가기**로 키보드, 화면 모드, 앱과 종료 메뉴를 엽니다. 설치 후에는 오프라인에서도 시작됩니다.

**앱을 삭제하거나 데이터를 지우면 Linux 홈도 사라집니다.** 중요한 파일은 앱 밖에도 저장하세요. 업데이트할 때는 앱을 지우지 말고 [업데이트와 복구](docs/desktop-quickstart-ko.md#업데이트와-복구)를 따르세요.

## 무엇을 할 수 있나요?

- `foot` 터미널, `nano` 편집기, Android WebView 브라우저와 Vulkan 게임 Photon Relay를 엽니다. 키보드 없이도 보조 키 행으로 Ctrl·Esc·방향키를 씁니다.
- [클립보드](docs/desktop-quickstart-ko.md#클립보드로-텍스트-주고받기)로 Android와 Linux 사이에 텍스트를 복사합니다. [파일 전송·홈 백업](docs/desktop-quickstart-ko.md#파일-전송과-홈-백업)에서 파일을 주고받거나 홈을 ZIP으로 백업하고 새 폴더에 복원합니다.
- [pacman](docs/desktop-quickstart-ko.md#pacman으로-프로그램-설치)으로 Arch Linux ARM 저장소의 프로그램을 기본 시스템을 바꾸지 않고 설치합니다. `sudo pacman -S base-devel git nodejs npm rust neovim tmux` 한 줄로 개발 환경을 만들고, [개발 환경](docs/desktop-quickstart-ko.md#개발-환경과-vs-code)에서 Microsoft의 ARM64용 VS Code를 설치해 프로젝트를 편집합니다. VS Code는 Electron 샌드박스 없이 실행하므로 신뢰하는 프로젝트와 확장만 여세요.
- [웹 브라우저](docs/desktop-quickstart-ko.md#웹-브라우저)에서 Android 파일을 선택해 올리고, 공개 HTTPS 링크를 다운로드하거나 전체 화면으로 전환할 수 있습니다.
- 기본 출력 요청은 1920×1280, 120 Hz입니다. 실제 화면 주사율과 앱별 성능은 다릅니다. Linux용 Chromium과 마이크 입력은 이 시험판에 포함되지 않습니다.

**개발판에서 추가한 기능** · [Y900에서 확인한 작업과 한계](docs/desktop-quickstart-ko.md#개발판에서-확인한-작업)에는 Linux 파일 관리자, pacman 패키지 설치, 로컬 웹 미리보기, 실험용 Linux Firefox·Chromium, Android 동영상·녹음 사용법이 있습니다. 새 명령과 메뉴는 공개판 v0.1.5에 포함되지 않습니다.

## 문서와 소스

| 목적 | 시작점 |
| --- | --- |
| 설치, 단축키, 오류 해결 | [Lite 사용 안내](docs/desktop-quickstart-ko.md) |
| APK 빌드와 서명 확인 | [클라이언트 빌드](android/standalone/PUBLIC.md) |
| 설치·실행 구조와 테스트 | [Android 앱 소스](android/standalone/README.md) |
| 기존 Termux 환경, 그래픽 연구, 과거 검증 기록 | [문서 목록](docs/README.md) |

[MIT 라이선스](LICENSE) · [제3자 구성 요소 고지](https://github.com/loopy-lim/omaroid/releases/download/v0.1.5/NOTICE.txt)
