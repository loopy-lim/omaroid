# Y900 컴파일 작업 수와 우선순위 조절 실험

대상은 Lenovo TB522FU의 Termux → PRoot → Arch ARM64 게스트 안에서 GNU make로 빌드하는 경우다. [build_launcher.py](build_launcher.py)는 Linux에서만 동작하는 Python 3 표준 라이브러리 스크립트다. 자동 검사는 Linux x86_64 호스트에서 돌렸고 기기에서의 효과는 측정하지 않았다. 속도나 지연 개선 수치는 없다.

## 하는 일

런처는 make를 띄우기 전에 두 가지만 정한다.

1. **작업 수:** 이 프로세스에 실제로 허용된 CPU 집합(`os.sched_getaffinity(0)`)의 크기에서 `--reserve`(기본 1)를 뺀 값을 `-jN`으로 넘긴다. `os.cpu_count()`나 CPU 번호를 가정하지 않는다. 뺀 값이 1 미만이면 `-j1`로 맞추고 여유를 지키지 못했다고 출력한다.
2. **우선순위:** 별도로 실행한 런처가 자기 nice에 `--nice`(기본 +10)를 더한 다음 `exec`로 GNU make가 된다. 호출한 셸·PRoot·다른 프로세스의 우선순위와 CPU 집합을 바꾸지 않는다. 작업 수를 줄이는 것이 특정 코어를 독점 예약하는 것은 아니다.

make 인자나 `MAKEFLAGS`·`GNUMAKEFLAGS`에 `-j`/`--jobs`가 이미 있거나 jobserver(`--jobserver-auth=`·`--jobserver-fds=`)가 있으면 `-j`를 추가하지 않고 이유를 출력한다. `--jobserver-auth=R,W`의 fd가 모두 상속 가능할 때만 계획에 표시한다. `exec`에서 상속되는 fd는 직접 make를 실행할 때와 같다. FIFO 형식(`fifo:`)과 `-2,-2`는 make가 판단하게 그대로 둔다. 환경 변수는 바꾸지 않는다.

| 상황 | 런처 동작 |
|---|---|
| 병렬도 지정 없음 | `-j(허용 CPU − reserve)` 추가 |
| `-j2`, `--jobs=3`, `-j 4`, `MAKEFLAGS=-j3`, `MAKEFLAGS=j` | 그대로 전달, `-j` 미추가 |
| jobserver 있음 | `-j` 미추가, 숫자 fd는 열려 있을 때만 상속 |
| 허용 CPU ≤ reserve | `-j1`, 여유를 지키지 못함을 출력 |
| make 종료 코드 N | 런처도 N |
| make가 신호 S로 종료 | 런처도 S로 종료 |
| 실행 중 INT·TERM·HUP·QUIT 수신 | 동일 PID의 make가 직접 처리 |
| make 없음 / 실행 불가 / nice 적용 실패 | 127 / 126 / 125, 추적 없이 한 줄 오류 |

## 쓰는 법

```sh
# 계획만 JSON으로 출력하고 make를 시작하지 않는다.
python3 -B experiments/y900-scheduling/build_launcher.py --plan -- -C build
# 허용 CPU 8개라면 make -j6, nice +10
python3 -B experiments/y900-scheduling/build_launcher.py --reserve 2 -- -C build
```

`--` 뒤는 모두 make 인자다. 런처 옵션은 `--reserve N`, `--nice N`(0~19, 0이면 그대로), `--make PATH`, `--plan`이다.

## 검증

```sh
python3 -B -m unittest experiments/y900-scheduling/test_build_launcher.py
```

[test_build_launcher.py](test_build_launcher.py)는 표준 라이브러리만 쓰며 임시 파일은 `build/y900-scheduling/` 아래에 만들고 지운다. 실제 자식 프로세스의 nice와 affinity, jobserver fd 상속, 종료 코드와 신호 전달, 프로세스 그룹 신호(`killpg`)를 make를 직접 실행한 결과와 비교한다. GNU make가 없으면 실제 make 검사 4건을 건너뛴다. 음수 nice 조정은 권한과 무관하게 거절한다.

호스트에서 [실험용 PRoot](../y900-proot/README.md)를 CPU 0·2·4·6으로 제한하고 이 런처로 C 프로그램을 빌드·실행했다. 기본값은 `-j3`, `MAKEFLAGS=-sj2`는 `-j2`였고 두 조건에서 레시피의 nice는 10, CPU 집합은 그대로였다. 네이티브 make로 빌드한 실행 파일과 SHA-256이 같았다. 실기기 대기는 [Perfetto 분석](../y900-kernel-cost/README.md)으로 별도 측정한다.

## 하지 않는 일

- 허용 CPU 집합은 시작 시점 한 번만 읽는다. 빌드 도중 cpuset이 줄면 따라가지 않는다.
- SCHED_BATCH·ionice·cgroup은 다루지 않는다. PRoot 추적 프로세스의 우선순위도 바꾸지 않는다. 적용 범위는 게스트 안의 make와 그 자식뿐이다.
- 기본값(여유 1, nice +10)은 검증된 최적값이 아니라 출발점이다. 기기에서 대화형 지연을 따로 측정하기 전에는 효과를 주장하지 않는다.
