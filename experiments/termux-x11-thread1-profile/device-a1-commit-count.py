#!/data/data/com.termux/files/usr/bin/python3 -I
"""A1 — idle 커밋 발신자 규명(해법 문서 2026-11-20 §3-A1).

prepare: 런타임 env에 디버그 계측을 삽입하고 세션을 재시작한다.
  - guest(Hyprland): WAYLAND_DEBUG=1       → sessions/<token>/hyprland.log
    (Hyprland↔Weston 클라이언트 트래픽: wl_surface commit 계수의 출처)
  - native(Weston):   WESTON_DEBUG=timeline → sessions/<token>/weston.log
    (repaint 타임스탬프: X11-backend present 레이트)
restore: 삽입한 env를 제거하고 세션을 재시작해 측정 전 상태로 되돌린다.

대상 파일은 기기 배포 변형(omarchy_commands.py 49de5793… 기준):
  - guest env는 dict 리터럴 → HYPRLAND_SHM_PROFILE 항목 뒤에 삽입
  - native env는 dict(runtime.env, …) 마지막 kwarg가 WESTON_X11_REFRESH_MHZ=refresh)
    → 닫는 괄호 뒤에 native['WESTON_DEBUG'] = 'timeline' 대입문 추가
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
ANCHOR_NATIVE = r'(WESTON_X11_REFRESH_MHZ=refresh\)\n)'
NATIVE_LINE = "    native['WESTON_DEBUG'] = 'timeline'\n"


def rewrite(text: str, mode: str) -> str:
    if mode == 'prepare':
        if re.search(r'(["\']WAYLAND_DEBUG["\']\s*:)', text):
            raise SystemExit('WAYLAND_DEBUG already present — restore first')
        text, n = re.subn(ANCHOR_GUEST, r"\1 'WAYLAND_DEBUG': '1',", text, count=1)
        if n != 1:
            raise SystemExit('WAYLAND_DEBUG insert failed (guest anchor)')
        if "native['WESTON_DEBUG']" in text:
            raise SystemExit('WESTON_DEBUG already present — restore first')
        text, n = re.subn(ANCHOR_NATIVE, lambda m: m.group(1) + NATIVE_LINE, text, count=1)
        if n != 1:
            raise SystemExit('WESTON_DEBUG insert failed (native anchor)')
    else:
        text, n = re.subn(r"\s*['\"]WAYLAND_DEBUG['\"]\s*:\s*['\"][^'\"]*['\"],?", '', text, count=1)
        if n != 1:
            raise SystemExit('WAYLAND_DEBUG remove failed (was it inserted?)')
        text, n = re.subn(r"\n\s*native\['WESTON_DEBUG'\] = 'timeline'", '', text, count=1)
        if n != 1:
            raise SystemExit('WESTON_DEBUG remove failed (was it inserted?)')
    return text


def main() -> None:
    mode = sys.argv[1] if len(sys.argv) > 1 else ''
    if mode not in ('prepare', 'restore'):
        raise SystemExit('usage: device-a1-commit-count.py prepare|restore')
    subprocess.run(['omaroid', 'stop'], check=True)
    path = ROOT / 'omarchy_commands.py'
    if not path.is_file():
        raise SystemExit(f'runtime env source missing: {path}')
    text = path.read_text()
    old = path.read_bytes()
    new = rewrite(text, mode).encode()
    if old == new:
        raise SystemExit('no change produced')
    tmp = path.with_name(path.name + '.tmp-a1')
    tmp.write_bytes(new)
    tmp.replace(path)
    os.chmod(path, 0o600)
    old_sha = hashlib.sha256(old).hexdigest()
    new_sha = hashlib.sha256(new).hexdigest()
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
    out = subprocess.check_output(['omaroid', 'start'], text=True)
    # omaroid start는 진행 페이즈(비JSON) + 결과 JSON 여러 줄을 낸다 — 마지막 JSON만 파싱.
    start = None
    for line in reversed(out.splitlines()):
        line = line.strip()
        if line.startswith('{'):
            start = json.loads(line)
            break
    print(json.dumps({'mode': mode, 'commandsSha': new_sha, 'start': start}, indent=2))


if __name__ == '__main__':
    main()
