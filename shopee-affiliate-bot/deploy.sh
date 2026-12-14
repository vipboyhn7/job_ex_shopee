#!/bin/sh
set -eu

cd "$(dirname "$0")"

db_container=$(docker compose ps --status running --quiet db)
bot_container=$(docker compose ps --status running --quiet bot)
if [ -z "$db_container" ] || [ -z "$bot_container" ]; then
  exit 0
fi

docker compose --progress quiet up -d --no-deps --no-build --pull always --wait --wait-timeout 90 bot
