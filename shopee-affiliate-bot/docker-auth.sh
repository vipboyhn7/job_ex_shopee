#!/bin/sh
set -eu
umask 077

work_dir=$(mktemp -d)
window_manager_pid=
vnc_pid=
web_pid=
cleanup() {
    if [ -n "$web_pid" ]; then kill "$web_pid" 2>/dev/null || true; fi
    if [ -n "$vnc_pid" ]; then kill "$vnc_pid" 2>/dev/null || true; fi
    if [ -n "$window_manager_pid" ]; then kill "$window_manager_pid" 2>/dev/null || true; fi
    rm -f "$work_dir/password"
    rmdir "$work_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

password=$(python3 -c 'import secrets; print(secrets.token_urlsafe(6))')
printf '%s\n' "$password" > "$work_dir/password"
openbox &
window_manager_pid=$!
x11vnc -quiet -localhost -rfbport 5900 -forever -noxdamage -passwdfile "$work_dir/password" &
vnc_pid=$!
websockify --web /usr/share/novnc 6080 127.0.0.1:5900 &
web_pid=$!

printf 'Mở http://127.0.0.1:%s/vnc.html?autoconnect=1&resize=scale\n' "${BOT_LOGIN_PORT:-6080}"
printf 'Mật khẩu cửa sổ đăng nhập lần này: %s\n' "$password"
"$@"
