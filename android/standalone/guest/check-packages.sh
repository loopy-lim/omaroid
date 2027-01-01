#!/bin/bash
set -euo pipefail
[[ ${OMAROID_CHECK:-} == packages || ${OMAROID_CHECK:-} == kept ]]
cd "$HOME"
source /run/ao/user-env.sh
export LC_ALL=C
store=/opt/omaroid-packages
if [[ $OMAROID_CHECK == kept ]]; then
    [[ -d $store/bootstrap && $(pacman -Q) == "$(<"$store/first")" ]]
    [[ $(pacman -Q ripgrep) == ripgrep\ * ]]
    if pacman -Q fd >/dev/null 2>&1; then exit 1; fi
    rg -Fx 'Omaroid search' sample.txt
    node --version | grep -E '^v[0-9]+\.'
    curl --version | grep -F 'OpenSSL/'
    [[ -L /usr/share/nvim && -f /usr/share/nvim/runtime/doc/help.txt ]]
    [[ -x $store/launch/xeyes && ! -e $store/launch/nvim ]]
    [[ $(<"$store/base-before") == "$(/usr/bin/pacman -Q)" ]]
    touch "$XDG_RUNTIME_DIR/kept-ok"
    echo KEPT_OK
    exit 0
fi
/usr/bin/pacman -Q > "$store/base-before"
sudo pacman -S --noconfirm ripgrep fd
pacman -Q ripgrep fd
printf 'Omaroid search\n' > sample.txt
rg -Fx 'Omaroid search' sample.txt
fd --max-depth 1 -t f '^sample\.txt$' | grep -E '(^|/)sample.txt$'
first=$(pacman -Q)
if sudo pacman -S --noconfirm omaroid-invalid-no-such-pkg; then exit 1; fi
if sudo pacman -R --noconfirm bash; then exit 1; fi
[[ $(pacman -Q) == "$first" ]]
sudo pacman -R --noconfirm fd
if pacman -Q fd; then exit 1; fi
rg -Fx 'Omaroid search' sample.txt
# The repository curl needs OpenSSL 4 while the base image carries 3: the store holds both versions side by side.
sudo pacman -S --noconfirm curl
base=$(/usr/bin/pacman -Q curl openssl)
store_versions=$(pacman -Q curl openssl)
[[ $base != "$store_versions" ]]
[[ -f $store/root/usr/lib/libssl.so.4 ]]
curl --version | grep -F 'OpenSSL/'
/usr/bin/curl --version | grep -F 'curl 8.21'
sudo pacman -S --noconfirm --needed tmux neovim nodejs bun xorg-xauth xorg-xeyes
hash -r
for tool in rg tmux nvim node bun curl; do
    path=$(command -v "$tool")
    echo "$tool: $path"
    [[ $path == "$store/"* ]]
done
node --version | grep -E '^v[0-9]+\.'
pacman -Ql ripgrep | grep -F 'usr/bin/rg'
[[ -L /usr/share/nvim && -f /usr/share/nvim/runtime/doc/help.txt ]]
grep -Fxq usr/share/nvim /.omaroid-view.list
nvim --clean --headless '+call setline(1, "Omaroid")' '+w! edited.txt' +qa
grep -Fx Omaroid edited.txt
tmux -L packages new-session -d -s packages 'sleep 20'
tmux -L packages has-session -t packages
tmux -L packages kill-server
printf '%s\n' '{"name":"example","private":true,"dependencies":{"is-number":"7.0.0"},"scripts":{"dev":"node main.js"}}' >package.json
printf '%s\n' 'if (!require("is-number")(42)) process.exit(1); console.log("RESULT", 6*7)' > main.js
bun install
bun run dev | grep -Fx 'RESULT 42'
node main.js | grep -Fx 'RESULT 42'
[[ $(command -v xeyes) == "$store/launch/xeyes" ]]
xeyes -geometry 400x300 & eyes=$!
for ((n=0;n<60;n++)); do
    kill -0 "$eyes"
    for authority in "$XDG_RUNTIME_DIR"/x11.*/authority; do
        display=${authority%/*}/display
        [[ -f $authority && -s $display ]] || continue
        if XAUTHORITY=$authority DISPLAY=:$(<"$display") xprop -name xeyes WM_CLASS 2>/dev/null | grep -i xeyes; then found=1; break 2; fi
    done
    sleep .2
done
kill -TERM "$eyes"
wait "$eyes" || true
[[ ${found:-0} == 1 ]]
pacman -Syu --noconfirm | tail -2
[[ -z $(pacman -Qu) ]]
pacman -Q ripgrep
rg -Fx 'Omaroid search' sample.txt
[[ $(<"$store/base-before") == "$(/usr/bin/pacman -Q)" ]]
pacman -Q > "$store/first"
touch "$XDG_RUNTIME_DIR/packages-ok"
echo PACKAGES_OK
