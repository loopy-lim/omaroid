#!/bin/bash
set -euo pipefail
case ${1:-} in
    code)
        shift
        unset ELECTRON_RUN_AS_NODE VSCODE_IPC_HOOK_CLI
        if [[ ! -v ELECTRON_DISABLE_SANDBOX && -f /etc/profile.d/electron.sh ]] &&
            grep -Fxq 'export ELECTRON_DISABLE_SANDBOX=1' /etc/profile.d/electron.sh; then
            export ELECTRON_DISABLE_SANDBOX=1
        fi
        exec /usr/local/bin/code --ozone-platform=wayland --disable-dev-shm-usage \
            --user-data-dir="$HOME/.local/share/code" --extensions-dir="$HOME/.local/share/extensions" "$@" ;;
    web)
        shift
        if [[ ${OMAROID_LAB:-} == shortcut ]]; then
            profile="$XDG_RUNTIME_DIR/firefox"
            mkdir -m 700 "$profile"
            printf '%s\n' 'user_pref("network.proxy.type",1);' 'user_pref("network.proxy.http","127.0.0.1");' \
                'user_pref("network.proxy.http_port",1);' 'user_pref("network.proxy.ssl","127.0.0.1");' \
                'user_pref("network.proxy.ssl_port",1);' 'user_pref("network.dns.disabled",true);' \
                'user_pref("browser.shell.checkDefaultBrowser",false);' 'user_pref("browser.aboutwelcome.enabled",false);' \
                'user_pref("browser.startup.firstrunSkipsHomepage",true);' \
                'user_pref("datareporting.policy.dataSubmissionEnabled",false);' > "$profile/user.js"
            set -- --no-remote --new-instance -profile "$profile" "file://$XDG_RUNTIME_DIR/shortcut.html"
        fi
        unset OMAROID_CLIP
        MOZ_ENABLE_WAYLAND=1 exec firefox "$@" ;;
    browser|player)
        action=$1
        shift
        if [[ $action == player ]]; then
            read -r OMAROID_CLIP < "$XDG_RUNTIME_DIR/player-url"
            [[ $OMAROID_CLIP =~ ^http://127\.0\.0\.1:[0-9]+/[0-9a-f]{48}/$ ]]
            export XDG_CONFIG_HOME="$XDG_RUNTIME_DIR/player-config"
            set -- --user-data-dir="$XDG_RUNTIME_DIR/player-profile" --no-first-run --disable-background-networking \
                --disable-extensions --disable-sync --disable-component-update --disable-default-apps --disable-translate \
                --host-resolver-rules='MAP * ~NOTFOUND, EXCLUDE 127.0.0.1' --app="$OMAROID_CLIP"
        fi
        unset OMAROID_CLIP
        exec chromium --ozone-platform=wayland --ozone-platform-hint=wayland --disable-dev-shm-usage \
            --use-gl=angle --use-angle=vulkan --disable-features=Vulkan "$@" ;;
    *) exit 2 ;;
esac
