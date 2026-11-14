# 진단 영수증(build/diagnostics) 보관 정책

수립: 2026-11-13 · 근거: [그래픽 가속 재조사](../research/2026-11-13-graphics-acceleration-recheck.md) §2-1·§5-4, GitHub 이슈 #8

## 배경 — 검증 공백

모든 [실측] 근거 영수증(진단 JSON·`build.json`)이 기기 전용 `build/diagnostics/`에만 존재하고 `build/`가 통째로 gitignore돼 있어, 문서가 인용하는 receipt를 저장소 누구도 재검증할 수 없었다(재조사 §2-1, 검증 공백 1호).

**2026-11-13 감사 결과**: 문서들이 인용하는 `build/diagnostics/...` 고유 경로 문자열은 아래 재현 명령으로 799개다(정규식 경계에 따라 집계가 달라질 수 있음 — 이 문서 자체가 인용 예시로 몇 개를 더 포함하므로 제외하고 집계). `git ls-files build/diagnostics`는 0건으로, 이 호스트 작업사본에는 해당 디렉터리 자체가 부재(기기 전용)하여 직접 커밋된 원본 영수증은 없다. 다만 기존 `docs/validation/2026-10-12-native-fence-reproducibility.json`(`evidence[]` 23건 + `local_artifacts[]` 1건)과 `docs/validation/2026-10-12-scroll-reproducibility.json`(`sha256` 맵 17건)에 총 41건(위 799개 문서 문자열과 정확 일치 22건)이 이미 해시 위임돼 있고, 나머지(`gpu-defaults-deploy-20261020/`, `video-freeze-deploy-20261021/`, `hyprland-export-fence-*-20261019.json`, `y900-performance-20261007/` 등)는 커밋된 영수증·해시 위임이 모두 없는 상태다.

감사 재실행(참고):

```sh
grep -rhoE 'build/diagnostics/[^) `"'"'"']+' docs --include='*.md' --exclude=receipt-policy.md | sort -u | wc -l
git ls-files build/diagnostics | wc -l   # 직접 커밋된 영수증 수
```

## 정책 (하이브리드)

1. **원본 위치**: 기기 세션의 진단 영수증은 `build/diagnostics/<run-id>/`에 생성하는 현행 관계를 유지한다.
2. **인용 규칙 — 인용은 커밋된 증거로 귀결**: 문서가 `build/diagnostics/...` 경로를 수치·판정 근거로 인용한다면, 다음 중 하나로 반드시 귀결시킨다.
   - **선별 커밋**: 해당 JSON receipt를 **개별 경로 지정(`git add <path>`)**으로만 커밋한다. `.gitignore`는 `build/diagnostics/**/*.json` 추적을 열어두므로(`git add .` / `git add -A` 일괄 스테이징은 비인용 대형 trace JSON 유입을 막기 위해 금지), 비-JSON 파일은 규칙 3과 `.gitignore`로 차단한다.
   - **해시 위임**: 원본이 크거나 기기 외 반출이 부적절하면, 커밋된 해시 인벤토리에 `path + sha256 + bytes`로 위임한다. 표준 관례: [2026-10-12-native-fence-reproducibility.json](2026-10-12-native-fence-reproducibility.json) `evidence[]`(`path + sha256 + bytes` 형식; 이전 [2026-10-12-scroll-reproducibility.json](2026-10-12-scroll-reproducibility.json) `sha256` 맵은 `bytes` 미포함 초기 형식).
3. **raw 비-JSON 금지**: 캡처·스트림·바이너리(`.bin`·`.log` 원본·덤프 등)는 커밋하지 않는다. 필요하면 해시 위임이나 요약 JSON으로 대체한다. `.gitignore`가 기술적으로 차단한다.
4. **신규 문서 게이트**: [실측] 수치를 처음 인용하는 문서는 같은 커밋에 대응 receipt(또는 해시 인벤토리 항목)를 포함한다. 이후 감사에서 `인용 ⊆ 커밋+위임`이 어긋나면 그 문서의 해당 수치는 [실측]에서 [실측 공백]으로 강등한다.
5. **소급 복구는 순차**: 위 799건 문서 인용 중 미위임 항목은 원본이 기기에만 있으므로 일괄 복구하지 않는다. 다음 기기 세션부터 인용 빈도가 높은 디렉터리 순(후보: `gpu-defaults-deploy-20261020/` → `video-freeze-deploy-20261021/` → 미위임 `termux-omarchy-performance-20261012/` 잔여분)으로 규칙 2를 적용해 소급 커밋 또는 해시 위임한다.
6. **호스트 작업사본 전량 보존 + 개인 식별자 삭제(2026-11-14 지시)**: 이 호스트 작업사본에 존재하는 `build/diagnostics/<run-id>/*.json` 영수증은 인용 여부와 무관하게 개별 경로 지정으로 전량 커밋해 보존한다(규칙 2의 선별 기준을 상향). 커밋 전에 네트워크·기기 식별자(Tailscale IP·adb 엔드포인트, 기기 호스트명, 세션/머신-id 토큰 UUID)는 고정 placeholder(`redacted-*`)로 치환한다. 제품명에서 온 이름(`loopy-*` 스테이지·싱크 등)과 게스트 표준 경로(`/home/omarchy`)는 영수증의 사실 관계이므로 그대로 둔다. 비-JSON(스크린샷·로그·바이너리)과 `build/deliverables`·`build/cache` 재현 가능 산출물은 규칙 3과 현행 `.gitignore`대로 로컬 유지한다.

## 비고

- `docs/validation/` 최상위 요약 JSON·md 커밋 관례와 `docs/validation/*/`(raw 런 디렉터리) 로컬 유지 관례(기존 `.gitignore` 주석)는 그대로 유지되며, 이 정책은 `build/diagnostics` 축만 다룬다.
- 이 문서 수립(2026-11-13) 시점 기준 직접 커밋된 `build/diagnostics/` 파일은 0건이며(해시 위임 41건만 존재), 규칙 5의 소급 커밋은 기기 접근이 필요하다(GitHub 이슈 #1·#2·#5·#7과 같은 기기 세션에서 수행).
