# PRoot 경로 해석 실험

`PROOT_Y900_FAST_PATHS=1`일 때만 [canon.c 패치](fast-paths.patch)가 동작한다. 마지막 링크를 따라가지 않는 호출은 마지막 구성 요소의 종류를 쓰지 않으므로 추적자의 해당 `lstat`을 생략한다. 중복 경로 결합은 이미 조립한 경로를 복사하도록 바꿨다. 바인드 치환, 확장 콜백, 초기화 중 glue 생성, 중간 디렉터리 검사, 후행 `/`와 `/.` 처리는 유지한다. 시스템콜 사이에 경로를 캐시하지 않는다. 원래 앱이 호출한 `readlinkat`과 ptrace 정지는 그대로다. **설치용 PRoot를 교체하지 않는다.**

## Linux x86_64

```bash
lab=$(mktemp -d "$HOME/.om-proot.XXXXXXXX")
curl -fL https://codeload.github.com/termux/proot/tar.gz/7266fb3e8516535682f5a9c8f3a7e70f6506eddb -o "$lab/proot.tar.gz"
bash experiments/y900-proot/build.sh "$lab/proot.tar.gz" "$lab/host"
TMPDIR="$lab" taskset -c 0-7 python3 -B experiments/y900-kernel-cost/compile_queue.py \
  --src "$lab/host/src" --compare-paths
```

GCC, GNU make, libtalloc 개발 파일이 필요하다. [검증 코드](verify.py)는 추적자에만 계측 라이브러리를 주입한다. 바인드된 경로의 심볼릭 링크 읽기·교체·삭제, 디렉터리 FD 상대 경로, 누락·순환·잘못된 타입, F2FS 우회 설정과 옵션 값의 조합을 검사한다. 이 시나리오에서 `marker`에 대한 추적자의 `lstat64`가 두 F2FS 설정 모두 7회에서 3회로 줄었다. 전체 컴파일의 시스템콜 수가 같은 비율로 줄었다는 뜻은 아니다.

[1차](paths-1.json)와 [2차](paths-2.json)는 같은 패치 소스 32개를 `make -j8`, GCC 16.2.1 `-O2 -MD`로 컴파일한 별도 실행이다. `original`은 기존 보호 패치만 있는 PRoot, `off`와 `on`은 동일 바이너리의 옵션 0과 1이다. 네이티브 대조군까지 각 조건을 예열·프로파일한 뒤 순서를 바꿔가며 8번씩 실행했다. 두 실험의 본 측정 64회에서 오류가 없고 매번 재생성한 오브젝트와 의존성 파일의 통합 해시가 일치했다. GCC 경로 옵션은 사용하지 않았다.

| Linux 호스트 | off 중앙값 (범위), ms | on 중앙값 (범위), ms | on이 빠른 쌍 |
|---|---:|---:|---:|
| 1차 | 537.0 (498.8–580.8) | 495.9 (442.9–561.9) | 7/8 |
| 2차 | 485.0 (431.5–540.3) | 461.8 (421.2–486.0) | 6/8 |

두 실행 모두 후보의 CPU 시간 중앙값도 낮았지만 문맥 전환은 뚜렷이 줄지 않았다. 32개 논리 CPU 중 0–7로 제한했으며 시작 1분 부하 평균은 15.22와 10.31이었다. 실행별 범위가 겹치며 네이티브와 원본도 부하에 따라 변동했다. 정확한 개선 폭은 미판정이다. 호스트 루트 `-r /`에서의 컴파일 결과로 Android 실행 속도나 배터리 사용량을 추정하지 않는다.

## ARM64 게스트에서 실제 경로 변환 확인

[계측 커널](../y900-gki/README.md)을 빌드한 셸에서 같은 `lab` 경로를 사용한다. 기존 `tools/build_proot_compat.py`가 고정한 talloc 소스 트리만 재사용한다. API 35 정적 링크 시험판이며 배포판의 동적 라이브러리나 Android 서비스까지 재현하지 않는다. `count-lstat.c`는 지정한 테스트 경로에서 `lstat` 호출마다 한 바이트를 표준 출력으로 전달한다. 게스트 init이 이 수를 확인한다. 이 바이너리는 QEMU 시험에만 쓴다.

```bash
curl -fL https://codeload.github.com/termux/proot/tar.gz/7266fb3e8516535682f5a9c8f3a7e70f6506eddb -o "$lab/proot.tar.gz"
git clone --filter=blob:none --no-checkout --depth 1 \
  --revision=e6a8b580a3376e842cca2e44327a99498d7fb6dc \
  https://github.com/localdesktop/localdesktop.github.io.git "$lab/upstream"
bash experiments/y900-proot/build-arm64.sh "$lab/proot.tar.gz" "$lab/upstream" "$lab/arm"
bash experiments/y900-gki/smoke.sh "$lab/kernel/gki" "$lab/arm/src"
```
