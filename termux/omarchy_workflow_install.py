"""Install the pinned personal shell, terminal bindings and TUI/remote entries."""
import argparse
import json
import os
from pathlib import Path

import omarchy_guest_install as guest

COMPONENT = guest.Component(
    'f6227b03cc7a24b946b615589bfb1ddf7ddede999da8fe42de4697c6bce0c5cf', 71680, '74f20e68ac2e3a632306c1379f927cabc01ab8a7d46ba71213d1e40c1f863d08', 2672,
    'guest-personal-workflow', 'workflow-install.json', (
        ('home/omarchy/.config/foot/foot.ini', 0o644),
        ('home/omarchy/.config/hypr/bindings.lua', 0o644),
        ('home/omarchy/.config/tmux/tmux.conf', 0o644),
        ('usr/share/omarchy/bin/omarchy-launch-tui', 0o755),
    ))


def validate(payload, manifest):
    return guest.Payload(payload, manifest, component=COMPONENT)


def install(payload, manifest, home, prefix):
    return guest.install(payload, manifest, home, prefix, component=COMPONENT)


def main(argv=None):
    parser = argparse.ArgumentParser(description='Install pinned Omarchy personal and remote workflow')
    parser.add_argument('--payload', type=Path, required=True)
    parser.add_argument('--manifest', type=Path, required=True)
    args = parser.parse_args(argv)
    print(json.dumps(install(args.payload, args.manifest, os.environ['HOME'], os.environ['PREFIX']), sort_keys=True))


if __name__ == '__main__':
    main()
