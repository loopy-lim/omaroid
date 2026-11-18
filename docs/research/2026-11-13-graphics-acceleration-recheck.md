# 그래픽 가속 재조사 — 커널·드라이버 트리와 문서·코드 정합성 (2026-11-13)

목적: "그래픽 가속 조사와 그 트리들을 제대로 보지 못했다"는 지적에 따라 (1) sm8750 커널/드라이버 소스 트리, (2) `experiments/`·`native/` 코드 트리, (3) 연구 문서 코퍼스를 재조사해 **생존 결론 / 수정·무효 결론 / 검증 공백**을 확정한다. 본 문서는 재조사 보고서이며 새 실험을 수행하지 않는다(측정 없음).

표기: 기존 관례 유지 — **[계약]** = 소스·스펙 리딩, **[실측]** = 기기 관측(재인용 시 원 문서 명시). 신설 **[재검증]** = 이번 재조사에서 핀 SHA 소스 또는 저장소 파일을 직접 열어 재확인한 사실(본선/재조사 에이전트 구분은 §6). **[추론]** = 재검증 사실의 조합으로 도출했지만 원소를 직접 열지 못한 해석.

선행: [kernel followup](tb522fu-kernel-followup.json)(2026-10-06, 5파일 캐시), [Y900 graphics next](2026-10-19-y900-graphics-acceleration-next.md), [termux-x11 Thread-1](2026-10-20-termux-x11-thread1.md), [video freeze lease](2026-10-21-video-freeze-lease-patches.md).

인용 코드(§3 표): R1=`2026-10-12-y900-graphics-acceleration.md` · R2=`2026-10-19-y900-graphics-acceleration-next.md` · R3=`2026-10-19-hyprland-export-native-fence.md` · R4=`2026-10-20-termux-x11-thread1.md` · R5=`2026-10-20-youtube-tearing-investigation.md` · R6=`2026-10-21-gap-closing-overhead.md` · R8=`2026-10-21-video-freeze-lease-patches.md` · R9–R12=`guest-gpu-alternatives`·`android-graphics-bridges`·`virgl-egl-compatibility`·`termux-wayland-gui` · P=`plans/2026-10-20-gpu-aggressive-defaults.md` · C=`termux-omarchy-current.md` · S=`graphics-alternatives-spec.md` · W=`wayland-native-validation.md` · K=`tb522fu-kernel-followup.json` (모두 `docs/` 기준 상대경로).

## 1. 커널·드라이버 트리 재조사

### 1.1 트리 신원 [재검증]

| 저장소 | 리비전 | 내용 |
| --- | --- | --- |
| (A) `lenovo-basements/android_kernel_lenovo_sm8750` | `210981a0ad749c30080b853d31bc009d9db0592d` (main 단일 브랜치) | Linux **6.6.104** ACK/GKI + Qualcomm kleaf(sun) 글루 |
| (B) `lenovo-basements/android_kernel_lenovo_sm8750-modules` | `e1f324632d70b2427751820cd48eefc45baab0ce` (main 단일 브랜치) | `qcom/opensource/` 21개 벤더 모듈 트리(graphics-kernel, display-drivers 등) |

기존 followup JSON이 캐시한 파일은 5개(Makefile, build.config, gki_defconfig, 모듈 Makefile 2)뿐이었고 75,908 엔트리 트리는 미조사 상태였다. 이번에 GPU 관련 핵심 파일을 핀 SHA에서 직접 검증했다.

### 1.2 kgsl/Adreno 사실 [재검증]

- UAPI 버전 **3.14 동결** — `graphics-kernel/include/uapi/linux/msm_kgsl.h:20-21` `KGSL_VERSION_MAJOR 3 / MINOR 14`("frozen as of 3.14"). 전 ioctl 매크로 목록(66종, `_OLD`·CFF 디버그 변형 제외 60종) grep 수행.
- **Adreno 830 = `gen8_3_0`로 지원** — `adreno-gpulist.h` gpulist에 gen8 계열 `8_0_0, 8_0_1, 8_3_0, 8_4_0, 8_6_0` 포함. `gen8_3_0` 항목: `compatible = "qcom,adreno-gpu-gen8-3-0"`, 펌웨어 `gen80300_sqe.fw`/`gen80300_gmu.bin`/`gen80300_zap.mbn`, hwsched gpudev, `ADRENO_APRIV|IOCOHERENT|CONTENT_PROTECTION|IFPC`. 코어 매칭은 `qcom,gpu-models` 자식 노드 → 없으면 `qcom,chipid` DT 속성 순(`adreno.c` `_get_gpu_core`/`adreno_get_chipid`). 기기에서 관측된 "Adreno 830v1"([tearing 조사](2026-10-20-youtube-tearing-investigation.md) §Xwayland [실측 재인용])와 정합.
- **kgsl은 legacy 문자 디바이스만 등록, DRM 노드 없음** — `adreno.c:596` of_match `qcom,kgsl-3d0`, `adreno.c:1189` `dev.name="kgsl-3d0"`, `kgsl.c` ~5344–5370 `alloc_chrdev_region`+`class_create`+`device_create`. `Kconfig`에 DRM 의존 없음. kgsl 등록 경로 핵심 파일(adreno.c·kgsl.c·Kconfig)에 drm/render 참조 없음(전체 트리 스캔은 아님).
- **dmabuf importer-only** — UAPI에 import 경로만 존재: `KGSL_USER_MEM_TYPE_DMABUF = 0x00000003`(memtype), `struct kgsl_gpuobj_import_dma_buf`(`IOCTL_KGSL_GPUOBJ_IMPORT` 계열). **export ioctl은 전 목록에 없음**(본선에서 헤더 전문 fetch·grep 직접 확인). 커널 측 `kgsl.c`/`kgsl_sharedmem.c`에 `dma_buf_export` 부재(에이전트 grep).
- gki_defconfig: `CONFIG_DRM=y`만 있고 `DRM_MSM`/`QCOM_KGSL` 없음(둘 다 repo B 모듈). `CONFIG_UDMABUF=y`, `CONFIG_DMABUF_HEAPS=y`(+DEFERRED_FREE/PAGE_POOL), `CONFIG_ASHMEM=y`, binder/binderfs, **`CONFIG_MODULE_SIG=y` + `CONFIG_MODULE_SIG_PROTECT=y`**.
- `vendor/sun_perf.config`: `CONFIG_QCOM_DMABUF_HEAPS=m`(CARVEOUT/CMA/SYSTEM/SYSTEM_SECURE=y), `CONFIG_DEVFREQ_GOV_QCOM_ADRENO_TZ=m`, `CONFIG_INTERCONNECT_QCOM_SUN=m`.
- `modules.list.msm.sun`: kgsl·display 모듈 없음(장치 빌드에서 repo B 제공). `graphics-kernel/Android.mk`: `CONFIG_QCOM_KGSL=m`, `MODNAME=msm_kgsl.ko`. `display-drivers`: `msm_drm.ko`.

### 1.3 DRM render 노드의 진짜 주인 [재검증]

`display-drivers/msm/msm_drv.c:1911`(`.name="msm_drm"` 1945): `DRIVER_GEM | DRIVER_RENDER | DRIVER_ATOMIC | DRIVER_MODESET`. 따라서 기기의 `/dev/dri/card0`+`/dev/dri/renderD128`([tearing 조사](2026-10-20-youtube-tearing-investigation.md) §DRM [실측 재인용])는 **디스플레이(msm_drm) 소유**이며 GPU 연산은 kgsl UAPI를 쓴다 — 두 노드가 같은 드라이버의 GPU/디스플레이 분리가 아니다.

판정:
- tearing 조사 §구조적 결론 "이 기기 KGSL에는 DRM 노드가 없다(커널 minigbm 없음)"(R5:40)은 **kgsl 한정으로는 참**, 그러나 기기 수준 결론으로는 같은 문서 §2차(R5:46, msm_drm 노드 실존 + SELinux `graphics_device` 도메인 차단)가 정정했던 대로 오류. 이번 소스 확인으로 정정이 확정됨.
- 게스트 Chromium ozone-wayland가 요구하는 "DRM render node"는 renderD128로 **충족될 수 없다**(디스플레이/GEM 전용 + SELinux 차단 [실측 재인용]) → [Thread-1 문서](2026-10-20-termux-x11-thread1.md) 후보 B(vkms wrap)·C(dmabuf-only 폴백)의 전제 재확인.

### 1.4 실측 dmabuf export 경로와의 정합 — 모순 해소

- 문서 코퍼스: `HYPRLAND_GL_DMABUF_EXPORT=1` 세션에서 Hyprland fd `/dmabuf:`≥6·`anon_inode:sync_file`≥6 관측 및 SHM readback 로그 부재([next](2026-10-19-y900-graphics-acceleration-next.md) §7 [실측 재인용]), Weston fd dmabuf 24·memfd 0([freeze lease](2026-10-21-video-freeze-lease-patches.md) §AQ_SHM_ONLY 정정 [실측 재인용]) → Hyprland→Weston export가 동작.
- 커널: kgsl exporter 없음(§1.2).
- **[재검증] 해석**: Mesa Turnip kgsl가 "dmabuf heap에서 할당 → kgsl에 import"하므로 exporter ioctl이 없어도 Hyprland→Weston dmabuf export와 모순 없다(`CONFIG_QCOM_DMABUF_HEAPS=m` 지탱). 식별자 `FD_KGSL_ENABLE_DMABUF`는 실재하지 않으며 동일 기능이 무조건 구현됨(§1.4-a·§1.4-b).
- **[실측 공백 → 해소]** ① Turnip/freedreno 사용자 공간에서 `FD_KGSL_ENABLE_DMABUF` 구현 확인 — §1.4-a. ② 라이브 `/dev/dma_heap` 열기(proc fd·strace) — §1.4-b. ①② 충족으로 아래 [추론]을 [재검증]으로 승격.

#### 1.4-a ① 해소 (2026-11-13 후속 조사, GitHub 이슈 #6)

Mesa main을 freedesktop GitLab raw/API로 직접 확인(직전 세션의 404와 달리 이 경로는 정상 응답 — 404는 일시적·경로별 현상이었음):

- **`FD_KGSL_ENABLE_DMABUF`는 upstream Mesa에 존재하지 않는다.** `src/freedreno/`(drm·drm/msm·drm/virtio·gallium/freedreno·vulkan) 전 경로 grep, fd.o MR 검색, 공식 envvars 문서, 웹 인용 검색 모두 음성. freedreno 계열 환경변수는 `FD_FORCE_VTEST`·`FD_NO_VIRTIO`·`FD_MESA_DEBUG`·`FD_MESA_GMEM`·`TU_GMEM`뿐. 이 식별자는 실재하지 않는 이름이었음이 [재검증] 확정.
- **대신 동일 기능이 Turnip kgsl 백엔드에 환경변수 게이트 없이 무조건 구현돼 있다** — `src/freedreno/vulkan/tu_knl_kgsl.cc`(Mesa main, 2026-11-13 확인):
  - 네이티브 shareable BO 할당 `kgsl_bo_init`(L297 `TU_BO_ALLOC_SHAREABLE`) → `bo_init_new_dmaheap`(L81): `DMA_HEAP_IOCTL_ALLOC`(`/dev/dma_heap/system`, ION 폴백 2종) → `tu_bo_init_dmabuf`(L105)로 kgsl import. import는 `kgsl_bo_init_dmabuf`(L434)의 `IOCTL_KGSL_GPUOBJ_IMPORT` + `KGSL_USER_MEM_TYPE_DMABUF`(L448).
  - export `kgsl_bo_export_dmabuf`(L504): kgsl export ioctl 없이 `os_dupfd_cloexec(bo->shared_fd)` — 비-shareable 네이티브 BO는 `kgsl_bo_init`(L405)에서 `shared_fd = -1`이지만, `TU_BO_ALLOC_SHAREABLE` 네이티브 BO와 import된 BO는 `kgsl_bo_init_dmabuf`(L486)에서 dma_heap/ION 원본(또는 import된) fd의 dup이 `shared_fd`로 설정되므로 **모든 shareable BO export 가능**. kgsl exporter ioctl 부재와 실측 dmabuf export 관측의 양립이 코드 수준에서 완결 설명된다.
  - 도입: MR !14928 "turnip/kgsl: Support external memory via ION/DMABUF buffers"(Danylo Piliaiev, 2024-07 병합). GL freedreno의 kgsl 백엔드는 미머지 MR !21570(closed)뿐이므로 GL은 zink→Turnip 경로일 때만 위 메커니즘을 탄다.
- **판정(①)**: 위 메커니즘 "dma_heap 할당 → kgsl import"가 upstream 구현 그 자체로 확인. ②는 §1.4-b.

#### 1.4-b ② 해소 (2026-11-13 후속 실측, GitHub 이슈 #6, Tailscale ADB)

기기 `Y900-REDACTED`(TB522FU) · Termux Turnip ICD `Mesa 26.3.0-devel` · Adreno 830v1. Omarchy/Hyprland 세션은 2026-10-23 Termux 재설치로 부재 → **동일 Mesa 경로**를 `experiments/dma-heap-turnip-probe/`로 재현(Hyprland는 Turnip shareable BO를 씀).

| 프로브 | 결과 |
| --- | --- |
| `probe_heap_ioctl` | `OPEN /dev/dma_heap/system OK` → `DMA_HEAP_IOCTL_ALLOC` → `BUF_LINK /dmabuf:` |
| `probe_export` (Vulkan exportable buffer) | device 생성 직후 fd에 `/dev/kgsl-3d0`+`/dev/dma_heap/system` 상주; alloc 후 `/dmabuf:` 추가; `vkGetMemoryFdKHR` → `/dmabuf:` |
| strace | `openat(... "/dev/dma_heap/system")=4`, `ioctl(4, DMA_HEAP_IOCTL_ALLOC)=0` |
| apt `weston 16.0.2` headless(클라이언트 없음) | `dma_heap=0 dmabuf=0 kgsl=0` — **importer**는 heap device를 열지 않음(기존 코퍼스 Weston dmabuf≥24는 클라이언트 attach 결과) |

**판정**: [추론] "dma_heap 할당 → kgsl import"를 [재검증]으로 승격. 할당 주체는 Turnip(kgsl 백엔드), Weston은 dmabuf import만 수행. `CONFIG_QCOM_DMABUF_HEAPS=m` 정합 유지. Hyprland 바이너리 자체 fd는 Omarchy 재설치(후속) 후 재확인 가능하나, 드라이버 경로는 본 실측으로 닫힘.

### 1.5 구조적 차단 2건 — kernel followup remaining 상태 갱신

| followup remaining | 상태 | 근거 |
| --- | --- | --- |
| DTB/DTBO·펌웨어 신원 매칭 | **BLOCKED(소스 미공개)** | `arch/arm64/boot/dts/vendor`가 `../../../../../sm8750-devicetrees`를 가리키는 심볼릭 링크인데 해당 디렉터리가 드롭에 없음. qcom/ 디렉터리는 업스트림 레퍼런스 보드뿐(sm8750/TB522FU 없음). 보드 dts(`qcom,kgsl-3d0`+`qcom,chipid` 노드)를 이 공개만으로 인용 불가 [재검증] |
| 재현 가능한 모듈 빌드·적재 | **BLOCKED(서명 게이트)** — **영구 확정(2026-11-14)** | `CONFIG_MODULE_SIG_PROTECT=y`로 자체 `msm_kgsl.ko`/`msm_drm.ko` 교체 적재 불가 + `adb root 불가`(production 빌드) [실측 재인용]. 부트로더 잠금 **측정 확정: 잠김**(`ro.boot.flash.locked=1`·`ro.boot.verifiedbootstate=green`·`ro.boot.vbmeta.device_state=locked` [실측], receipt `build/diagnostics/bootloader-weston-version-20261114-01/`, GitHub 이슈 #7) → 적재 불가 성립 |
| 네이티브 Linux 디스플레이/입력/전원 검증 | **BLOCKED(위 두 항에 의존)** | dts 없이 부팅 이미지 구성 불가 |
| 물리 디바이스·복구 계획 | 선행 항목과 동일 | — |

파급: **부트로더 잠금 전제 하에** 커널 수준 실험 축(vkms 랩 포함)은 이 기기에서 닫혀 있다(잠금 확인 완료 — §5-8, 2026-11-14 [실측]). 열린 축은 사용자 공간뿐 — Thread-1 분해([Thread-1 문서](2026-10-20-termux-x11-thread1.md) §3 실험 A), Weston occlusion, damage 스코프, 1홉 확장.

## 2. 코드 트리 정합성 (experiments/·native/)

[재검증] 추적 트리 7개(experiments 4 + native 3) · 83 추적 파일(`git ls-files experiments native` = 27 + 56). 추적 파일 기준 작업사본 clean(미추적 신규는 아래 주석). 조사 시점 패치 16종 중 **13종만** lock 고정 — `third_party/omarchy.lock.json`에 aquamarine 7 + hyprland 5, `third_party/hyprtoolkit.lock.json`에 hyprtoolkit-shm 1. **미고정 3종**(`hyprland-gpu-recovery{,-v4}`·`hyprland-parent-refresh`)은 어느 lock에도 없었다(공백 5 — **2026-11-13 후속 해소**: `third_party/candidate-patches.lock.json` 신설로 16/16 전량 고정 완료). 핵심 확인:

- **freeze lease 실체**: `native/omarchy/patches/aquamarine-video-freeze.patch`(upstream aquamarine `f31c47a1`, patch SHA `e69dad92…`) — `CWaylandOutput::commit()`에서 `$XDG_RUNTIME_DIR/video-direct.lease` 존재 시 attach 없이 상태 소비. scope 문구가 "dmabuf nested path — AQ_SHM_ONLY 아님"을 명시([freeze lease](2026-10-21-video-freeze-lease-patches.md) §정정과 일치). 호스트 수명주기는 `termux/omarchy_android.py:278-379` `VideoDirect`(freeze/thaw·stale lease 정리·watchdog, docstring에 1홉 우회 실측 "termux-x11 13.2%→1.8%").
- **export fence 스캐폴드**: `experiments/hyprland-export-fence/apply.py`(env 게이트 `HYPRLAND_GL_EXPORT_HANDOFF`, `eglDupNativeFenceFDANDROID` → `IBuffer::setPresentationAcquireFence`, glFinish 폴백 유지) + `apply-aquamarine-handoff.py`(explicit sync v1 코드젠·commit 배선). 문서 실측(ok=3240/0, 이후 3.37M/0)과 스캐폴드 정합.
- **미채택 트랙 상태**: `termux-va-batch-sync`(호스트 하니스 PASS, "개선폭 미달로 미채택" — R1 결론과 일치), `xshmfence-futex`(기기 4-페어/80-사이클 PASS), `termux-x11-ahb-wsi`(modifier 1255 AHB 전송, "frame/color 통과·크래시 보존").
- **문서에서 과소 언급된 트랙**: `native/omarchy`에 SHM 렌더러·SHM 할당자·SHM 출력·hyprtoolkit-shm(`AQ_SHM_ONLY` 계열)과 GPU 복구 watchdog(`OmaroidGpuRecovery.hpp`, virpipe 크래시→소프트웨어 1회 재시도) 패치군이 존재. R8 정정 이후 이 트랙은 현행 세션 기본이 아니며 후보군으로만 존재(NOTICE.md 스스로 "출하 APK의 완성 Omarchy가 아님" 명시).
- **그래픽 직접 무관 트리(변경 없음 확인)**: `native/proot-compat/`(PRoot SIGSYS 전달·setuid 무동작 패치 2건, `third_party/runtime.lock.json` 핀 + `tools/build_proot_compat.py` 빌드), `native/termux-x11/connection-lifetime/`(DEX `linkToDeath` 수명주기 패치, `third_party/termux.lock.json` 핀). 세션 안정성 축이며 그래픽 가속 경로 변경 없음.

**검증 공백(신규 5건)**:
1. `build/`가 작업사본에 존재하나 gitignore로 미커밋 — 그 안에도 진단 영수증·Mesa 사본 없음(재검색 확인) → 모든 [실측] 영수증(진단 JSON·build.json)이 기기 전용 문서 인용뿐, 재검증 불가. — **2026-11-13 후속 해소(정책 수립)**: [보관 정책](../validation/receipt-policy.md) 수립 및 `.gitignore` JSON 예외 개방(소급 커밋은 기기 세션 필요).
2. `native/omarchy/tests/refresh_parent/Cargo.toml` → `native/wayland-host` 경로 부재(댕글링 빌드 의존성). — **2026-11-13 후속 해소**: `native/wayland-host`가 `f6734c1`에서 삭제된 뒤 남아 있던 죽은 픽스처 `native/omarchy/tests/refresh_parent/` 제거 및 `probe_parent_refresh.py` 방어 수정(GitHub 이슈 #10).
3. `third_party/NOTICE.md`가 `zstd.lock.json`·`virgl.lock.json`·`desktop.lock.json` 참조 — 셋 다 부재. — **2026-11-13 후속 해소**: 3개 절에 `f6734c1` 삭제 상태 주석 추가 및 깨진 링크 정리(GitHub 이슈 #10).
4. `hyprland-export-fence` "Hyprland Log::INFO 싱크 silent"(README:102) 미해결 → `_PROFILE` µs 수치는 신뢰 제한적(ok/fail 카운터는 신뢰).
5. 패치 3종(`hyprland-gpu-recovery{,-v4}`·`hyprland-parent-refresh`)이 어떤 lock에도 미고정 — 무결성 사각지대. 원본과 `-v4`의 병행 보관으로 어느 것이 적용되는지 lock이 못 박지 못함. — **2026-11-13 후속 해소**: `third_party/candidate-patches.lock.json` 등재(`v1=superseded`, `v4=current-candidate`, `parent-refresh=standalone-candidate`) + `tests/test_candidate_patches_lock.py` 무결성 가드 추가(GitHub 이슈 #10).

미추적 신규(2026-11-13 확인, 병행 로컬 세션 추정 — 본 재조사와 독립): `experiments/termux-x11-thread1-profile/`(스캐폴드·카운터 스키마·샘플러, README가 "계측 빌드가 아니며 실측 수치를 담지 않는다" 명시), `docs/research/2026-11-13-hw-video-decode-zero-copy.md`.

## 3. 문서 코퍼스 정합성 — 모순·부실 목록

| # | 항목 | 위치 | 판정 | 조치 |
| --- | --- | --- | --- | --- |
| 1 | "KGSL에 DRM 노드 없음" | tearing §구조적 결론(R5:40) | kgsl 한정 참 / 기기 결론 오류, §2차(R5:46)가 정정 | **본 문서 §1.3으로 확정**. R5 원문에 정정 주석 추가(**완료 2026-11-13**) |
| 2 | "Turnip VK_KHR_xcb_surface 미지원" | R5:15 | 오독(vulkaninfo 확장 요약 혼동), 동일 문서 내 정정 완료 | 잔존 위험 없음 |
| 3 | "SHM 출력" 명명 | next §1 계약 표(R2:52 등) | **유물 확정**(R8:36 — 라이브 env에 `AQ_SHM_ONLY` 없음, Weston fd 24 전부 dmabuf [실측]) | R2 표 아래 정정 주석 추가(**완료 2026-11-13**); freeze lease patch scope가 이미 정합 서술 |
| 4 | Weston 15.0.1 vs 14.0.2 | R3:215 vs R8:45 | **해소(2026-11-14)**: 데스크톱 페이로드 weston = **14.0.2** [실측](receipt `build/diagnostics/bootloader-weston-version-20261114-01/`, GitHub 이슈 #3) — R3:215 기준 확정, R8:45의 15.0.1은 오류. Termux prefix의 16.0.2는 §1.4-b headless 실험용 별개 바이너리 | 기준 14.0.2 확정 완료 — occlusion 패치는 14.0.2 x11 backend 기준 |
| 5 | "2홉" vs "4홉" | R2:225 vs R5:21-22 | 셈 단위 상이(R2 = 컴포지터 수: Hyprland·Weston 2. R5 = 표시 경계 수: Chromium→Xwayland→Hyprland→Weston→termux-x11 4). 둘 다 각자 단위에선 참 | R2·R4 원문에 단위('컴포지터 홉' / '표시 경계 홉') 및 단서 주석 추가(**완료 2026-11-13**). 이후 문서도 단위 명시 |
| 6 | 구 APK 라인 문서 | R9–R12/S/W(10-05~06) | Alpine+VirGL 제품라인 서술이 현재 Omarchy 스택에 부적용 | 각 문서 헤더에 제품라인 명시(일부 존재) — 신규 독자용 |
| 7 | present offload 0/294 vs 297/297 | R1:99 vs R2:55 | 시간순 해결(AHB WSI 설치 사이) | R1에 "이후 해소" 각주 권장 |
| 8 | "Hyprland 출력 = 항상 CPU SHM readback" | 초기 가설 → R1:7 경고 → R2:209/R8:36 부정 | 정상적 진행(가설→측정→부정) | 조치 불요 |
| 9 | termux-x11 CPU 수치 분포(70% / 79.5% / 86–96% / 13.2%) | R5:22, R2:237, R4:13, R6:23 | 세션·모드 상이한 별개 측정, 모순 아님 | 인용 시 세션 조건 병기 권장 |
| 10 | terminal-runtime-sha 경고 | current 가이드(C:55) | 2026-10-21 heal로 해소(P:107) — 가이드 미갱신 | C에 2026-10-21 해소 단락 갱신(**완료 2026-11-13**) |
| 11 | kernel followup(K) ↔ 기기 관측(R5) 미상호참조 | — | 두 트랙 단절 | 본 문서 §1이 연결함 |

## 4. 결론

### 생존 (3면 — 문서·코드·커널 — 정합 재확인)
AHB present offload(N/N 세션 다수), Hyprland export fence handoff(ok 카운터), MAILBOX 기본화, native 1홉 브라우저·GPU 직결 비디오+freeze lease, VA/MediaCodec 미채택(SW 우위 실측).

### 수정·무효
"SHM 출력" 서술 일괄 유물화(§3-3), R5:40 기기 수준 서술(§3-1), 홉 수 무단위 혼용(§3-5).

### 신규 확정 (이번 재조사)
1. kgsl **dmabuf importer-only**(export ioctl 부재) — 실측 export 경로는 heap 할당→import로 설명되며 [재검증](§1.4-a·§1.4-b).
2. renderD128은 msm_drm(디스플레이) 소유 — 게스트 DRM 노드 요구는 구조적으로 충족 불가(§1.3).
3. **커널 실험 축 BLOCKED(부트로더 잠금)**: 모듈 서명 게이트 + dts 미공개(§1.5). **잠금 측정 확정(2026-11-14): `flash.locked=1`·`verifiedbootstate=green`·`vbmeta=locked` [실측](receipt `build/diagnostics/bootloader-weston-version-20261114-01/`, GitHub 이슈 #7)** → 커널 축 영구 BLOCKED 확정. 잔여 최적화 노력은 전량 사용자 공간 축으로 좁힌다.
4. Adreno 830 gen8_3_0 커널 지원·펌웨어 명명 확정(§1.2) — 기기 관측 "830v1"과 정합.

## 5. 남은 갭 (우선순위)

1. **Thread-1 3항 분해**(R4 실험 A; 스캐폴드 `experiments/termux-x11-thread1-profile/`가 2026-11-13 미추적 상태로 작성됨 — 계측 빌드·실측은 아직) — 계속 최우선. video/scroll 부하 조건 포함.
2. 기기 Weston 버전 확정 + occlusion 패치 착수(R8 후속; §3-4 해소). — **버전 확정 완료(2026-11-14)**: 데스크톱 페이로드 = weston 14.0.2 [실측](receipt `build/diagnostics/bootloader-weston-version-20261114-01/`, GitHub 이슈 #3). occlusion 패치·재빌드·재측정 잔여.
3. §1.4 [추론] 승격: `FD_KGSL_ENABLE_DMABUF` 구현 확인(Mesa 소스) + 라이브 `/dev/dma_heap` fd 확인. — **완료(§1.4-a·§1.4-b, 2026-11-13)**: 환경변수 부재·Turnip 무조건 구현(①) + 기기 Turnip `openat(/dev/dma_heap/system)`·`DMA_HEAP_IOCTL_ALLOC`·`/dmabuf:` export 실측(②). Weston headless는 heap 미오픈(importer). GitHub 이슈 #6.
4. 진단 영수증 보관 정책(§2-1) — `build/diagnostics/` 선별 커밋. — **수립 완료(2026-11-13)**: [보관 정책](../validation/receipt-policy.md)(하이브리드 — JSON 선별 커밋 + 해시 위임, 감사 결과 포함). 소급 커밋은 기기 세션 필요.
5. 문서 정정 주석 4건(R5:40, R2 SHM 표, C:55, 홉 단위). — **완료(2026-11-13)**: GitHub 이슈 #9 4곳 원문 보존 + 정정·해소 주석 반영.
6. 댕글링 의존성 2건(§2-2, §2-3) + 미고정 패치 3종 lock 등재(§2-5) 정리. — **완료(2026-11-13)**: `refresh_parent/` 제거 + `probe_parent_refresh.py` 방어 수정, `NOTICE.md` 3절 상태 주석, `third_party/candidate-patches.lock.json` 및 `tests/test_candidate_patches_lock.py` 추가(GitHub 이슈 #10).
7. 네이티브 브라우저 전환 후 Thread-1 재측정 + 사용자 클릭 경유 확인(R4 §4 잔여).
8. 부트로더 잠금 상태 확인(`getprop ro.boot.flash.locked`·`ro.boot.verifiedbootstate`, root 불필요) — §1.5/§4-3의 전제를 측정으로 승격. — **완료(2026-11-14)**: `flash.locked=1`·`verifiedbootstate=green`·`vbmeta.device_state=locked` → 잠김. 커널 축 영구 BLOCKED 확정, 잔여 노력 전량 사용자 공간축. receipt `build/diagnostics/bootloader-weston-version-20261114-01/`, GitHub 이슈 #7 종료.

## 6. 출처

- 커널 트리(모두 핀 SHA 직접 fetch):
  - `https://raw.githubusercontent.com/lenovo-basements/android_kernel_lenovo_sm8750/210981a0ad749c30080b853d31bc009d9db0592d/` — Makefile(L6.6.104), arch/arm64/configs/gki_defconfig, arch/arm64/configs/vendor/sun_perf.config, modules.list.msm.sun, arch/arm64/boot/dts/{Makefile,vendor 심링크}
  - `https://raw.githubusercontent.com/lenovo-basements/android_kernel_lenovo_sm8750-modules/e1f324632d70b2427751820cd48eefc45baab0ce/qcom/opensource/` — graphics-kernel/{include/uapi/linux/msm_kgsl.h, adreno.c, adreno.h, adreno-gpulist.h, kgsl.c, Kconfig, Android.mk}, display-drivers/{msm/msm_drv.c, config/gki_sundisp.conf}
  - msm_kgsl.h 전 ioctl 매크로 grep(66종)·DMABUF·export 부재는 본선에서 직접 수행(로컬 캐시 /tmp/msm_kgsl_tb522fu.h)
- 저장소 파일: `native/omarchy/patches/aquamarine-video-freeze.{patch,json}`, `third_party/omarchy.lock.json`, `termux/omarchy_android.py`, `experiments/hyprland-export-fence/{apply.py,apply-aquamarine-handoff.py,README.md,HANDOFF.md}`, `experiments/termux-{va-batch-sync,x11-ahb-wsi}/`, `experiments/xshmfence-futex/`, `third_party/NOTICE.md`
- 재인용 실측: R1/R2/R4/R5/R6/R7/R8 및 plans/2026-10-20-gpu-aggressive-defaults.md의 세션 영수증 인용(원본은 기기 `build/diagnostics/` — §2-1 공백 참조)
- 조사 방법: 3개 병행 독립 조사(코드 트리 감사 / 커널 트리 핀 SHA 조사 / 문서 코퍼스 전문 종합) + 본선 직접 확인(freeze lease·VideoDirect·UAPI 헤더·패치 lock 집계·트리 파일 수). 초안 수치 일부(96 추적 파일·46 ioctl·"패치 전량 고정")는 독립 리뷰 2건(인용 증거 감사·정합성 감사)에서 정정됨 → 83·66·13/16. Mesa 미러는 본 조사 시점 박스에서 접속 불가(§1.4; 후속 2026-11-13 세션에서 #10으로 16/16 lock 완료, #6-1로 freedesktop GitLab raw `tu_knl_kgsl.cc` 직접 확인 완료 — §1.4-a; #6-2로 Tailscale ADB 기기 Turnip `dma_heap` 실측·Weston importer 대조 완료 — §1.4-b, `experiments/dma-heap-turnip-probe/`).
