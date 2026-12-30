# Omaroid Lite v0.1.5 · 배포 파일과 빌드

[APK 다운로드](https://github.com/loopy-lim/omaroid/releases/download/v0.1.5/Omaroid-Lite.apk) · [설치와 사용법](https://github.com/loopy-lim/omaroid/blob/v0.1.5/docs/desktop-quickstart-ko.md) · [릴리스 파일 전체](https://github.com/loopy-lim/omaroid/releases/tag/v0.1.5)

태블릿에 설치하는 파일은 `Omaroid-Lite.apk` 하나입니다. `channel.txt`와 긴 해시 이름의 `.gz` 파일은 앱이 읽는 설치 목록과 레시피입니다. 직접 풀거나 기기에 복사하지 마세요. 선택 설치하는 VS Code 1.151.1은 배포 파일에 포함하지 않으며 [Microsoft 사용 조건](https://code.visualstudio.com/license)이 적용됩니다. 앱은 Microsoft에서 직접 받은 ARM64 아카이브의 길이와 SHA-256을 검증합니다.

## APK 확인

패키지는 `org.omaroid.desktop.lite`, versionCode는 `7`, ABI는 `arm64-v8a`입니다. Linux에서 다음 명령으로 파일과 서명 인증서를 확인합니다. `apksigner`는 Android SDK Build Tools에 있습니다.

```sh
sha256sum Omaroid-Lite.apk
apksigner verify --print-certs Omaroid-Lite.apk
```

| 확인 대상 | SHA-256 |
| --- | --- |
| v0.1.5 APK 파일 | `800dbef3ec19e5ac147c638814ac5c8b3d488353c8f9dbfb8e5899cd3fbf6649` |
| VS Code 1.151.1 Linux ARM64 원본 | `29b3a13fb1e730602330c96406a97a3afb57f95c9ec5d20e9fb59acd4b639404` |
| APK 서명 인증서 | `951cf1a70aaeac15783f5e29b9c6ae03a56675458791291d9c2e897b000fd99f` |

APK 서명 인증서와 설치 목록 검증 키는 서로 다릅니다. 앱은 APK 안의 공개키로 `channel.txt`를 검증하고, 버전과 SHA-256이 맞는 파일만 설치합니다.

## 배포 소스에서 클라이언트 빌드

Linux x86_64에서 Android SDK 35, Build Tools 35.0.0, NDK 29.0.14206865, JDK 17, Python 3.11 이상, GNU make, Git, patch, binutils, tar, zip, curl, OpenSSL을 준비합니다. SDK 기본 경로는 `$HOME/Android/Sdk`입니다. 다른 경로라면 `ANDROID_HOME`과 `ANDROID_NDK_HOME`을 지정하세요.

[릴리스](https://github.com/loopy-lim/omaroid/releases/tag/v0.1.5)에서 `Omaroid-Lite-source.tar.gz`, `PRoot-source.tar.gz`, `SHA256SUMS`를 빈 디렉터리에 내려받습니다. GitHub가 자동 생성하는 **Source code** 압축 파일과 구분하세요.

```sh
set -eu
umask 077
for file in Omaroid-Lite-source.tar.gz PRoot-source.tar.gz; do
    grep -F "  $file" SHA256SUMS | sha256sum -c -
done
tar xzf Omaroid-Lite-source.tar.gz
tar xzf PRoot-source.tar.gz
cd Omaroid-Lite
mkdir -p build/github
cp -R ../PRoot-source build/github/sources
cp channel.der NOTICE.txt build/github/
CLIENT_ONLY=1 bash android/standalone/build.sh --github
```

빌드 중 XZ for Java 1.9를 내려받아 고정된 SHA-256과 대조합니다. 결과물 `build/github/Omaroid-Lite.apk`는 새 로컬 키로 서명하므로 공식 설치본 위에 설치할 수 없습니다. 별도 기기나 프로필에서 시험하세요. `Check.apk`는 계측 전용입니다. 키와 비밀번호가 있는 `build/github/` 전체를 공유하지 마세요.

`Omaroid-Lite-source.tar.gz`에는 Android 클라이언트, 네이티브 실행기·표시기, 게스트 통합 코드, 검사 도구 및 채널 공개키가 있습니다. `PRoot-source.tar.gz`에는 별도 실행 파일의 대응 소스, 패치와 빌드 절차가 있습니다. 위 명령은 클라이언트만 빌드합니다. 서명된 설치 채널 재생성에는 추가 ARM64 빌드 입력과 발행자 키가 필요합니다. 구성 요소별 라이선스는 [NOTICE.txt](https://github.com/loopy-lim/omaroid/releases/download/v0.1.5/NOTICE.txt)와 런타임 소스에 있습니다.
