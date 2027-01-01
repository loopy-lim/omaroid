# Y900에서 Chromium 입력, 편집, 빌드 확인하기

Surface Lab 07의 별도 시험용 파일이다. 실사용 `apps-09`나 배포 TAR를 수정하지 않는다. [실측 기록](../../../docs/research/2026-12-29-y900-workload.md)과 [원시 시각](../../../build/diagnostics/y900-workload-20261229-01/result.json)은 2026-12-29 Y900에 해당한다.

## 호스트

저장소 루트에서 실행한다. Android SDK 35, build-tools 35.0.0, JDK, VP9 인코더가 있는 FFmpeg, Python 3.11 이상 및 검증된 Lab 07 압축본이 필요하다. `stage.py`는 압축본 SHA-256을 확인하고 실험 디렉터리에만 시작 스크립트와 검사 분기를 추가한다. `device-game` 경로가 원래 게임 경로를 대체한다.

```bash
p=experiments/y900-android-output/workload
kit=build/deliverables/surface-lab-07/Omaroid-Surface-Lab-arm64.tar.gz
receipt=build/diagnostics/y900-workload-20261229-01/result.json
python3 -B "$p/check.py" "$receipt"
python3 -B "$p/test_check.py"
bash "$p/prepare.sh"
python3 -B "$p/stage.py" "$kit" build/work08 build/work08/private-stage
python3 -B "$p/check.py" "$receipt" "$kit" build/work08
```

마지막 명령은 측정 당시의 JAR, 영상과 실제 배포본까지 비교한다. 다른 FFmpeg나 SDK로 생성한 파일은 SHA가 다를 수 있다. 그 경우 저장된 시각 검증과 다른 빌드의 실험 결과를 구분한다. 새로 생성하는 시험 경로는 빈 상위 디렉터리 안에 두고, 개인 키나 임의의 파일을 추가하지 않는다.

## 기기

기존 setup09가 있는 Y900의 Termux 전용 저장소에 `private-stage`를 신뢰할 수 있는 경로로 전송한다. 소유권과 권한을 유지한다. 디렉터리는 0700, 내부 파일은 0500이며 특히 JAR에 쓰기 권한이 있으면 안 된다. 시작 전에 `omaroid doctor`, 현재 창, 가용 메모리와 온도를 확인한다. 실기기에서는 원래 세션에 열린 앱이 없을 때만 진행했다. 아래 명령은 설치나 업데이트 명령이 아니다.

```bash
cd private-stage
python3 -I -B exercise.py game
python3 -I -B exercise.py idle
python3 -I -B exercise.py vulkan
python3 -I -B exercise.py vulkan-busy
python3 -I -B editor.py
```

- `game`은 Termux의 `wayland-scanner`, `glslangValidator`, `clang`, `ld.lld`와 Arch의 시작 객체 및 공유 라이브러리를 사용한다. 새 디렉터리에서 전체 빌드 후 게임 C 객체를 지우고 다시 컴파일·링크한다. 두 ELF가 일치할 때만 `device-game`을 생성한다. 설치된 게임이나 배포본 `game`을 실행하지 않는다. `BUILD`는 단일 빌드의 단계별 경과 시간(ns), 하위 프로세스 CPU 시간(초), 실행 파일 SHA를 남긴다.
- `idle`은 Chromium을 실행하되 동시 빌드와 별도 GPU 플래그가 없다는 뜻이다. `vulkan`은 ANGLE Vulkan을 지정한다. `vulkan-busy`는 같은 옵션으로 **영상이 끝난 뒤** 입력 구간에 전체 빌드 1회와 C 재빌드를 반복한다. 고부하 병렬 빌드가 아니다. 각 블록에서 4개 모드를 한 번씩 실행하고 짝수 블록은 역순으로 진행했다.
- `browser.py`는 임시 프로필, 로컬 파일, DevTools 파이프를 쓴다. 외부 디버깅 포트는 열지 않는다. 기존 설치에 명시된 Chromium 정책만 시험 홈에 적용한다. PRoot는 보안 격리가 아니다. URL이나 외부 콘텐츠를 추가하지 않는다. 이 프로필의 GPU 판정을 원래 사용자 홈이나 Termux 네이티브 브라우저에 적용하지 않는다.
- `WorkProbe`는 앱이 다음 표식을 그린 후에만 다음 이벤트를 보낸다. 화면 중앙 포인터와 겹치지 않도록 너비 44%, 높이 50%를 읽는다. 입력별 35ms 간격은 타이머 밖이다. 휠은 스크롤 위치가 증가한 뒤 표식이 나타나는 시각까지다. 긴 스크롤의 완료 시간이나 패널 표시 시각은 측정하지 않는다.
- `editor.py`는 임시 텍스트 파일을 Code에서 열고 포커스를 확인한다. `EditorProbe`가 1초 준비 대기 뒤 글자 7개와 Ctrl+S를 보낸다. 별도 프로세스에서 저장된 내용을 다시 확인한다. 파일 관측 시각은 영구 저장장치 동기화 시각이 아니다.

세션 종료 코드만으로는 가속 또는 영상 재생 성공을 판정할 수 없다. `check.py`는 WebGL 셰이더 출력, KGSL FD, 렌더러, 동영상 프레임 수, 입력과 빌드의 시간 중첩, 게임의 GPU 작업 및 Android 표식 변화를 따로 검사한다. 측정 자료의 기본 설정에서 WebGL 실패는 관측된 결과이지 기대 기능이 아니다. 이후 버전이 이를 고치면 새 판정 기준으로 재측정한다.
