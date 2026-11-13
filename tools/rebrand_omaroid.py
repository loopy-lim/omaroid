#!/usr/bin/env python3
"""One-shot rebrand: Omaroid / omaroid → omaroid. Does not touch upstream Omarchy paths."""
from __future__ import annotations

import hashlib
import os
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
SKIP_DIRS = {'.git', 'build', '__pycache__', 'node_modules', '.venv'}
TEXT_SUFFIXES = {
    '.py', '.md', '.json', '.txt', '.toml', '.yml', '.yaml', '.sh', '.c', '.cc', '.cpp',
    '.h', '.hpp', '.patch', '.desktop', '.lua', '.service', '.in', '.cfg', '.conf',
    '.xml', '.gradle', '.properties', '.rs', '.lock', '.inc', '.schema.json',
}
# No suffix / scripts
TEXT_NAMES = {
    'omaroid-code-web', 'omaroid-code-web-export-profile', 'omaroid-display', 'omaroid-launch-webapp',
    'omaroid-native-browser', 'omaroid-video-direct', 'omaroid-vscode', 'omaroid-browser',
    'loopy-cache', 'omaroid', 'loopy-gl', 'loopy-graphics', 'loopy-launcher',
    'loopy-ready', 'loopy-remote', 'loopy-remote-desktop', 'loopy-status',
    'omarchy-proot-settings', 'run_on_device.sh', 'Dockerfile', 'Makefile', 'README',
}

# Longest-first replacements. Do NOT rewrite upstream omarchy-android /home/omarchy.
REPLACEMENTS = [
    ('Omaroid', 'Omaroid'),
    ('omaroid-personal-nvim', 'omaroid-personal-nvim'),
    ('omaroid-profile', 'omaroid-profile'),
    ('omaroid-build', 'omaroid-build'),
    ('omaroid', 'omaroid'),
    ('omaroid', 'omaroid'),
    ('LOOPY_OMARCHY', 'OMAROID'),
    ('omaroid-code-web-export-profile', 'omaroid-code-web-export-profile'),
    ('omaroid-native-browser', 'omaroid-native-browser'),
    ('omaroid-video-direct', 'omaroid-video-direct'),
    ('omaroid-launch-webapp', 'omaroid-launch-webapp'),
    ('loopy-remote-desktop', 'omaroid-remote-desktop'),
    ('omaroid-browser-performance', 'omaroid-browser-performance'),
    ('omaroid-native-chromium', 'omaroid-native-chromium'),
    ('omaroid-code-web', 'omaroid-code-web'),
    ('omaroid', 'omaroid'),
    ('Omaroid', 'Omaroid'),
    ('omaroid-display', 'omaroid-display'),
    ('omaroid-vscode', 'omaroid-vscode'),
    ('omaroid-native', 'omaroid-native'),
    ('omaroid-browser', 'omaroid-browser'),
    ('loopy-cache', 'omaroid-cache'),
    ('loopy-graphics', 'omaroid-graphics'),
    ('loopy-launcher', 'omaroid-launcher'),
    ('loopy-ready', 'omaroid-ready'),
    ('loopy-remote', 'omaroid-remote'),
    ('loopy-status', 'omaroid-status'),
    ('loopy-gl', 'omaroid-gl'),
    ('OmaroidGpuRecovery', 'OmaroidGpuRecovery'),
    ('OmaroidShmReadback', 'OmaroidShmReadback'),
    ('wayland-omaroid', 'wayland-omaroid'),
    ('dev.loopy.desktop', 'dev.omaroid.app'),
    ('dev.loopy.browser', 'dev.omaroid.browser'),
    ('dev.loopy.RemoteDesktop', 'dev.omaroid.RemoteDesktop'),
    ('dev.loopy.RemoteConnections', 'dev.omaroid.RemoteConnections'),
    ('dev.loopy.android', 'dev.omaroid.android'),
    ('dev.loopy.keybridge', 'dev.omaroid.keybridge'),
]

# Path segment renames after content rewrite (relative to REPO)
PATH_RENAMES = [
    # termux CLI helpers
    ('termux/omaroid-code-web-export-profile', 'termux/omaroid-code-web-export-profile'),
    ('termux/omaroid-native-browser.desktop', 'termux/omaroid-native-browser.desktop'),
    ('termux/omaroid-video-direct.desktop', 'termux/omaroid-video-direct.desktop'),
    ('termux/omaroid-code-web.desktop', 'termux/omaroid-code-web.desktop'),
    ('termux/omaroid-vscode.desktop', 'termux/omaroid-vscode.desktop'),
    ('termux/omaroid-native-browser', 'termux/omaroid-native-browser'),
    ('termux/omaroid-video-direct', 'termux/omaroid-video-direct'),
    ('termux/omaroid-launch-webapp', 'termux/omaroid-launch-webapp'),
    ('termux/omaroid-code-web', 'termux/omaroid-code-web'),
    ('termux/omaroid-display', 'termux/omaroid-display'),
    ('termux/omaroid-vscode', 'termux/omaroid-vscode'),
    # guest bins
    ('guest/desktop/usr/local/bin/loopy-remote-desktop', 'guest/desktop/usr/local/bin/omaroid-remote-desktop'),
    ('guest/desktop/usr/local/bin/omaroid-browser', 'guest/desktop/usr/local/bin/omaroid-browser'),
    ('guest/desktop/usr/local/bin/loopy-cache', 'guest/desktop/usr/local/bin/omaroid-cache'),
    ('guest/desktop/usr/local/bin/omaroid', 'guest/desktop/usr/local/bin/omaroid'),
    ('guest/desktop/usr/local/bin/loopy-gl', 'guest/desktop/usr/local/bin/omaroid-gl'),
    ('guest/desktop/usr/local/bin/loopy-graphics', 'guest/desktop/usr/local/bin/omaroid-graphics'),
    ('guest/desktop/usr/local/bin/loopy-launcher', 'guest/desktop/usr/local/bin/omaroid-launcher'),
    ('guest/desktop/usr/local/bin/loopy-ready', 'guest/desktop/usr/local/bin/omaroid-ready'),
    ('guest/desktop/usr/local/bin/loopy-remote', 'guest/desktop/usr/local/bin/omaroid-remote'),
    ('guest/desktop/usr/local/bin/loopy-status', 'guest/desktop/usr/local/bin/omaroid-status'),
    # guest lib/share
    ('guest/desktop/usr/local/lib/omaroid/omaroid_input_trace.py', 'guest/desktop/usr/local/lib/omaroid/omaroid_input_trace.py'),
    ('guest/desktop/usr/local/lib/omaroid/omaroid_chords.py', 'guest/desktop/usr/local/lib/omaroid/omaroid_chords.py'),
    ('guest/desktop/usr/local/lib/omaroid/omaroid_input.py', 'guest/desktop/usr/local/lib/omaroid/omaroid_input.py'),
    ('guest/desktop/usr/local/lib/omaroid/omaroid_ime.py', 'guest/desktop/usr/local/lib/omaroid/omaroid_ime.py'),
    ('guest/desktop/usr/local/lib/omaroid', 'guest/desktop/usr/local/lib/omaroid'),
    ('guest/desktop/usr/share/omaroid', 'guest/desktop/usr/share/omaroid'),
    # native C++ identifiers as filenames
    ('native/omarchy/watchdog/OmaroidGpuRecovery.hpp', 'native/omarchy/watchdog/OmaroidGpuRecovery.hpp'),
    ('native/omarchy/hyprtoolkit/src/renderer/gl/OmaroidShmReadback.hpp',
     'native/omarchy/hyprtoolkit/src/renderer/gl/OmaroidShmReadback.hpp'),
    ('native/omarchy/hyprtoolkit/src/renderer/gl/OmaroidShmReadback.cpp',
     'native/omarchy/hyprtoolkit/src/renderer/gl/OmaroidShmReadback.cpp'),
    ('native/omarchy/hyprland/src/render/gl/OmaroidShmReadback.hpp',
     'native/omarchy/hyprland/src/render/gl/OmaroidShmReadback.hpp'),
    ('native/omarchy/hyprland/src/render/gl/OmaroidShmReadback.cpp',
     'native/omarchy/hyprland/src/render/gl/OmaroidShmReadback.cpp'),
]


def is_text(path: Path) -> bool:
    if path.suffix in TEXT_SUFFIXES or path.name.endswith('.schema.json'):
        return True
    if path.name in TEXT_NAMES or path.name.startswith('loopy-') or path.name.startswith('omaroid-'):
        return True
    if path.suffix == '' and path.is_file() and path.stat().st_size < 200_000:
        try:
            sample = path.read_bytes()[:4096]
        except OSError:
            return False
        if b'\0' in sample:
            return False
        try:
            sample.decode('utf-8')
            return True
        except UnicodeDecodeError:
            return False
    return False


def rewrite_text(data: str) -> str:
    out = data
    for old, new in REPLACEMENTS:
        out = out.replace(old, new)
    # Guest passwd GECOS / username in identity helpers (word-boundary-ish)
    out = re.sub(r'\bloopy:x:', 'omaroid:x:', out)
    out = re.sub(r'"loopy"', '"omaroid"', out)
    out = re.sub(r"'loopy'", "'omaroid'", out)
    return out


def iter_files():
    for root, dirs, files in os.walk(REPO):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS and not d.startswith('.')]
        for name in files:
            path = Path(root) / name
            if path.resolve() == Path(__file__).resolve():
                continue
            yield path


def main():
    changed = 0
    for path in iter_files():
        if not is_text(path):
            continue
        raw = path.read_bytes()
        try:
            text = raw.decode('utf-8')
        except UnicodeDecodeError:
            continue
        new = rewrite_text(text)
        if new != text:
            path.write_text(new)
            changed += 1
            print('content', path.relative_to(REPO))

    # Path renames: deepest paths first
    for src_rel, dst_rel in sorted(PATH_RENAMES, key=lambda p: -len(p[0])):
        src, dst = REPO / src_rel, REPO / dst_rel
        if not src.exists():
            continue
        dst.parent.mkdir(parents=True, exist_ok=True)
        if dst.exists():
            raise SystemExit(f'rename collision: {dst_rel}')
        src.rename(dst)
        print('rename', src_rel, '->', dst_rel)

    # KIT constant refresh for older lock catalogs too
    for lock in REPO.glob('third_party/termux-omarchy-setup*.lock.json'):
        text = lock.read_text()
        new = rewrite_text(text)
        if new != text:
            lock.write_text(new)
            print('lock', lock.name)

    print('files_rewritten', changed)


def sha_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def recompute_pins():
    install = REPO / 'termux/omarchy_install.py'
    text = install.read_text()
    runtime_files = [
        'omarchy_proot.py', 'omarchy_commands.py', 'omarchy.py', 'processes.py',
        'omarchy_runtime.py', 'omarchy_resources.py', 'omarchy_boot.py',
        'omarchy_input.py', 'omarchy_audio.py', 'omarchy_android.py',
        'omarchy_android_client.py',
    ]
    for name in runtime_files:
        digest = sha_file(REPO / 'termux' / name)
        text = re.sub(
            rf"('{re.escape(name)}': ')[0-9a-f]{{64}}(')",
            rf"\g<1>{digest}\2",
            text,
            count=1,
        )
    install.write_text(text)
    print('RUNTIME_SHA updated')

    catalog = REPO / 'third_party/termux-omarchy-setup-20261009-08.lock.json'
    catalog_sha = sha_file(catalog)
    pkg = REPO / 'tools/package_termux_omarchy_setup.py'
    pkg_text = pkg.read_text()
    pkg_text = re.sub(
        r"CATALOG_SHA = '[0-9a-f]{64}'",
        f"CATALOG_SHA = '{catalog_sha}'",
        pkg_text,
        count=1,
    )
    pkg_text = pkg_text.replace(
        "KIT = 'Omaroid-Termux-native-setup-20261009-08'",
        "KIT = 'Omaroid-Termux-native-setup-20261009-08'",
    )
    # Ensure KIT line exists after rebrand
    if "KIT = 'Omaroid-" in pkg_text:
        pkg_text = pkg_text.replace('Omaroid-', 'Omaroid-')
    pkg.write_text(pkg_text)
    print('CATALOG_SHA', catalog_sha)


if __name__ == '__main__':
    if len(sys.argv) > 1 and sys.argv[1] == 'pins':
        recompute_pins()
    else:
        main()
        recompute_pins()
