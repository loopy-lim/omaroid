#!/bin/bash
set -eu
[[ ${OMAROID_CHECK:-} == apps ]]
cd "$(mktemp -d "$HOME/test.XXXXXXXX")"
magick -size 320x180 gradient:navy-cyan 'test image.png'
printf '%%!PS\n/Helvetica findfont 24 scalefont setfont 50 600 moveto (Omaroid PDF) show showpage\n' | ps2pdf - 'test document.pdf'
ffmpeg -nostdin -v error -f lavfi -i testsrc2=size=320x180:rate=12 -t 5 -c:v libx264 -threads 2 'test video.mp4'
printf 'Omaroid text\n' > 'test text.txt'
if omaroid-open missing || omaroid-open /dev/null || omaroid-open /usr/bin/bash; then exit 1; fi
check_window() {
    local app=$1 file=${2:-}
    if [[ -n $file ]]; then gio open "$file" >"$XDG_RUNTIME_DIR/$app.log" 2>&1; fi
    for ((n=0;n<80;n++)); do
        if [[ $(hyprctl -j activewindow | jq -r .class) == "$app" ]]; then
            sleep 1
            hyprctl -j activewindow | jq -e --arg app "$app" --arg file "$file" \
                'select(.class == $app and (.title | contains($file))) | {class,title}'
            return
        fi
        sleep .1
    done
    if [[ -n $file ]]; then tail -8 "$XDG_RUNTIME_DIR/$app.log"; fi
    hyprctl -j clients | jq '.[] | {class,title}'
    exit 1
}
touch "$XDG_RUNTIME_DIR/apps-ready"
check_window org.gnome.Nautilus
check_window imv 'test image.png'
check_window org.gnome.Evince 'test document.pdf'
check_window mpv 'test video.mp4'
check_window foot 'test text.txt'
echo APPS_OK
