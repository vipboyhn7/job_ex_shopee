#!/bin/sh
set -eu
cd "$(dirname "$0")"
umask 077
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
