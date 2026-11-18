#!/bin/sh
# experiments/termux-x11-thread1-profile — 계측 패치 계약 검증 (레포 patch -p1 -F 0 규칙).
#
# 핀 fa3a8b430e2896a19f44c99a9cb056254615ae06 소스 체크아웃 디렉터리를 받아
# (1) --dry-run, (2) 실제 적용, (3) -R 역적용, (4) 원본과의 전수 diff 가
# 모두 깨끗한지 확인한다. 검증 대상 트리는 완전히 pristine이어야 하고
# 검증 후 트리는 다시 pristine으로 되돌아간다.
#
# 사용법: verify_patch.sh /path/to/termux-x11@fa3a8b4

set -eu

src="${1:?usage: verify_patch.sh <termux-x11 source dir at pin fa3a8b4>}"
src=$(cd "$src" && pwd)
patch_file=$(cd "$(dirname "$0")" && pwd)/termux-x11-thread1-counters.patch

[ -f "$src/lorie/src/main/cpp/lorie/InitOutput.c" ] || {
    echo "FAIL: $src 는 termux-x11 소스 루트가 아니다 (lorie/src/main/cpp/lorie/InitOutput.c 없음)" >&2
    exit 1
}
[ -f "$src/lorie/src/main/cpp/lorie/thread1_counters.c" ] && {
    echo "FAIL: $src 가 pristine이 아니다 (thread1_counters.c 가 이미 있다)" >&2
    exit 1
}

backup=$(mktemp -d)
trap 'rm -rf "$backup"' EXIT
cp -a "$src" "$backup/pristine"

cd "$src"
echo "== dry-run =="
patch -p1 -F 0 --dry-run < "$patch_file"
echo "== apply =="
patch -p1 -F 0 < "$patch_file"
echo "== reverse =="
patch -R -p1 -F 0 < "$patch_file"
echo "== diff vs pre-verify copy =="
diff -r "$src" "$backup/pristine"

echo "PASS: dry-run/apply/reverse 모두 깨끗, 트리는 pristine 복원됨"
