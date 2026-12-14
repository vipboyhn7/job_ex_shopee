#!/bin/sh
set -eu

cd "$(dirname "$0")"

db_container=$(docker compose ps --status running --quiet db)
bot_container=$(docker compose ps --status running --quiet bot)
if [ -z "$db_container" ] || [ -z "$bot_container" ]; then
  exit 0
fi

image=$(docker compose config --no-env-resolution --format json bot | jq -er '.services.bot.image')
running_image=$(docker inspect --format '{{.Image}}' "$bot_container")
docker compose pull --quiet --policy always bot
pulled_image=$(docker image inspect --format '{{.Id}}' "$image")
if [ "$running_image" = "$pulled_image" ]; then
  exit 0
fi

docker compose up -d --no-deps --no-build --pull never --wait --wait-timeout 90 bot
printf 'Updated bot to %s (%s)\n' "$image" "$pulled_image"
