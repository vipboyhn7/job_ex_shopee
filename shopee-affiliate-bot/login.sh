#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077

fail() {
    echo "$1" >&2
    exit 1
}

docker_login() {
    [ "$(uname -s)" = Linux ] || fail 'Chế độ Docker cần phiên đồ họa X11 hoặc XWayland trên Linux.'
    display=${DISPLAY:-}
    case "$display" in
        unix:*) display=${display#unix} ;;
        :*) ;;
        *) fail 'Mở terminal trên Ubuntu Desktop để đăng nhập. Với máy chỉ có SSH, xem cách nhập phiên trong README.' ;;
    esac
    display_number=${display#:}
    display_number=${display_number%%.*}
    [ -S "/tmp/.X11-unix/X$display_number" ] || fail 'Không tìm thấy socket X11 của phiên Ubuntu Desktop.'
    command -v xauth >/dev/null 2>&1 || fail 'Cài xauth bằng sudo apt install xauth, rồi chạy lại ./login.sh.'

    auth_dir=$(mktemp -d)
    auth_file="$auth_dir/Xauthority"
    trap 'rm -f "$auth_file"; rmdir "$auth_dir"' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    touch "$auth_file"
    # Use one display cookie and allow the container hostname to differ.
    cookie=$(xauth nlist "$display")
    [ -n "$cookie" ] || fail 'Không đọc được cookie X11. Hãy chạy bằng tài khoản đang đăng nhập Ubuntu Desktop.'
    printf '%s\n' "$cookie" | sed 's/^..../ffff/' | xauth -f "$auth_file" nmerge -
    [ -s "$auth_file" ] || fail 'Không tạo được tệp xác thực X11 cho Chromium.'
    # The private parent directory protects the cookie on the host. The bot user needs read access to the mount.
    chmod 644 "$auth_file"

    docker compose run --rm --no-deps --pull missing \
        -e "DISPLAY=$display" -e XAUTHORITY=/tmp/bot.Xauthority \
        -v /tmp/.X11-unix:/tmp/.X11-unix:ro -v "$auth_file:/tmp/bot.Xauthority:ro" \
        bot auth
}

case "${1:-}" in
    --docker)
        docker_login
        exit 0
        ;;
    --local) ;;
    '')
        if [ "$(uname -s)" = Linux ] && docker compose version >/dev/null 2>&1; then
            docker_login
            exit 0
        fi
        ;;
    *) fail 'Cách dùng: ./login.sh [--docker | --local]' ;;
esac

worker_dir="$HOME/Library/Application Support/shopee-affiliate-bot/worker"
sync_docker=no
if command -v docker >/dev/null && docker compose ps --services --status running 2>/dev/null | grep -qx bot; then
    sync_docker=yes
fi
if [ "$sync_docker" = yes ] || [ -f "$worker_dir/worker.json" ]; then
    export BOT_DATA_DIR="$PWD/data"
fi
./gradlew --console=plain installBrowser authCapture
if [ -f "$worker_dir/worker.json" ]; then
    install -m 600 "$BOT_DATA_DIR/session.enc" "$worker_dir/session.enc.new"
    mv -f "$worker_dir/session.enc.new" "$worker_dir/session.enc"
    echo 'Đã cập nhật phiên cho worker Chromium trên Mac.'
fi
if [ "$sync_docker" = yes ]; then
    docker compose exec -T bot sh -c 'umask 077; cat > /app/data/session.enc.new && mv /app/data/session.enc.new /app/data/session.enc' < data/session.enc
    echo 'Đã cập nhật phiên cho bot Docker.'
fi
