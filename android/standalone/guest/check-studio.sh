#!/bin/bash
set -euo pipefail
[[ ${OMAROID_CHECK:-} == studio ]]
cd "$HOME"
source /run/ao/user-env.sh
export LC_ALL=C
sudo pacman -S --needed --noconfirm neovim nodejs npm tmux
command -v nvim tmux node npm >/dev/null
nvim --clean --headless '+call setline(1, "한글 입력")' '+w! hangul.txt' +qa
grep -Fx '한글 입력' hangul.txt
omaroid-studio ai
pi --help >pi.txt
codex --help >codex.txt
grep -qi 'usage' pi.txt
grep -qi 'usage' codex.txt
echo STUDIO_CLI_OK
mkdir -p next/pages
cd next
export NEXT_TELEMETRY_DISABLED=1 NODE_ENV=production
printf '%s\n' '{"private":true,"dependencies":{"next":"16.5.3","react":"19.3.1","react-dom":"19.3.1"}}' >package.json
printf '%s\n' 'export default function Page(){return <h1>Omaroid Next</h1>}' >pages/index.jsx
printf '%s\n' 'module.exports={experimental:{cpus:1}}' >next.config.js
bun install --ignore-scripts --backend=copyfile --network-concurrency=4 >install.log 2>&1 || { tail -15 install.log; exit 1; }
node node_modules/next/dist/bin/next build --webpack >build.log 2>&1 || { tail -24 build.log; exit 1; }
grep -q 'Omaroid Next' .next/server/pages/index.html
echo STUDIO_NEXT_OK
