# SM8750 계측 커널 — ARM64 가상 머신 전용

Lenovo 공개 트리에서 `gki_defconfig`로 6.6.104-4k를 빌드하고 QEMU `virt`에서 부팅했다. `arch/arm64/boot/Image`는 **Y900용 boot.img가 아니다**. `virt`의 PL011, GIC와 가상 장치 트리로 시험했다. 실제 보드의 전원·저장장치·화면·KGSL·벤더 모듈은 시험하지 않았다. `arch/arm64/boot/dts/vendor`가 가리키는 `sm8750-devicetrees`도 소스에 없다. 부트로더 잠금 해제나 플래시 절차는 제공하지 않는다.

## 무엇을 측정하는가

[ptrace-wait.patch](ptrace-wait.patch)는 `kernel/seccomp.c`의 `SECCOMP_RET_TRACE` 경로에 `seccomp:seccomp_ptrace_wait`를 추가한다. 필터를 다시 실행하거나 추적자가 없는 경우에는 호출되지 않는다. 이벤트가 꺼져 있으면 시작 시각도 읽지 않는다. 켜져 있으면 `ptrace_event` 전후의 단조 시간 차이와 원래 시스템콜 번호를 기록한다. 경로나 인자, 필터 데이터는 수집하지 않는다. 기존 필터나 추적자 결정은 변경하지 않는다.

이 값은 **호출자 관점에서 추적자가 재개할 때까지 걸린 시간**이다. 추적자의 경로 변환뿐 아니라 두 프로세스의 스케줄링 대기와 다른 추적 대상에 밀린 시간도 포함한다. syscall 본체나 종료 정지는 포함하지 않는다. 여러 스레드의 대기를 더하면 벽시계 시간을 넘을 수 있다. `sched_wakeup`과 `sched_switch`를 같은 구간에서 함께 봐야 실행 대기와 변환 연산을 나눌 수 있다. 이 패치는 성능을 높이는 설정이 아니라 원인을 구분하기 위한 계측이다.

[host-const.patch](host-const.patch)는 호스트용 `resolve_btfids`가 사용하는 libbpf의 `strchr` 결과를 `const char *`에 받는다. 호스트 Clang 23.1.3 빌드에서 발생하는 `-Werror`를 끄지 않았다. 대상 설정은 `CONFIG_PREEMPT=y`, `CONFIG_HZ_250=y`, `CONFIG_NO_HZ_IDLE=y`, `CONFIG_SCHEDSTATS=y`, `CONFIG_UCLAMP_TASK=y`, `CONFIG_PSI=y`다. 기본 커널 명령줄에는 `cgroup_disable=pressure`가 있다. 설정 파일만으로 실제 기기에서 이 지표를 읽을 수 있다고 가정하지 않는다.

## 재현

x86_64 Linux, Bash, GNU make, Clang/Clang++, Android NDK r28c, bc, bison, flex, OpenSSL, libelf, zstd, pahole, QEMU system aarch64가 필요하다. 공백 없는 새 작업 경로를 사용한다. 빌드와 시험은 일반 사용자로 실행하고, `init.c`는 호스트 실행 파일이 아닌 일회용 게스트 initramfs의 PID 1로만 사용한다.

```bash
export ANDROID_NDK_ROOT="$HOME/Android/Sdk/ndk/28.2.13676358"
lab=$(mktemp -d "$HOME/.om-gki.XXXXXXXX")
rev=210981a0ad749c30080b853d31bc009d9db0592d
curl -fL "https://codeload.github.com/lenovo-basements/android_kernel_lenovo_sm8750/tar.gz/$rev" -o "$lab/linux.tar.gz"
bash experiments/y900-gki/build.sh "$lab/linux.tar.gz" "$lab/kernel"
bash experiments/y900-gki/smoke.sh "$lab/kernel/gki"
```

두 번째 인자로 [ARM64 테스트용 PRoot](../y900-proot/README.md)의 `src`를 주면 같은 부팅에서 그 바이너리와 로더도 실행한다. `smoke.sh`는 디스크·네트워크·호스트 공유 디렉터리 없이 QEMU 11.1.2 TCG, 가상 CPU 2개로 확인했다. 먼저 세 번의 `getppid` 모두 원래 결과를 반환하는지 확인하고, 이벤트를 끔→켬→끔으로 바꿔 정확히 한 건만 기록되는지 검사한다. PRoot 시험은 매번 trace를 비우고 바인드된 디렉터리에서 링크 읽기 8회와 없는 파일 1회의 결과 및 추적 이벤트 수를 대조한다. 시험용 ARM64 PRoot에서 `/payload/link`에 대한 추적자 자신의 `lstat`도 따로 세어 16회와 8회가 아니면 실패시킨다. 링크 읽기에는 생략하지만 파일을 열 때는 링크를 따라가야 한다. QEMU 시간은 성능 자료로 쓰지 않는다.

```text
OMAROID PASS seccomp_ptrace_wait nr=173 events=1 calls=3
OMAROID PASS proot fast=0 readlinkat=9 tracer_lstat=16
OMAROID PASS proot fast=1 readlinkat=9 tracer_lstat=8
reboot: Power down
```

새 디렉터리에서 재빌드한 `.config` SHA-256은 `89cd8d4b26d4e0d4755da49e4a529a824e026dbe5ee61b5c752490dee021ab9d`, 시험한 Image는 36,338,176바이트, `878f07b3458fee4d9b1a7d4832b370b6db5f7964ac9407d23f8731d2e9b23972`였다. 빌드별 모듈 서명용 인증서 생성 등으로 Image 해시는 달라진다. 빌드 트리의 개인 키는 공유하거나 배포하지 않는다.
