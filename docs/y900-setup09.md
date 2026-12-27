# Y900용 setup09: 설치와 검증

setup09는 새 Termux 설치용이다. 기존 컨테이너를 지우거나 실행 중인 세션의 바이너리를 바꾸지 않는다. 기기에서 작업을 저장한 뒤 설치 상태를 먼저 확인한다. 기존 런타임이 다르면 설치를 중단하고 별도의 런타임 마이그레이션이 필요하다.

## 호스트에서 준비

저장소 루트에서 실행한다. `build/`는 로컬 캐시이므로 Git만 받아서는 패키지와 서명 파일이 없다. 기존 캐시 대신 다음 setup08 압축본 하나를 입력으로 쓸 수 있다. SHA-256은 `3065a167a117607f561c87ff0e005096d11000bc5afa4530f90551dd4e28d388`이다. 이 파일에서 Python 코드는 가져오지 않는다.

```sh
mkdir -p build/deliverables
python3 tools/package_termux_omarchy_setup.py \
  --payload-archive build/deliverables/Omaroid-Termux-native-setup-20261009-08.tar.gz \
  --output build/deliverables/Omaroid-Termux-native-setup-09
```

원본 패키지 캐시가 모두 있으면 `--payload-archive`를 생략한다. 같은 이름의 출력은 덮어쓰지 않는다. 새 경로로 두 번 생성한 `.tar.gz`는 `cmp`로 비교할 수 있다. 이 트리의 호스트 검증본은 41,996,637바이트, SHA-256 `4da47cd3d96885974ae5e7672a16859189da832ea696686f984a121b295b871c`이다.

[별도 base bundle](https://github.com/BlackFireAlex/omarchy-android/releases/download/v0.1.1/omarchy-android-aarch64-0.1.1.bundle.tar)은 1,181,941,760바이트다. 압축본 생성만으로 이 번들이 검증되는 것은 아니다. 설치기와 같은 검사로 내부 파일, 패키지 목록과 해시를 확인한다.

```sh
python3 -B - <<'PY'
from pathlib import Path
from termux.omarchy_install import Bundle, RuntimeSources
root = Path('build/deliverables')
RuntimeSources(root / 'Omaroid-Termux-native-setup-09')
bundle = Bundle(root / 'omarchy-android-aarch64-0.1.1.bundle.tar')
print(len(bundle.packages), 'packages')
bundle.close()
PY
```

## Y900에서 실행

[Termux 의존성과 권한](termux-omarchy-installation.md#현재-설치를-재현하는-고정-입력)을 준비한다. 기본 Termux의 개인 디렉터리에 `.tar.gz`, `.tar.gz.sha256`, base bundle을 복사한다. 공유 저장소나 다른 앱의 셸에서 직접 실행하지 않는다. 아래 압축 해제 대상은 새 디렉터리여야 한다.

```sh
(
set -e
sha256sum -c Omaroid-Termux-native-setup-09.tar.gz.sha256
echo '7e9f1cd67533bc0d3988b5cb3831aef52f1527dd90391d9d868ed9345021cdb2  omarchy-android-aarch64-0.1.1.bundle.tar' | sha256sum -c -
bundle="$PWD/omarchy-android-aarch64-0.1.1.bundle.tar"
mkdir -m 700 setup09-stage
tar -xzf Omaroid-Termux-native-setup-09.tar.gz -C setup09-stage
cd setup09-stage/Omaroid-Termux-native-setup-09
sha256sum -c SHA256SUMS
python omarchy_setup.py --bundle "$bundle"
python omarchy_terminal_install.py
omaroid doctor
omaroid
omaroid graphics
)
```

시작 결과는 종료 코드가 아니라 마지막 JSON의 `status`가 `ready`인지 확인한다. `failed`이면 `reason`과 `omaroid status`를 기록한다.

`omaroid graphics`는 설치된 파일 해시와 현재 프로세스에서 보이는 DMA-BUF FD 수를 구분한다. `null`은 관측 불가, `0`은 관측 시점에 해당 FD가 없었다는 의미다. FD 수나 요청 주사율로 화면 출력 FPS를 판단하지 않는다. v0.1.1 번들의 기준 파일:

- `hyprland/bin/Hyprland`: `c1f642c12b11e503eb3ab9e39468b1e017d36c91c736171ef04567740ca514b9`
- `aquamarine/lib/libaquamarine.so.0.14.0`: `8a2a2cbe95a56b16ec986acf8ba4e8d6b5c737f607ff3482c62c759983ee135e`

`omaroid recover`는 정상 세션에는 일반 시작·복귀 경로를 쓴다. 같은 부팅에서 정리 중 실패했다면 기존 감독 프로세스가 자식 종료를 확인하고 로그나 자원 정리까지 도달한 경우에만 해당 감독 프로세스에 재시도를 요청한다. 마지막 기록에 없거나 교체된 일반 파일·FIFO가 남아 있으면 삭제하지 않고 정리를 거부한다. `cleanup-unconfirmed`가 반복되면 파일을 임의로 삭제하지 않는다. 감독 프로세스가 사라진 경우에는 재부팅 후 `omaroid`로 이전 부팅의 소유권 검사를 거친다.

## 기존 태블릿 업데이트

새 설치 절차와 병행하지 않는다. `setup09`의 `omarchy_setup.py`는 기존 런타임을 덮어쓰지 않는다. 기존 단축 명령이 작동하는 동안 작업을 저장하고 `omaroid stop`을 실행한다. `omaroid status`에서 `stopped`와 `terminationConfirmed: true`를 확인한 경우에만 진행한다.

새 설치 압축본과 별도로 이 소스 트리의 `termux/omarchy_runtime_update.py`를 준비한다. 압축을 풀고 `SHA256SUMS`를 확인한 setup09 디렉터리에서 다음을 실행한다. 업데이트 스크립트는 이 디렉터리의 모듈을 사용할 수 있도록 **같은 디렉터리**에 복사한다.

```sh
(
set -e
echo 'd294da8bbe789908cde9a74980880cc69f7e51e11f9d268269b23593f785acaa  omarchy_runtime_update.py' | sha256sum -c -
python omarchy_runtime_update.py --sources .
python omarchy_terminal_install.py
omaroid doctor
)
```

이전 GPU·배율 세대의 승인된 파일과 백업만 허용한다. 이미 적용한 경우 파일을 다시 쓰지 않는다. `UPDATE_UNKNOWN`이나 백업 불일치가 나오면 journal과 백업을 삭제하지 말고 중단한다. 런타임만 갱신되고 실행기 설치가 실패한 경우에는 기존 실행기가 새 해시를 거부하므로 실행기 설치 오류부터 확인한다.

## GPU 경로와 유휴 전력 실험

```sh
python3 -m tools.prepare_y900_gpu --fetch --output build/y900-reference
python3 -m tools.prepare_y900_gpu --damage --output build/y900-damage
bash native/omarchy/y900/check.sh
```

첫 명령은 원본 v0.1.1에 대응하는 GPU 소스와 패치를 해시 검증 후 준비한다. 두 번째는 같은 입력에 버퍼별 경과 프레임과 화면 변경 영역 전송 패치를 적용한다. 렌더 초기화 실패 시 버퍼 사용 이력을 무효화해야 하므로 이 후보는 Hyprland와 Aquamarine을 함께 빌드한다. 각 출력의 `sources.json`은 컴파일 전 소스 기록이다. `check.sh`는 CMake, C++23, hyprwayland-scanner와 Aquamarine 개발 의존성이 있는 호스트에서 라이브러리를 임시 빌드하고 회전·잠금·롤백·크기 변경과 부분 갱신을 검사한다.

이 경로는 `third_party/omarchy.lock.json`의 SHM 실험용 0.15.1 조합과 분리돼 있다. 0.14 GPU 소스는 Weston의 DMA-BUF v3 형식과 modifier를 읽는다. `AQ_SHM_ONLY` 하나를 지우는 방식으로 두 빌드를 섞지 않는다. 게스트 GPU 출력과 [Weston → Termux:X11의 AHB 드라이버](../experiments/termux-x11-ahb-wsi/README.md)는 별개다.

setup09는 **원본 번들의 ARM64 바이너리**를 사용한다. 실험 패치와 AHB는 자동으로 설치되지 않는다. 실기기 수락 전에는 별도 ARM64 빌드에서 원본과 후보를 동일 조건으로 교차 실행하고 다음을 확인한다.

1. DMA-BUF 전송 협상, 초기 화면과 창 이동·크기 변경·절전 복귀 후 픽셀 정합성.
2. 정지 화면과 스크롤을 분리해 실제 표시 간격, 입력 누락, CPU, 온도, 배터리 소모를 각 구성에서 최소 5회 기록.
3. 한글 입력·저장·다시 열기, 브라우저와 동시 작업, 앱 종료 후 세션 생존, 감독 프로세스 종료와 재시작. Electron 재실행 시 세션이 종료됐던 사례는 별도 재현이 필요하다.
