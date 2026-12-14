#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077
sync_docker=no
if command -v docker >/dev/null && docker compose ps --services --status running 2>/dev/null | grep -qx bot; then
    sync_docker=yes
    export BOT_DATA_DIR="$PWD/data"
fi
./gradlew --console=plain installBrowser authCapture
if [ "$sync_docker" = yes ]; then
    docker compose exec -T bot sh -c 'umask 077; cat > /app/data/session.enc.new && mv /app/data/session.enc.new /app/data/session.enc' < data/session.enc
    echo 'Đã cập nhật phiên cho bot Docker.'
fi
