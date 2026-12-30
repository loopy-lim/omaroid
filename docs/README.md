# Omaroid 문서

**처음 설치한다면 [Omaroid Lite 사용 안내](desktop-quickstart-ko.md)에서 시작하세요.** 아래의 Termux 명령이나 이전 APK는 필요 없습니다.

## Omaroid Lite · v0.1.5

| 찾는 내용 | 문서 |
| --- | --- |
| 설치, VS Code와 개발 도구, 브라우저, 클립보드, 파일 전송과 백업, 업데이트 | [사용 안내](desktop-quickstart-ko.md) |
| 배포 파일, 체크섬, APK 서명, 소스 빌드 | [공개판 빌드 안내](../android/standalone/PUBLIC.md) |
| 설치 목록, 이미지 저장소, Android와 Linux의 연결 | [구현과 테스트](../android/standalone/README.md) |
| 다운로드와 버전별 변경 사항 | [GitHub Releases](https://github.com/loopy-lim/omaroid/releases) |

## 기존 환경을 유지하는 경우

Lite는 아래 환경과 앱 데이터나 홈을 공유하지 않습니다. 기존 환경에서 쓰던 파일은 그 환경에 남습니다.

- **전체판·Surface Lab** — [이미지 내장형 시험판](../android/standalone/README.md#빌드-종류)과 [Android 직접 출력 실험 코드](../experiments/y900-android-output/)는 별도 설치 경로입니다. Lite 설치에 필요하지 않습니다.
- **Termux + Termux:X11** — [Y900 setup09](y900-setup09.md) · [명령과 단축키](termux-omarchy-current.md) · [설치와 재실행](termux-omarchy-installation.md) · [검증 기록](termux-omarchy-validation.md)
- **이전 Android 앱** — [Sway 빠른 시작](legacy-sway-quickstart-ko.md) · [Sway와 Omarchy 선택형 설치](omarchy-android-installation.md) · [당시 Y900 검증](y900-tablet-final.md)

## 연구와 개발 이력

- [그래픽 경로 조사](research/2026-10-19-y900-graphics-acceleration-next.md)와 [기기 점검표](y900-test-checklist.md)는 하드웨어·입력 실험을 위한 자료입니다. [계측 커널](../experiments/y900-gki/README.md)은 Lite 설치에 필요하지 않습니다.
- [연구 노트](research/) · [검증 기록](validation/) · [설계안](superpowers/specs/) · [개발 계획](plans/)
- [이전 README에 모아 둔 빌드별 기록](https://github.com/loopy-lim/omaroid/blob/f72694f7ea990ce17b08d00ad1332ba46308163b/README.md)

과거 문서의 ‘현재’와 ‘최신’은 기록 당시를 뜻합니다. `build/deliverables/` 등의 경로는 개발 환경의 로컬 파일이며 공개 다운로드 주소가 아닙니다. 다른 버전의 성능 측정값을 Lite 공개판의 성능으로 해석하지 마세요.
