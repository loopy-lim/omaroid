#!/data/data/com.termux/files/usr/bin/python3 -I
"""A1 — idle 커밋 발신자 규명(해법 문서 2026-11-20 §3-A1).

prepare: 런타임 env에 디버그 계측을 삽입하고 세션을 재시작한다.
  - guest(Hyprland): WAYLAND_DEBUG=1       → sessions/<token>/hyprland.log
    (Hyprland↔Weston 클라이언트 트래픽: wl_surface commit 계수의 출처)
  - native(Weston):   WESTON_DEBUG=timeline → sessions/<token>/weston.log
    (repaint 타임스탬프: X11-backend present 레이트)
restore: 삽입한 env를 제거하고 세션을 재시작해 측정 전 상태로 되돌린다.

env 주입은 experiments/hyprland-export-fence/device-activate-candidate.py 의
자리 패치 관례를 따른다(install.json runtime_files sha + PREFIX/bin/omaroid
래퍼 pin 갱신 포함). 로그 폭주로 커밋 루프가 느려질 수 있으니 관측 레이트는
하한으로 읽는다(20초 창 권장).
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

HOME = Path(os.environ['HOME'])
PREFIX = Path(os.environ['PREFIX'])
ROOT = HOME / '.local/share/omaroid'

ANCHOR_GUEST = r'(["\']HYPRLAND_SHM_PROFILE["\']\s*:\s*["\'][^"\']*["\']\s*,)'
ANCHOR_NATIVE = r'(["\']WESTON_X11_REFRESH_MHZ["\']\s*:\s*refresh\s*,)'
INSERTS = {
    'guest': ("WAYLAND_DEBUG", "1", ANCHOR_GUEST),
    'native': ("WESTON_DEBUG", "timeline", ANCHOR_NATIVE),
}


def runtime_env_path() -> Path:
    path = ROOT / 'omarchy_commands.py'
    if not path.is_file():
        raise SystemExit(f'runtime env source missing: {path}')
    return path


def rewrite(path: Path, mode: str) -> tuple[str, str]:
    text = path.read_text()
    for scope, (key, value, anchor) in INSERTS.items():
        pattern = rf'(["\']{key}["\']\s*:\s*["\'][^"\']*["\'])'
        if mode == 'prepare':
            if re.search(pattern, text):
                raise SystemExit(f'{key} already present — restore first')
            text, n = re.subn(anchor, rf'\1 \'{key}\': \'{value}\',', text, count=1)
            if n != 1:
                raise SystemExit(f'{key} insert failed ({scope} anchor)')
        else:
            text, n = re.subn(rf'\s*{pattern},?', '', text, count=1)
            if n != 1:
                raise SystemExit(f'{key} remove failed (was it inserted?)')
    old = path.read_bytes()
    new = text.encode()
    if old == new:
        raise SystemExit('no change produced')
    tmp = path.with_name(path.name + '.tmp-a1')
    tmp.write_bytes(new)
    tmp.replace(path)
    os.chmod(path, 0o600)
    return hashlib.sha256(old).hexdigest(), hashlib.sha256(new).hexdigest()


def republish(path: Path, old_sha: str, new_sha: str) -> None:
    install_path = ROOT / 'install.json'
    install = json.loads(install_path.read_text())
    files = install.get('runtime_files', {})
    if files.get('omarchy_commands.py') not in (None, old_sha):
        raise SystemExit('install.json sha mismatch — runtime drifted, abort')
    files['omarchy_commands.py'] = new_sha
    install_path.write_text(json.dumps(install, separators=(',', ':'), sort_keys=True) + '\n')
    wrapper = PREFIX / 'bin/omaroid'
    wt = wrapper.read_text()
    if old_sha in wt:
        wrapper.write_text(wt.replace(old_sha, new_sha))
        os.chmod(wrapper, 0o700)


def main() -> None:
    mode = sys.argv[1] if len(sys.argv) > 1 else ''
    if mode not in ('prepare', 'restore'):
        raise SystemExit('usage: device-a1-commit-count.py prepare|restore')
    subprocess.run(['omaroid', 'stop'], check=True)
    path = runtime_env_path()
    old_sha, new_sha = rewrite(path, mode)
    republish(path, old_sha, new_sha)
    out = subprocess.check_output(['omaroid', 'start'], text=True)
    print(json.dumps({'mode': mode, 'commandsSha': new_sha,
                      'start': json.loads(out)}, indent=2))


if __name__ == '__main__':
    main()
