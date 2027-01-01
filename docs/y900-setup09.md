# Y900용 setup09: 설치와 검증

setup09는 새 Termux 설치용이다. 기존 컨테이너를 지우거나 실행 중인 세션의 바이너리를 바꾸지 않는다. 기기에서 작업을 저장한 뒤 설치 상태를 먼저 확인한다. 기존 런타임이 다르면 설치를 중단하고 별도의 런타임 마이그레이션이 필요하다.

## 호스트에서 준비

저장소 루트에서 실행한다. `build/`는 로컬 캐시이므로 Git만 받아서는 패키지와 서명 파일이 없다. 기존 캐시 대신 다음 setup08 압축본 하나를 입력으로 쓸 수 있다. SHA-256은 `3065a167a117607f561c87ff0e005096d11000bc5afa4530f90551dd4e28d388`이다. 이 파일에서 Python 코드는 가져오지 않는다.

```sh
mkdir -p build/deliverables/apps-09
python3 tools/package_termux_omarchy_setup.py \
  --payload-archive build/deliverables/Omaroid-Termux-native-setup-20261009-08.tar.gz \
  --output build/deliverables/apps-09/Omaroid-Termux-native-setup-09
```

원본 패키지 캐시가 모두 있으면 `--payload-archive`를 생략한다. 같은 이름의 출력은 덮어쓰지 않는다. 새 경로로 두 번 생성한 `.tar.gz`는 `cmp`로 비교할 수 있다. 임시 공간 분리·배율 선택·앱 실행 수정을 포함한 apps-09 빌드는 42,003,436바이트, SHA-256 `eaf86cd6ba4f0ab65b3f2c0f963cbb8c010f15972c504a77b831560e7becea9a`이다. 이전 setup09와 파일 이름이 같으므로 해시를 확인한다.

[별도 base bundle](https://github.com/BlackFireAlex/omarchy-android/releases/download/v0.1.1/omarchy-android-aarch64-0.1.1.bundle.tar)은 1,181,941,760바이트다. 압축본 생성만으로 이 번들이 검증되는 것은 아니다. 설치기와 같은 검사로 내부 파일, 패키지 목록과 해시를 확인한다.

```sh
python3 -B - <<'PY'
from pathlib import Path
from termux.omarchy_install import Bundle, RuntimeSources
root = Path('build/deliverables')
RuntimeSources(root / 'apps-09/Omaroid-Termux-native-setup-09')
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

`omaroid`는 마지막 JSON의 `status`가 `ready`일 때만 성공 코드로 끝난다. `omaroid stop`은 `stopped`를 확인한다. 실패하면 `reason`과 `omaroid status`를 기록한다. `x11-exited`, `weston-exited`, `hyprland-exited`는 감독 프로세스가 종료를 관찰한 구성 요소이며 최초 원인을 확정하는 코드는 아니다.

### 사용 중 앱과 화면 조절

- `omaroid refresh`로 마지막 세션의 요청값(`requestedRefreshMhz`)과 다음 시작값(`nextStartRefreshMhz`)을 확인한다. 단위는 mHz다. `omaroid refresh 120`으로 120 Hz를 요청하거나 `omaroid refresh 60`으로 기본값을 복원한다. 90과 144도 선택할 수 있다. 실행 중인 앱을 닫거나 Android 설정을 바꾸지 않는다. 작업을 저장한 뒤 `omaroid stop && omaroid`로 새 세션을 열 때 Weston과 게스트에 함께 반영된다. 지원 여부와 실제 표시 속도는 별도다.
- `omaroid status`가 `ready`이면서 `recovery: save-and-close-busy-apps`이면 먼저 작업을 저장한다. 빌드나 압축 해제가 끝나기를 기다리거나 임시 파일을 사용하는 앱을 정상 종료한 뒤 `resourcePressure`가 `null`로 돌아오는지 확인한다. 경고가 남아 있으면 `omaroid stop`은 앱에 종료 신호를 보내지 않고 `resource-pressure`를 반환한다. 앱을 닫아도 경고가 계속되면 작업을 저장하고 태블릿을 재부팅한 뒤 `omaroid`를 실행한다. `lr` 아래 파일이나 소유권 기록을 직접 삭제하지 않는다.
- `omaroid scale`은 마지막 세션의 요청값·Hyprland 보고값과 다음 시작값을 구분한다. `omaroid scale 1.5`로 다음 세션의 배율을 지정하고 `omaroid scale 1.75`로 기본값을 복구한다. Android 해상도와 사용자 Lua는 건드리지 않는다. 사용자 설정에서 `OMARCHY_SCALE`을 무시하거나 출력 크기에 맞춰 배율이 조정되면 실제 값은 다를 수 있다.
- 앱의 `TMPDIR`·`TMUX_TMPDIR`은 `/run/omaroid-tmp`, 세션 소켓은 `/run/user/1000`이다. 임시 데이터는 별도 바인드로 노출한 짧은 `lr/app-tmp`에 있고 그 안은 감독 프로세스의 삭제 장부에 넣지 않는다. 앱별 보안 샌드박스는 아니다. 코어 소켓·디렉터리의 소유자와 inode는 계속 확인한다. 관리 대상은 64 MiB, 일반 파일·FIFO 256개, 깊이 64, 탐색 항목 4,096개 한도를 유지한다.
- `shellReady`는 소유한 Hyprland가 보고한 배경과 바 레이어를 확인한다. 조회에 실패하면 `shellProbeConfirmed: false`다. 셸이 준비되지 않아도 그래픽 세션을 종료하지 않는다.

`omaroid graphics`는 설치된 파일 해시와 현재 프로세스에서 보이는 DMA-BUF FD 수를 구분한다. `null`은 관측 불가, `0`은 관측 시점에 해당 FD가 없었다는 의미다. FD 수나 요청 주사율로 화면 출력 FPS를 판단하지 않는다. v0.1.1 번들의 기준 파일:

- `hyprland/bin/Hyprland`: `c1f642c12b11e503eb3ab9e39468b1e017d36c91c736171ef04567740ca514b9`
- `aquamarine/lib/libaquamarine.so.0.14.0`: `8a2a2cbe95a56b16ec986acf8ba4e8d6b5c737f607ff3482c62c759983ee135e`

`omaroid recover`는 정상 세션에는 일반 시작·복귀 경로를 쓴다. 같은 부팅에서 정리 중 실패했다면 기존 감독 프로세스가 자식 종료를 확인하고 로그나 자원 정리까지 도달한 경우에만 해당 감독 프로세스에 재시도를 요청한다. 자식이 모두 종료됐다는 증거를 확인한 뒤, 앱 임시 폴더와 종료 중 새로 쓰거나 교체된 앱 파일·FIFO는 삭제하지 않고 `~/.local/share/omaroid/.exit-quarantine-*`에 보관한다. 빈 임시 폴더는 원래 inode일 때만 제거한다. `status`의 `exitQuarantine`·`bootQuarantine`에는 최근 보관 위치와 건수만 표시한다. 보관본은 자동 삭제하지 않으므로 장기 사용 시 용량을 확인한다. `cleanup-unconfirmed`가 반복되면 파일을 임의로 삭제하지 않는다. 감독 프로세스가 사라진 경우에는 재부팅 후 `omaroid`로 이전 부팅의 소유권 검사를 거친다.

## 기존 태블릿 업데이트

새 설치 절차와 병행하지 않는다. `setup09`의 `omarchy_setup.py`는 기존 런타임을 덮어쓰지 않는다. 기존 단축 명령이 작동하는 동안 작업을 저장하고 `omaroid stop`을 실행한다. `omaroid status`에서 `stopped`와 `terminationConfirmed: true`를 확인한 경우에만 진행한다.

새 설치 압축본과 별도로 이 소스 트리의 `termux/omarchy_runtime_update.py`를 준비한다. 압축을 풀고 `SHA256SUMS`를 확인한 setup09 디렉터리에서 다음을 실행한다. 업데이트 스크립트는 이 디렉터리의 모듈을 사용할 수 있도록 **같은 디렉터리**에 복사한다.

```sh
(
set -e
echo '7eee8d612b0e4521bbae421b18bbb82eba5b52e8ee425eb90f63c651cb6e2668  omarchy_runtime_update.py' | sha256sum -c -
python omarchy_runtime_update.py --sources .
python omarchy_terminal_install.py
omaroid doctor
)
```

이전 GPU·배율 세대와 setup09 복구판·세션 안정화판·오디오 수정판·검사 주기 수정판·그래픽 선택판·daily-09의 승인된 파일과 백업만 허용한다. 재부팅 시 `/data`의 장치 번호만 바뀌면 부팅 ID, UID, inode와 일관된 장치 번호 변경을 검증한다. 이전 설치에 부팅 ID가 없다면 업데이트 전에 같은 루트의 이전 부팅 정상 종료 기록이 필요하다. 종료 증거가 없으면 상태 파일을 직접 수정하지 않는다. 이미 적용한 경우 파일을 다시 쓰지 않는다. `UPDATE_UNKNOWN`이나 백업 불일치가 나오면 journal과 백업을 삭제하지 말고 중단한다. 런타임만 갱신되고 실행기 설치가 실패한 경우에는 기존 실행기가 새 해시를 거부하므로 실행기 설치 오류부터 확인한다.

## 앱 실행과 복구 검증 (apps-09)

[실기기 기록](../build/diagnostics/termux-x11-y900-apps-20261229-04/result.json) 기준, 기존 Y900에서 `profile-09 → daily-09 → apps-09` 업데이트와 백업 검사를 완료했다. 재부팅으로 `/data` 장치 번호만 바뀌는 경우는 호스트에서 모의했다. 이전 세션의 2시간 관찰은 업데이트 전에 40분간 정상 표본 9개를 얻고 세션 교체로 끝났다.

- 별도 임시 홈에서 VS Code 실행은 처음에 종료 코드 133, 웹 앱은 X11 초기화 오류로 실패했다. 기본 실행기가 게스트에 이미 지정된 Electron 정책을 반영하고 웹 앱은 Wayland를 쓰도록 고쳤다. **해당 게스트에서는 Chromium·Electron 샌드박스가 꺼져 있다.** 신뢰할 수 없는 프로젝트나 사이트를 열지 않는다.
- 수정 후 `omaroid-vscode`와 `omaroid-launch-webapp`을 번갈아 두 번씩 실행했다. 각 시험에서 Hyprland가 창을 표시한 것을 확인하고 16초 제한으로 시험 프로세스만 종료했다. 웹 앱은 외부 사이트가 아닌 루프백 주소다. 같은 세션과 주요 PID 6개가 유지됐다. `tmux` 서버를 세 번 열고 닫았고, `status`와 `doctor` 동시 조회 10쌍도 통과했다.
- 최종 세션에서 한 번 더 절전·복귀 후 같은 PID와 셸 레이어, 무음 재생, X11 시험 픽셀 변화를 확인했다. 잠금 화면 밖의 물리 패널·스피커와 실제 로그인은 확인하지 않았다.
- PRoot 안에서 감시용 FIFO 파일 생성·삭제 대신 Bash 파이프를 쓰고, 종료 대기 중인 자식이 없으면 좀비 검사 전용 `/proc` 순회를 생략한다. 전력과 발열 차이는 미판정이다. [하드웨어 디코드 검사](../experiments/hw-video-decode-stage0/README.md)는 별도 시험이며 Chromium의 재생 경로를 바꾸지 않는다.

## Y900 그래픽 선택과 원본 복귀

새 설치는 `stock`이다. `omaroid graphics`의 `recordedProfile`은 마지막 세션에 기록한 값이고 `nextStartProfile`은 다음 시작에 사용할 값이다. 이전 런타임의 기록에는 프로필이 없어 `null`일 수 있다. `binarySHA256`은 프로필과 관계없이 **원본** 파일 해시다.

- 검증한 별도 ARM64 파일이 준비된 Y900에서 `omaroid graphics y900-idle`을 실행하면 다음 시작부터 해당 조합을 사용한다. 실행 중인 세션이나 사용자 Lua 파일은 바꾸지 않는다. 사용자 설정을 읽은 다음 프로필이 `debug.vfr`만 켠다.
- 원본으로 돌아가려면 `omaroid graphics stock`을 실행한다. 어느 방향이든 열려 있는 앱에서 저장한 뒤 `omaroid stop && omaroid`로 다시 시작한다. 이미 정상 종료한 상태라면 `omaroid`만 실행한다. 선택한 조합의 파일이 없거나 변경돼 시작이 거부되면 `stock`을 선택할 수 있다. 원본에서 VFR만 따로 켜지 않는다.
- 선택 파일은 `$HOME/.local/share/omaroid/graphics-profile.json`이다. `y900-idle`은 같은 경로 아래 `graphics-y900/`(0700)에 `Hyprland`(0700), `libaquamarine-y900-idle-01.so.13`(0600), [hyprland.lua](../native/omarchy/y900/hyprland.lua)(0600)만 있을 때 선택할 수 있다. 세 파일 모두 소유권·권한·단일 링크·[고정 SHA-256](../termux/omarchy_commands.py)을 확인한다. 폴더는 게스트의 `/run/omaroid-y900`에만 연결한다. 별도 AHB 선택과 함께 쓰지 않는다. setup09 압축본에는 이 폴더가 없고, 같은 소스를 직접 빌드해도 해시가 다르면 거부한다.

별도 검증 묶음 `build/deliverables/apps-09/Omaroid-Y900-idle-01.tar.gz`(5,049,754바이트)가 있는 경우에만 아래 절차를 쓴다. 이미 설치한 태블릿에서는 다시 풀지 않는다. 기본 Termux의 개인 디렉터리에서 실행한다. 이 압축본은 저장소나 기본 번들에서 자동 다운로드되지 않는다.

```sh
(
set -e
umask 077
archive="$PWD/Omaroid-Y900-idle-01.tar.gz"
echo "1a1d7470f0ca450af0528cad3c73b6557c7195c5a2f96de0a01b94130741939f  $archive" | sha256sum -c -
cd "$HOME/.local/share/omaroid"
mkdir -m 700 graphics-y900
tar --keep-old-files --no-same-owner -xzf "$archive" --strip-components=1 -C graphics-y900
omaroid graphics y900-idle
)
```

### 기존 Y900에서 확인한 범위

2026-12-29에 기존 설치본을 업데이트한 뒤 `y900-idle → stock → y900-idle` 순서로 세션을 시작했다. 세 번 모두 `ready`였고, 프로세스가 실제로 읽어 들인 실행 파일·라이브러리와 VFR 설정(`true → false → true`)을 확인했다. 사용자의 `hyprland.lua`와 `looknfeel.lua`, 원본 그래픽 파일의 해시는 바뀌지 않았다.

마지막 세션에서 Android 절전·복귀를 5회 반복했다. 다섯 번 모두 세션과 주요 PID 6개가 유지됐고 `status`·`doctor`, 유휴 후 무음 재생, 게스트 패널 조회, 아래의 X11 최종 색 검사를 통과했다. 보안 잠금은 유지했다. Android 화면의 실제 표시, 스피커 음질이나 물리 입력을 확인한 결과는 아니다. [프로필 전환과 절전 검사 기록](../build/diagnostics/termux-x11-y900-profile-20261229-03/result.json)

## 유휴 상태에서의 세션과 소리

- 감독 프로세스는 화면 프로세스의 종료 여부를 250 ms마다 확인한다. 정상 사용 중 `/proc` 전체와 세션 파일을 대조하는 검사는 약 1초마다 한다. 종료 요청은 다음 주기까지 기다리지 않고 즉시 깨워 소유권과 파일 상태를 다시 확인한다. 화면 주사율은 바뀌지 않는다.
- PulseAudio 출력은 `module-sles-sink`(OpenSL ES, 48 kHz 스테레오)를 사용한다. 출력이 30초간 쓰이지 않으면 `SUSPENDED`가 정상이며, `omaroid status`는 `audioReady: true`, `audioOutput: owned-sles-unix`를 표시한다. 재생 중에는 `RUNNING`, 재생이 끝나면 `IDLE`로 돌아간다. 마이크와 TCP 서버는 열지 않는다.
- 게스트의 기존 오디오 패널 파일을 덮어쓰지 않는다. 세션 시작 시 전용 디렉터리에 만든 패널 모듈 사본만 PRoot에 연결한다. Omarchy 터미널의 `omarchy-proot-audio status`는 볼륨·음소거·출력 가능 여부를 순서대로 반환한다. 마지막 값이 `1`이어야 한다.
- `audioReady: false`여도 `xReady`와 `hyprlandReady`가 참이면 화면 세션이 종료됐다는 뜻이 아니다. 설치된 Termux PulseAudio에 `module-sles-sink.so`가 있는지, 세션의 `audio.log`에 로드 오류가 없는지 확인한다. `no_close_hack=1`은 시험 중 복귀마다 파일 디스크립터와 스레드가 늘어 사용하지 않는다.

### 감독 프로세스와 오디오 후속 검사 (2026-12-29)

Y900의 기존 컨테이너를 두 번 업데이트했다. 먼저 프로세스 열거와 오디오 출력을 바꾸고, 다음으로 전체 검사 주기를 바꿨다. 각 단계에서 열린 창이 없는지 확인하고 정상 종료한 뒤 적용했다. 실행기와 런타임 백업을 보존했고 같은 업데이트를 다시 실행해 변경이 없음을 확인했다. 새 기기 설치 검증은 아니다.

- **감독 프로세스만 측정했다.** Y900에서 화면 프로세스를 `tests/test_omarchy_session_pressure.py`의 대역으로 바꾼 독립 세션을 5쌍 교대로 실행했다. 전체 검사 간격이 250 ms일 때 CPU 중앙값은 코어 하나의 7.56%, 약 1초일 때는 3.66%였다. 실제 데스크톱은 보안 잠금 화면 뒤에서 각 6초씩 5개 구간을 관찰했다. 변경 전 13.83%, 변경 후 3.83%였으나 세션을 교대로 측정하지 않았으므로 이 차이를 확정적인 개선율로 쓰지 않는다. 아래 전면 화면의 17개 프로세스 합계와도 비교하지 않는다.
- **오디오 수정판**에서 10분 32초 동안 35초 간격으로 상태를 19회 확인했다. 유휴 후 무음 재생 5회 모두 `SUSPENDED → RUNNING → IDLE`을 거쳤고 재생 직후마다 PulseAudio의 FD는 18개, 스레드는 8개였다. 게스트 패널 명령으로 볼륨 100→81, 음소거 켜기·끄기, 볼륨 100 복원을 확인했다. 첫 화면 복귀 직후 별도로 한 상태 조회 한 번은 토큰을 반환하지 않았고 원인은 확인하지 못했다.
- **최종 검사 주기 적용 후** 두 번 절전·복귀했다. 첫 시험에서 기기 안의 대기 명령이 호스트의 60초 제한을 넘겨 별도로 깨웠다. 두 번째는 호스트에서 약 40초 뒤 깨웠다. `CLOCK_BOOTTIME`과 `CLOCK_MONOTONIC`의 경과 시간 차이는 각각 약 45.5초, 25.5초였다. 단순 화면 꺼짐 외에 시스템도 일시 중단된 것을 확인했다. 두 번 모두 세션 토큰과 주요 PID 6개가 유지됐고 `status`·`doctor`는 `ready`였으며 유휴 후 무음 재생과 게스트 패널 조회가 동작했다. 두 번째 복귀 후 볼륨·음소거 변경과 복원도 확인했다. Wayland 검사 앱은 `frame.done=123`까지 진행했지만 보안 잠금 해제 뒤의 실제 표시와 스피커 청취는 별도 확인이 필요하다.

[측정 조건·원시 틱·절전 기록](../build/diagnostics/termux-x11-y900-idle-20261229-02/result.json)

## Y900 유휴 CPU 실측 (2026-12-29)

**기존 설치본에서 `debug:vfr`만 켜지 않는다.** 마지막 화면 갱신이 빠질 수 있다. TB522FU에서 `--idle` 빌드와 `debug:vfr=true`를 함께 시험했다. 기본 설치본과 게스트 설정 파일은 바꾸지 않았다. 이 측정은 선택 기능을 추가하기 전의 임시 세션에서 진행했다. 지금은 위의 `stock` 복귀 절차를 따른다.

1920×1280, 배율 1.67, 요청 120 Hz, 빈 작업공간에서 각 빌드별로 연속 렌더링과 변경 시 렌더링을 5회씩 번갈아 측정했다. 설정만 바꿔서는 렌더링이 재개되지 않는 경우가 있어 매번 작업공간을 1→2→1로 전환하고 두 화면이 표시된 것을 확인한 뒤 측정했다. 아래 수치는 **코어 하나를 100%로 본 고정 프로세스 17개의 CPU 합계**다. 기기 전체 사용률이 아니다.

| 빌드 | 연속 렌더링 중앙값 (범위) | 변경 시 렌더링 중앙값 (범위) | 변경 시 마지막 색 표시 |
|---|---:|---:|---:|
| 원본 0.14 | 89.5% (88.9–90.3) | 22.4% (21.7–22.7) | 0/5 |
| `--idle` | 93.9% (90.0–97.5) | 22.1% (21.2–22.6) | 5/5 |

CPU 감소는 연속 렌더링을 멈춘 효과다. 후보에서 Termux:X11이 약 46%에서 4%로 줄었고, 유휴 상태에서도 감독 프로세스는 약 12%를 썼다. 별도 프로파일에서 `/proc` 전체를 도는 `snapshot()`과 `reap_adopted_zombies()`가 큰 비중을 차지했다. 패치 자체의 CPU 절감은 확인하지 못했다. 두 빌드 자체를 교대로 실행한 비교가 아니며 Android 표시 주기도 모드에 따라 달랐다. [측정 조건·원시 틱·픽셀 검사](../build/diagnostics/termux-x11-y900-vfr-20261229-01/result.json)를 참조한다.

최종 표시 검사는 CPU 측정과 분리한다. 게스트에서 Wayland 개발 파일과 컴파일러가 있으면 다음처럼 빌드한다. `probe_last_frame.c`는 `native/omarchy/y900/`에서 가져온다.

```sh
xml=$(pkg-config --variable=pkgdatadir wayland-protocols)/stable/xdg-shell/xdg-shell.xml
wayland-scanner client-header "$xml" xdg-shell.h
wayland-scanner private-code "$xml" xdg-shell.c
cc -O2 -DNDEBUG probe_last_frame.c xdg-shell.c -lwayland-client -o probe-last-frame
./probe-last-frame
```

창 크기가 정해지면 녹색을 표시하고 3초 대기한 뒤 버퍼 교체 없이 콜백 120개를 요청한다. 마지막에 주황색을 한 번 제출한다. **종료 코드와 `frame.done=123`만으로는 성공이 아니다.** 입력 없이 창이 닫히기 전에 실제 Android 화면이 주황색으로 바뀌어야 한다. 실측에서는 각 표식 뒤 약 450 ms에 화면을 캡처해 창 안쪽의 RGB를 확인했다. 두 빌드 모두 콜백은 완료됐다.

Android가 잠겨 있을 때는 **게스트 → Hyprland → Weston → Termux:X11**까지만 따로 확인할 수 있다. `omaroid status`가 `ready`, `display`가 `:20`, X11이 1920×1280이고 게스트 작업공간에 다른 창이 없을 때 다음과 같이 실행한다. 게스트 홈에 위에서 만든 `probe-last-frame`을, Termux 현재 디렉터리에 [check_x11_frame.py](../native/omarchy/y900/check_x11_frame.py)를 준비한다. 다른 해상도·창 크기는 이 검사의 대상이 아니다.

```sh
set -o pipefail
proot-distro login --isolated --user omarchy \
  --bind=/data/data/com.termux/lr:/run/user/1000 \
  -e XDG_RUNTIME_DIR=/run/user/1000 -e WAYLAND_DISPLAY=wayland-1 \
  omaroid -- /home/omarchy/probe-last-frame | DISPLAY=:20 python -I -B check_x11_frame.py
```

검사 도구는 표식마다 약 450 ms 뒤 X11 좌표 (850, 550)의 한 픽셀을 읽는다. 두 색 모두 RGB 각 채널 차이가 12 미만이어야 한다. Android 잠금 화면이나 사용자 화면을 캡처하지 않으며, 실제 패널에 표시됐다는 증거도 아니다.

이 그래픽 비교에서는 터미널 자동 스크롤까지 확인했다. 이후 절전 검사는 위 후속 기록을 참고한다. 수 시간의 앱 사용, 입력 지연, 전력 소비는 아직 검증하지 않았다. 두 빌드에서 사용했던 이전 AAudio 런타임은 유휴 후 PulseAudio 소켓이 `EAGAIN`을 반환하면 `omaroid status`까지 실패했다. 위 OpenSL ES 변경과 오디오 상태 판정 수정은 이 측정 이후 적용했다.

## X11 없는 Android 출력 실험

[Surface Lab 09](../experiments/y900-android-output/README.md)은 기존 설치본과 별개로 `Hyprland → Aquamarine Android → Android Surface`를 실행한다. Weston·Termux:X11 없이 Omarchy 셸을 띄운다. 전용 홈, 한국어 입력기, 포인터 캡처, 게임패드 키 매핑, 출력 모드 전환, 확장·복제, Vulkan 게임과 별도 출력 오디오를 시험할 수 있다. 실사용 `apps-09`의 `omaroid graphics` 선택과 설치 파일은 변경하지 않는다.

[Lab 09 기기 검사](research/2026-12-29-y900-surface-lab-09.md)와 [Lab 08 성능 측정](research/2026-12-29-y900-surface-lab-08.md)을 구분한다. Lab 08의 소켓 직접 연결은 Android에서 거부됐다. APK와 실행기 모두 Binder 연결을 사용하는 Lab 09로 맞춘다. `--desktop`은 동봉된 APK와 설치본을 대조한다. `--devkit`은 별도 Arch 도구 모음을 연결하고 `--play`는 로컬 H.264 MP4를 영상 전용으로 연다. Super+B는 Firefox를 연다. 실사용 `apps-09`의 설정은 바뀌지 않는다.

[Lab 07 측정 기록](research/2026-12-29-y900-surface-lab-07.md)은 Y900의 `ImageReader`에 도달한 픽셀을 검사한다. 실제 패널 주사율, 물리 주변기기 지연, 별도 UID인 APK 연결이나 USB-C 모니터를 확인한 결과가 아니다. [Lab 02](research/2026-12-29-y900-surface-lab-02.md)의 [MediaCodec 시험](../experiments/hw-video-decode-stage0/VIDEO02.md)은 고정 영상 전용이며 일반 Chromium 동영상을 가속하지 않는다.

## GPU 경로와 유휴 전력 실험

```sh
python3 -m tools.prepare_y900_gpu --fetch --output build/y900-reference
python3 -m tools.prepare_y900_gpu --damage --output build/y900-damage
python3 -m tools.prepare_y900_gpu --idle --output build/y900-idle
bash native/omarchy/y900/check.sh
bash native/omarchy/y900/check.sh --idle
```

첫 명령은 원본 v0.1.1에 대응하는 GPU 소스와 패치를 해시 검증 후 준비한다. 각 출력의 `sources.json`은 컴파일 전 소스 기록이다. 두 후보 모두 Hyprland와 Aquamarine을 함께 빌드해야 한다. 라이브러리만 교체하지 않는다.

- `--damage`: 버퍼별 경과 프레임을 추적하고 변경 영역만 보낸다. 이 GPU 경로는 SHM 버퍼에 별도 DMA-BUF를 연결한다. Hyprland가 기본 DMA-BUF만 검사하면 렌더 직후 다른 버퍼를 꺼내고 롤백하면서 이력이 사라진다. Wayland 출력의 현재 스왑체인에 속하고 크기·형식이 맞는 SHM 버퍼는 그대로 제출한다. 렌더 초기화 실패 시에는 이력을 무효화한다.
- `--idle`: `--damage`에 더해 이미 표시한 GPU 버퍼에 명시적으로 빈 변경 영역만 들어오면 잠금과 `wl_surface.attach`를 생략한다. `frame` 요청과 `commit`은 유지한다. 첫 표시, SHM 대체 경로, 설정 변경, 변경 영역 미제공은 생략하지 않는다. 별도 fence 전달 실험과 합치지 않는다.

`check.sh`는 CMake, C++23, hyprwayland-scanner, wayland-scanner와 Aquamarine·Wayland 서버 개발 의존성이 필요하다. 실제 Aquamarine과 Hyprland의 `CDamageRing`, `ensureBufferPresent()` 본문을 모의 출력과 로컬 Wayland 서버에 연결한다. 서버는 파일 디스크립터를 받아 즉시 해제하며 GPU 픽셀을 읽지 않는다. 정지 후 부분 갱신, 콜백, 버퍼 잠금과 재사용을 검사하지만 실제 Weston의 콜백 전달이나 Y900의 CPU 절감은 검증하지 않는다.

이 경로는 `third_party/omarchy.lock.json`의 SHM 실험용 0.15.1 조합과 분리돼 있다. 0.14 GPU 소스는 Weston의 DMA-BUF v3 형식과 modifier를 읽는다. `AQ_SHM_ONLY` 하나를 지우는 방식으로 두 빌드를 섞지 않는다. 게스트 GPU 출력과 [Weston → Termux:X11의 AHB 드라이버](../experiments/termux-x11-ahb-wsi/README.md)는 별개다.

setup09는 **원본 번들의 ARM64 바이너리**를 사용한다. 실험 패치와 AHB는 자동으로 설치되지 않는다. 실기기 수락 전에는 별도 ARM64 빌드에서 원본과 후보를 동일 조건으로 교차 실행하고 다음을 확인한다.

1. DMA-BUF 전송 협상, 초기 화면과 창 이동·크기 변경·절전 복귀 후 픽셀 정합성.
2. 정지 화면과 스크롤을 분리해 실제 표시 간격, 입력 누락, CPU, 온도, 배터리 소모를 각 구성에서 최소 5회 기록.
3. 한글 입력·저장·다시 열기, 브라우저와 동시 작업, 앱 종료 후 세션 생존, 감독 프로세스 종료와 재시작. 별도 임시 홈에서 재실행은 확인했지만, 과거 Electron 종료 사례의 원인과 실제 사용자 프로필에서의 장시간 작업은 미확정이다.
