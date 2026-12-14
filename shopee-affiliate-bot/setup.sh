#!/bin/sh
set -eu
umask 077
if [ -e .env ]; then
  echo "Giữ nguyên .env hiện có. Đối chiếu các biến còn thiếu với .env.example."
  exit 0
fi
set -C
while IFS= read -r line; do
  case "$line" in
    SESSION_ENCRYPTION_KEY=) echo "SESSION_ENCRYPTION_KEY=$(openssl rand -hex 32)" ;;
    ADMIN_PASSWORD=) echo "ADMIN_PASSWORD=$(openssl rand -hex 12)" ;;
    POSTGRES_PASSWORD=) echo "POSTGRES_PASSWORD=$(openssl rand -hex 24)" ;;
    *) echo "$line" ;;
  esac
done < .env.example > .env
echo "Đã tạo .env, xem ADMIN_PASSWORD để đăng nhập."
