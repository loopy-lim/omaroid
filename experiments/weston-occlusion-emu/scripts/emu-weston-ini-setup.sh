#!/data/data/com.termux/files/usr/bin/bash
P=/data/data/com.termux/files/usr
H=/data/data/com.termux/files/home
mkdir -p "$H/.config"
cat > "$H/.config/weston.ini" <<'EOF'
[shell]
client=/data/data/com.termux/files/usr/libexec/weston-desktop-shell

[core]
repaint-window=7
EOF
cat "$H/.config/weston.ini"
