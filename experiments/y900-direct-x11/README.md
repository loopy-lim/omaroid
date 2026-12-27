# Weston을 거치지 않고 Aquamarine SHM 버퍼를 X11 창에 표시하기

Linux 호스트용 독립 실험이다. `check.py`를 직접 실행할 때만 동작하며 설치·기동 경로는 바꾸지 않는다. 실제 Aquamarine `CSHMAllocator`와 2칸 `CSwapchain`을 사용한다. Wayland 서버, Weston, Hyprland, 실제 데스크톱은 실행하거나 연결하지 않는다.

## 재현

C++23, Python 3, pkg-config(`xcb-shm`, `xcb`, `hyprutils`, `libdrm`, `pixman-1`), MIT-SHM 1.2를 지원하는 Xvfb가 필요하다. 저장소 루트에서 **이미 준비한** Y900 Aquamarine 소스와 같은 경로에서 만든 호스트 CMake 빌드를 지정한다.

```sh
python3 -B experiments/y900-direct-x11/check.py \
  build/y900-sync/aquamarine build/y900-sync-build --xvfb /absolute/path/to/Xvfb
```

검증 입력은 `a79fb21b2e2a82dd061a6d071802bcf38bd5c383` 기반 Y900 0.14.0(KGSL 패치, damage 후보, `experiments/hyprland-export-fence/apply-aquamarine-handoff.py` 적용)이다. 실행기는 SHM·스왑체인 소스와 버퍼 헤더의 해시, CMake의 소스 경로를 확인하고 실제 라이브러리 해시를 출력한다. 호스트에서 확인한 `libaquamarine.so.13`의 SHA-256은 `fae7400c78ffd8aada9ce5e6a1b0ecf78d6111efcef46a46e1426b5ee1bd6934`다. 다른 빌드 환경에서도 바이너리 해시가 같아야 하는 것은 아니다.

실행기는 `build/` 아래 임시 디렉터리에 프로브와 일회용 인증 파일을 만든다. `-auth -nolisten tcp` 설정으로 새 Xvfb를 띄운 뒤 `-displayfd`로 받은 번호의 Unix 소켓에서 `SO_PEERCRED`로 자식 PID를 대조한다. 프로브는 전달받은 소켓과 쿠키로만 연결한다. 종료할 때 해당 Xvfb와 임시 디렉터리를 정리한다.

## 검증 범위

- `shm_window.hpp/.cpp`의 `ShmWindow`는 호출자가 유지하는 전용 XCB 연결에서 창을 만든다. 리틀엔디언 TrueColor(깊이 24, 픽셀당 32비트)와 XRGB8888만 받는다. Aquamarine이 소유한 memfd를 복제해 `xcb_shm_attach_fd`로 읽기 전용 연결하고 두 버퍼의 연결을 재사용한다. `xcb_shm_put_image`의 전체 행 폭은 그대로 두고 손상 사각형만 같은 위치에 보낸다.
- `check.cpp`는 A/B/A/B/A 다섯 프레임에서 매번 입력 버퍼 전체를 서로 다른 무늬로 덮는다. `xcb_get_image`로 창의 73×47 **모든 RGB 픽셀**을 대조한다(X 바이트 제외). 세 번째는 `(9,7)`에서 31×13, 네 번째는 오른쪽 아래 1픽셀만 바뀌어야 한다. 나머지는 직전 창의 픽셀과 같아야 한다.
- 두 버퍼를 잠근 뒤 `next()`가 실패하고, 창·세그먼트·요청 번호가 맞는 완료 이벤트를 처리한 버퍼만 다시 나오는지 확인한다. 합성 이벤트와 이전 제출의 중복 이벤트는 무시한다. 마지막 이벤트를 처리하기 전에 창을 파괴해 잠금 정리도 확인한다.
- 실제 ARGB 및 크기가 다른 버퍼, 범위를 벗어난 손상 영역과 미처리 fence는 제출을 거절한다. 잘못된 stride·offset·FD·파일 길이는 실제 `shm()` 메타데이터 사본을 바꿔 제출과 같은 `accepts()`에서 검사한다. 신뢰하는 프로세스 내부의 동기식 SHM만 대상이며 외부 버퍼 수신 기능은 없다.

`put_image`는 오류 확인을 위해 매번 서버 왕복을 마친다. 따라서 완료 이벤트를 늦게 처리하는 테스트는 **버퍼 소유권 규칙**을 검증할 뿐 GPU 병렬 처리나 디스플레이 스캔아웃을 증명하지 않는다. X 서버 내부 복사도 남는다. Android/Termux:X11, DMA-BUF·AHB, 입력·리사이즈·노출 복구, Hyprland 출력 백엔드 통합, 속도·전력 개선은 검증하지 않았다.
