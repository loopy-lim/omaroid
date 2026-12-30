#!/bin/bash
set -eu
if (( $# == 0 )); then echo '사용법: omaroid-x11 명령 [인자 ...]' >&2; exit 2; fi
umask 077
work=$(mktemp -d "$XDG_RUNTIME_DIR/x11.XXXXXXXX")
export XAUTHORITY=$work/authority
cleanup() {
    if [[ -n ${client:-} ]]; then kill "$client" 2>/dev/null || :; wait "$client" || :; fi
    if [[ -n ${server:-} ]]; then kill "$server" 2>/dev/null || :; wait "$server" || :; fi
    rm -rf -- "$work"
}
trap cleanup EXIT
trap 'exit 143' TERM HUP
trap 'exit 130' INT
mkdir -p /tmp/.X11-unix
cookie=$(mcookie)
touch "$XAUTHORITY"
printf 'add :0 . %s\n' "$cookie" | xauth -q
touch "$work/display"
Xwayland -decorate -geometry 1024x720 -shm -nolisten tcp -auth "$XAUTHORITY" -displayfd 3 3>"$work/display" &
server=$!
for ((n=0;n<100;n++)); do
    if read -r number <"$work/display" && [[ $number =~ ^[0-9]+$ ]]; then
        export DISPLAY=:$number GDK_BACKEND=x11 QT_QPA_PLATFORM=xcb
        printf 'add %s . %s\n' "$DISPLAY" "$cookie" | xauth -q
        "$@" <&0 &
        client=$!
        status=0
        wait -n -p finished "$client" "$server" || status=$?
        if [[ $finished == "$client" ]]; then
            unset client
            if [[ -f $work/profile.log ]] && ! grep -Eq '^OMAROID_BROWSER_CLOSED($|[[:space:]]|\[)' "$work/profile.log"; then
                echo '브라우저 프로필을 정상적으로 열고 저장했는지 확인할 수 없습니다.' >&2
                exit 1
            fi
            exit "$status"
        fi
        unset server
        exit 1
    fi
    kill -0 "$server"
    sleep .1
done
echo 'XWayland 시작 시간 초과' >&2
exit 1
