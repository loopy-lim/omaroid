# Cloudflare Pages 배포 (Omaroid)

홍보 사이트를 정적 산출물(`dist/`)로 Cloudflare Pages에 올립니다.

- Pages 프로젝트명: `omaroid`
- 커스텀 도메인: `omaroid.ll3.dev`
- 산출물: `site/dist/` (`vite build`)

## 1. Cloudflare / GitHub 시크릿 (사람)

1. Cloudflare에서 Pages 프로젝트 `omaroid` 생성(production branch = `main`). 없으면 첫 `wrangler pages deploy` 때 생성해도 됩니다.
2. 커스텀 도메인 `omaroid.ll3.dev` 연결(DNS는 Cloudflare가 안내하는 CNAME).
3. GitHub 저장소 Secrets:
   - `CLOUDFLARE_ACCOUNT_ID`
   - `CLOUDFLARE_API_TOKEN` (Account → Cloudflare Pages → Edit)

## 2. 로컬 수동 배포

```bash
cd site
bun install
bun run typecheck
bun run build
npx wrangler login   # 최초 1회
bun run deploy
```

## 3. CI

`.github/workflows/deploy-pages.yml` — `main` push(`site/**` 변경) 또는 `workflow_dispatch` 시 빌드 후 `wrangler pages deploy`.
