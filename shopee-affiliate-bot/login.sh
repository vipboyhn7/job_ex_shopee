#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077

fail() {
    echo "$1" >&2
    exit 1
}

docker_login() {
    docker compose version >/dev/null 2>&1 || fail 'Cần Docker Engine và plugin Docker Compose v2. Kiểm tra bằng docker compose version, rồi chạy lại ./login.sh.'
    port=${BOT_LOGIN_PORT:-6080}
    case "$port" in
        *[!0-9]*|'') fail 'BOT_LOGIN_PORT phải là số cổng từ 1 đến 65535.' ;;
    esac
    [ "$port" -ge 1 ] 2>/dev/null && [ "$port" -le 65535 ] || fail 'BOT_LOGIN_PORT phải là số cổng từ 1 đến 65535.'
    [ -e .env ] || ./setup.sh
    docker compose run --rm --no-deps --pull always \
        -p "127.0.0.1:$port:6080" -e "BOT_LOGIN_PORT=$port" \
        --entrypoint sh bot -c '
            if [ ! -x /usr/local/bin/bot-docker-auth ]; then
                echo "Image cũ. Chạy docker compose pull bot, rồi thử lại ./login.sh." >&2
                exit 1
            fi
            exec xvfb-run -a -s "-screen 0 1366x900x24 -nolisten tcp" \
                /usr/local/bin/bot-docker-auth java -jar runtime/bot.jar auth
        '
    docker compose up -d --no-build --pull missing --wait --wait-timeout 90 bot
    printf 'Trang quản trị: http://%s\n' "$(docker compose port bot 8080)"
}

case "${1:-}" in
    --docker)
        docker_login
        exit 0
        ;;
    --local) ;;
    '')
        if [ "$(uname -s)" = Linux ]; then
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
