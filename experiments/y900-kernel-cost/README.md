# Y900에서 커널 경계를 오가는 비용 줄이기

대상은 Lenovo TB522FU에서 Termux로 실행하는 Arch ARM64 개발 환경이다. 커널 교체와 커널이 이미 제공하는 기능의 활용을 분리했다. 성능 측정은 Linux x86_64 호스트에서 했다. [ARM64 계측 커널](../y900-gki/README.md)은 QEMU에서 부팅해 동작만 검증했다. setup09, 기기 커널, 기존 Git 저장소 설정은 바꾸지 않는다.

## 1. 파일 변경 감지: Git이 파일마다 PRoot를 깨우는 비용

[Termux PRoot의 필터](https://github.com/termux/proot/blob/7266fb3e8516535682f5a9c8f3a7e70f6506eddb/src/syscall/seccomp.c#L350-L415)는 seccomp 가속이 켜져도 `newfstatat`, `statx`, `openat` 등 경로 처리가 필요한 호출을 추적한다. [경로 변환](https://github.com/termux/proot/blob/7266fb3e8516535682f5a9c8f3a7e70f6506eddb/src/syscall/enter.c#L2487-L2506)은 앱의 `stat`을 단순한 커널 내부 작업으로 끝낼 수 없게 한다. 공개 SM8750 커널에서 `SECCOMP_RET_TRACE`는 [ptrace 이벤트](https://github.com/lenovo-basements/android_kernel_lenovo_sm8750/blob/210981a0ad749c30080b853d31bc009d9db0592d/kernel/seccomp.c#L1242-L1256)를 발생시키고, [ptrace_stop](https://github.com/lenovo-basements/android_kernel_lenovo_sm8750/blob/210981a0ad749c30080b853d31bc009d9db0592d/kernel/signal.c#L2347-L2363)은 추적자에게 알리고 `schedule()`로 제어를 넘긴다. 이 소스는 기기에 적재된 바이너리와 동일하다고 확인한 것이 아니다.

실험은 추적·경로 변환을 끄지 않고 호출 자체를 줄인다. Git의 [Linux FSMonitor](https://github.com/git/git/blob/v2.55.0/compat/fsmonitor/fsm-listen-linux.c#L414-L433)가 커널 `inotify` 이벤트를 모은다. Git은 직전 토큰 이후 바뀐 경로를 받아 인덱스에서 다시 검사한다. 번들 `0.1.1`의 `/usr/bin/git`은 ARM64 Git 2.55.0이며 실제 ELF에서 `feature: fsmonitor--daemon`, `compat/fsmonitor/fsm-listen-linux.c`, `inotify_init1`을 확인했다. SHA-256 `83ac7a82150b3c8dc03830ab10e3dd1500b54ad9d5f02cbf4f95da65afc326ce`. 기능 포함은 Android에서의 동작 증명이 아니다.

### 측정 범위와 결과

[원자료](linux-x86_64.json) · Linux 7.2.8 x86_64, Git 2.56.0, CPU 32개, 시작 부하 평균 3.08/3.12/4.34. 동일한 임시 저장소에 64개 디렉터리와 4,096개 파일을 만들고 모두 스테이징했다. 커밋은 만들지 않았다. 세 조건의 인덱스를 분리하고 각각 두 번 예열했다. 한 파일씩 원자적으로 교체하고 실행 순서를 순환하면서 `git status --porcelain=v1 -uno -z`를 조건별 7회 실행했다. 매번 전체 출력과 수정된 파일명을 독립적으로 생성한 정답과 대조했다. 측정 21회 오류·불일치 0건. 같은 라운드에서 반환한 바이트 수도 같다.

| 실행 조건 | 명령 전체 중앙값 (최소–최대) | 자발적 문맥 전환 중앙값 |
|---|---:|---:|
| PRoot, 전체 검사 | 20.95 ms (19.82–22.22) | 4,627 |
| PRoot, 실행 중인 호스트 FSMonitor 사용 | 4.86 ms (4.69–5.21) | 476 |
| 네이티브 Git, 전체 검사 | 2.83 ms (2.63–3.05) | 14 |

별도 Trace2 실행에서 `preload/sum_lstat`은 전체 검사 4,096회, 감시 사용 1회였고 `refresh/sum_lstat`은 양쪽 모두 1회였다. 이는 Git 내부 계수이지 커널 추적 횟수가 아니다. 문맥 전환은 회수된 자식의 `getrusage` 차이로 상주 데몬은 제외된다. 네이티브 전체 검사와 PRoot 전체 검사 간 중앙값 차이는 18.11 ms다. 감시로 줄어든 16.09 ms는 그 차이보다 작으며, 여기에 파일 검사 자체의 감소도 포함된다. 수치 전체를 스케줄러 비용으로 귀속할 수 없다.

이 실험은 이미 감시 중인 로컬 저장소의 **추적 파일 상태 조회**만 다룬다. 첫 스캔, 데몬 기동·유휴 전력, 미추적 파일 탐색, 컴파일·앱 실행·화면 지연, Android는 측정하지 않았다. `-r /`는 동일 Git으로 추적 비용을 비교하기 위한 조건이며 Arch 게스트의 경로 바인딩을 대체하지 않는다. `core.fsmonitor`는 명령 단위로만 설정한다.

### 호스트 재현

Linux용 Git의 `git version --build-options`에 `feature: fsmonitor--daemon`이 있어야 한다. 신뢰할 수 있는 로컬 PRoot 실행 파일과 짧은 개인 임시 경로를 지정한다. 파일·객체에 필요한 inode가 부족한 tmpfs와 공유 저장소는 피한다. 이 실험은 샌드박스가 아니다.

```sh
scratch=$(mktemp -d "$HOME/.om-b.XXXXXX")
TMPDIR="$scratch" python3 -B experiments/y900-kernel-cost/git_status.py --proot /absolute/path/to/proot
rmdir "$scratch"
```

호스트 빌드는 [기존 PRoot 소스 핀과 패치](../../docs/superpowers/plans/2026-10-09-termux-fresh-guard-ime-plan.md) 기준이다. `termux/proot` 커밋 `7266fb3e8516535682f5a9c8f3a7e70f6506eddb`, codeload SHA-256 `428c7f9dbb3178bf58956dfbb28449582193f45d2a2bec48851731fe56b525bf`. `termux/proot-exitkill.patch`, `termux/proot-string-declarations.patch` 적용 뒤 호스트 glibc의 `SYS_SECCOMP` 선언 충돌을 피하려고 `src/compat.h`에서 해당 매크로 검사 직전에 `<signal.h>`를 포함했다. libtalloc과 GCC를 사용해 아래 명령으로 빌드했다. 별도 `-v 1` 실행에서 seccomp 가속 활성화를 확인했다.

```sh
make -C src -j4 CC=/usr/bin/gcc HAS_LOADER_32BIT= \
  LOADER_CFLAGS='-fPIC -ffreestanding -fno-jump-tables -fno-asynchronous-unwind-tables'
```

태블릿에서는 중첩 PRoot를 띄우지 않는다. 먼저 Arch 쪽에서 별도 임시 저장소와 동일 Git 버전으로 감시 기능, Unix 소켓 경로 길이, `inotify` watch 한도, 에디터 저장·이름 변경·삭제·데몬 재기동 후 전체 검사와의 일치를 확인한다. 한 건이라도 누락되면 채택하지 않는다. 실제 개발 폴더에서 미추적 파일을 포함한 IDE 갱신과 유휴 소비까지 개선되는지 별도로 비교한다. PRoot 밖에서 프로젝트의 임의 명령이나 Git hook을 실행하는 서비스는 만들지 않는다.

## 2. 컴파일: PRoot를 나눌 것인가, 호출을 줄일 것인가

**이번 호스트 실험에서는 GCC의 시스템 헤더 경로 조회를 줄이는 쪽이 유리했다.** [PRoot 이벤트 루프](https://github.com/termux/proot/blob/7266fb3e8516535682f5a9c8f3a7e70f6506eddb/src/tracee/event.c#L390-L434)는 하나의 `waitpid` 루프에서 여러 자식의 추적 이벤트를 처리한다. 같은 루프에 컴파일 작업을 늘리는 방법, 여러 루프로 분산하는 방법, GCC가 호출하는 `readlink` 자체를 줄이는 방법을 비교했다.

[측정 코드](compile_queue.py) · [64회 원자료](compile-linux-x86_64.json). Linux 7.2.8 x86_64, GCC 16.2.1, 시작 부하 평균 2.76/3.84/4.39. 논리 CPU 32개 중 서로 다른 물리 코어 8개에 실험 프로세스만 제한했다. 다른 작업을 중지하지 않았다. 위에서 빌드한 PRoot 소스의 `path`, `execve`, `extension/fake_id0`에 있는 C 파일 32개를 `-O2 -MD`로 다시 컴파일했다. `make` 또는 PRoot 실행부터 모든 컴파일 종료까지를 측정했다. 링크·설치·편집기 반응은 포함하지 않는다.

| 비교 조건 | 기본값, ms | `-fno-canonical-system-headers`, ms |
|---|---:|---:|
| 단일 PRoot `-j2` | 1,007.1 (977.8–1,026.6) | 733.6 (719.5–854.8) |
| 단일 PRoot `-j8` | 445.3 (428.3–468.8) | 274.4 (257.2–283.3) |
| 네이티브 `-j8` | 186.7 (182.9–198.3) | 185.6 (181.7–191.6) |

각 셀은 8회 중앙값(최소–최대)이다. 별도 프로파일 실행으로 예열한 뒤 각 쌍의 선후를 바꿨다. 매회 32개 `.o`와 32개 `.d`를 제거한 뒤 다시 만들고, 종료 상태·빈 로그·파일 크기·전체 산출물 해시가 일치하는지 확인했다. 64회 실패 0건. 단일 PRoot에서 두 병렬도 모두 8쌍 전부 시간이 줄었으며, 네이티브는 차이가 측정 변동 범위 안이었다. `-j8`에서 줄어든 171.0 ms는 네이티브와의 기존 차이 258.6 ms보다 작다. 이 조건에서 총 CPU 시간 중앙값도 1,961 → 1,572 ms로 감소했다.

- **추적 비용:** 별도로 `path/path.c` 한 파일을 `proot -r / -v 5`로 컴파일했다. `cc1`의 `sysenter start: readlink`가 2,265 → 10회, GCC 드라이버 포함 2,281 → 26회였다. `openat`은 두 조건 모두 699회다. 전체 빌드의 자발적 문맥 전환 중앙값은 `-j8`에서 177,725 → 44,723회였다. 이는 경로 조회 감소를 뒷받침하지만 절감 시간 전체를 특정 시스템콜이나 CPU 실행 대기에 귀속할 수는 없다. 호스트에서 `sched_schedstats=0`이므로 `schedstat`의 실행 시간만 참고했다.
- **분산 비용:** 같은 4개 작업 묶음을 각각 `-j2`로 실행했다. 한 PRoot에서 셸이 4개 make를 시작하면 454.1 ms(442.0–475.3), 호스트가 4개 PRoot를 시작하면 395.4 ms(364.5–414.0)였다. 총 CPU 시간은 반대로 1,952 → 2,220 ms였다. 실행 방식도 달라지므로 이벤트 루프만의 효과로 해석하지 않는다. 세션의 소유권·종료 관리까지 바꿔야 해서 기본 분산은 권하지 않는다.
- **전역 적용 금지:** `alias → real` 디렉터리 링크를 만들고 `-isystem /절대경로/alias`로 `__FILE__`을 반환하는 헤더를 포함하자, 기본값은 `real/source.h`, 후보는 `alias/source.h`로 끝났다. 실제 오브젝트와 `.d`도 달라졌다. 절대 경로·별칭·재현 빌드에 의존하는 프로젝트는 별도 검사해야 한다. 이번 결과는 GCC 한정이며 Clang이나 다른 언어의 빌드로 확대할 수 없다.

```sh
# 위에서 호스트용 PRoot를 빌드한 src 디렉터리를 지정한다. 신뢰하는 소스에만 사용한다.
scratch=$(mktemp -d "$HOME/.om-build.XXXXXX")
TMPDIR="$scratch" taskset -c 0-7 python3 -B experiments/y900-kernel-cost/compile_queue.py \
  --src /absolute/path/to/proot/src
rmdir "$scratch"
```

이 하네스는 `/usr/bin/gcc`, `/usr/bin/make`, libtalloc 헤더와 위 호스트 빌드의 `build.h`를 사용한다. `-r /`로 실제 Arch 컨테이너의 바인딩을 흉내 내지 않는다. 번들 패키지 목록과 setup09 개발 도구 목록에는 GCC와 make가 없어 기존 기기의 컴파일러 유무와 버전부터 확인해야 한다. 기기에서는 실제 게스트 안에서 같은 프로젝트로 기본값과 후보의 산출물, 증분 빌드, 입력 지연, 온도를 교차 측정한다. 중첩 PRoot는 쓰지 않는다.

### GCC 설정을 바꾸지 않고 PRoot 자체를 고치는 경우

[실험용 PRoot](../y900-proot/README.md)는 마지막 링크를 따라가지 않을 때 추적자 자신의 중복 `lstat`과 경로 재조립을 줄인다. ARM64 가상 머신에서 동일한 9개 `readlinkat` 이벤트를 처리할 때 대상 링크의 추적자 `lstat`은 16회에서 8회로 줄었다. 이 수는 시간 단축률이 아니다. 실제 호스트 컴파일은 16쌍 중 13쌍에서 후보가 앞섰지만 변동 범위가 겹쳤다.

## 3. 그래픽: GPU 작업 완료를 누가 기다리는가

번들에 대응하는 `Hyprland/src/render/gl/GLRenderbuffer.cpp:153–161`은 DMA-BUF를 내보내도 매번 `glFinish()`로 기다린다. `aquamarine/src/backend/Wayland.cpp:789`의 전체 화면 갱신과는 별개다. [공개 KGSL 모듈](https://github.com/lenovo-basements/android_kernel_lenovo_sm8750-modules/blob/e1f324632d70b2427751820cd48eefc45baab0ce/qcom/opensource/graphics-kernel/kgsl_sync.c#L296-L325)은 fence를 `sync_file`로 만들고 [FD를 반환](https://github.com/lenovo-basements/android_kernel_lenovo_sm8750-modules/blob/e1f324632d70b2427751820cd48eefc45baab0ce/qcom/opensource/graphics-kernel/kgsl_sync.c#L515)한다. 그래서 드라이버를 새로 쓰기 전에 기존 EGL → Aquamarine → Weston으로 완료 신호를 전달할 수 있는지 확인할 수 있다.

[기존 실험](../hyprland-export-fence/README.md)을 부분 갱신 후보에 합쳐 보니, 신호를 Weston에 넘길 수 없는 경우 `sendCommit → wl_display_flush → poll` 순서였다. 이 순서에서는 부모가 미완성 버퍼를 먼저 읽을 수 있다. 수정한 후보는 전달할 수 없으면 버퍼 잠금·attach 전에 기다린다. [커널의 `sync_file_poll`](https://github.com/lenovo-basements/android_kernel_lenovo_sm8750/blob/210981a0ad749c30080b853d31bc009d9db0592d/drivers/dma-buf/sync_file.c#L191-L204)은 성공과 실패 모두에 읽기 가능 신호를 줄 수 있다. 따라서 로컬에서 기다린 경우 `SYNC_IOC_FILE_INFO`의 완료 상태도 확인한다. 시간 초과 또는 오류 시 FD를 버퍼에 돌려주고 커밋하지 않는다. 신호를 만들지 못한 렌더러의 `glFinish()`는 유지한다. 이미 패치한 과거 트리를 그대로 재사용하지 않는다.

```sh
python3 -B -m tools.prepare_y900_gpu --fetch --damage --output build/y900-sync
python3 -B experiments/hyprland-export-fence/apply.py build/y900-sync/Hyprland
python3 -B experiments/hyprland-export-fence/apply-aquamarine-handoff.py build/y900-sync/aquamarine
python3 -B experiments/hyprland-export-fence/test_apply.py
cmake -S build/y900-sync/aquamarine -B build/y900-sync-build -DCMAKE_BUILD_TYPE=Release
cmake --build build/y900-sync-build --parallel 8
ctest --test-dir build/y900-sync-build -R '^(attachments|output)$' --no-tests=error --output-on-failure
```

`sources.json`은 두 fence 패치를 수동으로 적용하기 **이전**의 소스만 기록한다. 호스트에서 위 두 소스 변환, Aquamarine 빌드, CTest와 `native/omarchy/y900/test_presentation.cpp`를 확인했다. Hyprland ARM64 빌드와 실기기에서의 동기화는 미검증이다. GPU 실험은 같은 드라이버와 화면 설정에서 원본 → 부분 갱신만 → 부분 갱신과 fence 전달을 비교한다. 정지 화면은 실제 SurfaceFlinger 제출·CPU·소비 전력, 동작 중은 입력→표시 지연·프레임 간격·잘못된 픽셀·FD 누수를 기록한다. CPU 대기를 부모로 옮긴 것만으로 개선이라 판단하지 않는다.

### GPU 완료 신호가 늦을 때: 실험 후보 배포 보류

최신 후보는 해당 버퍼가 explicit sync를 지원하는 표면에 DMA-BUF로 제출된 뒤에만 `canHandoffPresentationFence()`를 허용한다. 지원하지 않는 부모에서는 렌더러가 `glFinish`를 유지한다. 모의 Wayland 서버가 프로토콜을 제공할 때 두 번째 제출의 FD가 attach보다 먼저 도착했고, 버퍼 재설정 뒤에는 전달이 비활성화됐다. 이 시험은 FD의 전송 순서만 검증한다.

이미 생성한 fence를 전달하지 못하면(예: FD 복제 실패) 여전히 예외 경로가 남는다. `apply-aquamarine-handoff.py`의 로컬 대기 경로에서 `poll`이 시간 초과되거나 fence가 실패하면 attach 이전에 커밋을 거절한다. 이때 새 프레임 콜백도 등록되지 않는다. Hyprland `Renderer.cpp:2447–2460`의 롤백과 전체 damage만으로는 가변 프레임 모드에서 다시 그리기가 보장되지 않는다. 로컬 Wayland 서버에서 신호를 늦게 전달한 뒤 세 번 왕복해도 제출 1건, 대기 중인 프레임 콜백과 재시도 모두 0건임을 확인했다.

[호스트 실험](fence_wakeup.cpp)은 `eventfd`와 모의 `SYNC_IOC_FILE_INFO`를 사용한다. 거절된 fence에 `EPOLLONESHOT`을 걸고 준비되면 감시를 해제한다. 성공이면 기존 버퍼로 재시도하고, 영구 오류면 실패한 fence를 버리고 다른 버퍼를 제출한다. 두 경우 모두 Aquamarine의 `scheduleFrame`과 실제 idle `timerfd`를 거쳐 두 번째 제출에 성공했고 재시도는 남지 않았다.

```sh
bash experiments/y900-kernel-cost/check_fence_wakeup.sh \
  build/y900-sync/aquamarine build/y900-sync-build
```

이 감시는 **실험 프로그램에만** 있다. 실제 GPU·Hyprland가 아닌 테스트 서버와 Aquamarine의 상호작용을 검증했다. 기존 1초 동기 대기를 없앤 것도 아니다. 실제 적용에는 비동기 감시 등록, 출력 파괴·버퍼 변경 시 해제, 늦은 이벤트의 세대 검사, 영구 오류 시 재렌더와 반복 실패 제한이 필요하다. setup09에는 이 실험을 넣지 않는다.

### Weston을 경유하지 않는 표시 실험

[직접 X11 표시](../y900-direct-x11/README.md)는 Aquamarine의 SHM 스왑체인 버퍼를 전용 Xvfb 창에 연결한다. 전체·부분 갱신과 버퍼 재사용을 픽셀 단위로 확인했다. 실제 데스크톱의 입력·창 관리나 GPU 버퍼를 대체하지 않으며, MIT-SHM 경로를 DMA-BUF/AHB의 성능 대조군으로 간주하지 않는다.

## 4. 커널을 바꿀 조건

[이전 Y900 기록](../../build/diagnostics/bootloader-weston-version-20261114-01/receipt.json)의 `flash.locked=1`, `verifiedbootstate=green`, `vbmeta.device_state=locked`는 측정 당시의 상태다. 최신 실기기 상태는 미확인이다. [공개 GKI 설정](https://github.com/lenovo-basements/android_kernel_lenovo_sm8750/blob/210981a0ad749c30080b853d31bc009d9db0592d/arch/arm64/configs/gki_defconfig)의 해시는 [저장소 핀](../../docs/research/tb522fu-kernel-followup.json)과 일치한다. `CONFIG_MODULE_SIG_PROTECT=y`만으로 모든 외부 모듈이 금지된다고 단정할 수는 없다. 그러나 현재 기기에 자작 부팅 이미지나 KGSL 교체 모듈을 적재할 승인된 경로는 확인되지 않았다. [기존 조사](../../docs/research/2026-11-13-graphics-acceleration-recheck.md)의 보드 DT·펌웨어 대응 문제도 남아 있다.

### 스케줄링 대기와 선점 구분

[빌드 실행기](../y900-scheduling/README.md)는 게스트의 허용 CPU 집합을 보고 GNU make의 기본 작업 수와 nice를 조정한다. 기존 병렬도나 jobserver는 유지한다. 원본 빌드와 비교할 때는 같은 프로젝트와 화면 상태에서 다음 자료를 수집한다.

[15초 캡처 설정](scheduler.pbtxt)은 원본 Android 커널에서 사용 가능한 Perfetto 소스를 요청한다. [분석 SQL](runqueue.sql)은 스레드 인스턴스별로 깨워진 뒤의 대기, 선점 후 대기, 원인 미상 대기를 나눈다. 연속된 다음 상태가 실제 `Running`인 구간만 집계한다. `sched_waking`은 깨우기 시작 시점이어서 순수 실행 큐 대기 외에 깨우기 처리도 포함할 수 있다. `over_120hz_interval`은 120Hz 한 주기보다 긴 대기 횟수이며 누락 프레임 수가 아니다.

```sh
study=experiments/y900-kernel-cost
trace_processor_shell query --format csv -f "$study/runqueue.sql" "$study/sample-scheduler.ftrace"
```

Perfetto v60에서 [합성 입력](sample-scheduler.ftrace)의 Hyprland 깨우기 10ms, 선점 2ms, make 선점 1ms를 분리했고 마지막 미완료 대기는 제외했다. 이 수치는 분석기 테스트용 정답이다. 실제 기기에서는 빌드 전후 앱 정보가 기록될 수 있으므로 로컬에서만 캡처한다. 기기와 세션을 확인한 후에만 다음 명령을 실행한다. 파일은 매번 새로 만든다.

```sh
trace=$(mktemp "$HOME/.om-sched.XXXXXXXX")
adb -s "${ANDROID_SERIAL:?}" shell -T perfetto --txt -c - -o - < "$study/scheduler.pbtxt" > "$trace" &&
  trace_processor_shell query --format csv -f "$study/runqueue.sql" "$trace"
```

이 캡처는 아직 실기기에서 실행하지 않았다. 누락 이벤트·버퍼 덮어쓰기·스레드명 변경·프레임 자료 부재를 확인한다. 조회 결과가 없으면 대기가 0이라는 뜻이 아니다.

1. 빌드와 편집기 입력을 겹쳐 Perfetto의 `sched_waking`→`sched_switch`와 프레임 타임라인을 정렬한다. GPU 완료 대기와 실행 가능하지만 CPU를 못 받은 시간을 분리한다. 읽을 수 없으면 그 구간은 미판정이다.
2. 실행 대기가 프레임 예산을 반복해서 넘으면 먼저 빌드 병렬도와 백그라운드 작업 우선순위를 비교한다. 메모리 압박·페이지 회수와 겹치면 동시 작업량을 조절한다. 열 제한 해제나 클럭 고정으로 결과를 만들지 않는다.
3. 커널 내부 대기 문제가 남고 동일 펌웨어와 복구 수단을 갖춘 별도 개발 기기가 확보된 경우에만 스케줄러·KGSL 변경을 하나씩 비교한다. 기존 Y900의 부트로더 잠금 해제, 플래시, 권한·보안 정책 변경은 이 실험에 포함하지 않는다.
