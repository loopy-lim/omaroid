#!/bin/bash
set -euo pipefail
[[ ${OMAROID_CHECK:-} == project ]]
cd "$HOME"
source /run/ao/user-env.sh
export LC_ALL=C
sudo pacman -S --needed --noconfirm git bun
rev=71975814923bf5bab05d5cd8035dcf8d054fb315
git init -q project
cd project
timeout 60 git fetch -q --depth 1 https://github.com/loopy-lim/omaroid.git "$rev"
git sparse-checkout set site
git checkout -q -b studio "$rev"
cd site
mkdir -p "$HOME/.config/Code/User"
printf '%s\n' '{"workbench.startupEditor":"none","telemetry.telemetryLevel":"off","workbench.welcomePage.walkthroughs.openOnInstall":false}' > "$HOME/.config/Code/User/settings.json"
code --disable-extensions --skip-welcome --skip-release-notes --goto "$PWD/index.html:12:40" >editor.log 2>&1 &
for ((n=0;n<160;n++)); do
    if hyprctl -j activewindow | grep -Fq index.html; then
        touch "$XDG_RUNTIME_DIR/editor-ready"
        break
    fi
    sleep .25
done
for ((n=0;n<80;n++)); do
    if grep -Fq 'content="omaroidOmaroid' index.html; then break; fi
    sleep .25
done
grep -F 'content="omaroidOmaroid' index.html
timeout 90 bun install --backend=copyfile --network-concurrency=4 --frozen-lockfile --ignore-scripts >install.log 2>&1 || { tail -15 install.log; exit 1; }
timeout 60 bun run build >build.log 2>&1 || { tail -12 build.log; exit 1; }
grep -F 'content="omaroidOmaroid' dist/index.html
bun -e 'import {existsSync} from "node:fs"; const html = await Bun.file("dist/index.html").text(); if (!html.includes("omaroidOmaroid") || ![...html.matchAll(/src="(\/assets\/[^"?]+\.js)"/g)].some(m=>existsSync("dist"+m[1]))) throw Error("Missing entrypoint")'
git diff --check -- index.html
git add -- index.html
git -c user.name=Omaroid -c user.email=test@example.invalid -c commit.gpgsign=false commit -qm 'Check local editor change' -- index.html
git show HEAD:site/index.html | grep -F 'content="omaroidOmaroid'
echo PROJECT_LOCAL_COMMIT_OK
cd dist
python3 -I -u - <<'PY'
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import os
import time

runtime = Path(os.environ['XDG_RUNTIME_DIR'])
with ThreadingHTTPServer(('127.0.0.1', 0), SimpleHTTPRequestHandler) as server:
    server.timeout = .2
    (runtime/'port').write_text(str(server.server_port))
    (runtime/'port').rename(runtime/'preview-port')
    deadline = time.monotonic() + 30
    while not (runtime/'preview-ok').exists():
        if time.monotonic() > deadline:
            raise TimeoutError('Web preview')
        server.handle_request()
PY
echo PROJECT_PREVIEW_OK
