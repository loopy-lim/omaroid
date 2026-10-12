#!/usr/bin/env python3
"""Pin the portable Mac shell tools using the existing verified Alpine indexes."""
import json
from extend_remote_lock import ROOT, extend

REQUESTED = ('zsh', 'zsh-autosuggestions', 'zsh-syntax-highlighting', 'tmux',
             'fzf', 'fd', 'bat', 'eza', 'zoxide', 'nodejs', 'npm', 'pnpm')

if __name__ == '__main__':
    result = extend(requested=REQUESTED)
    destination = ROOT / 'build/diagnostics/tablet-shell-lock/receipt.json'
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open('x') as output:
        json.dump(result, output, indent=2)
        output.write('\n')
    print(json.dumps({'packages_added': [p['name'] for p in result['added_packages']],
                      'desktop_lock_sha256': result['desktop_lock_sha256']}, indent=2))
