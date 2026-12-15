#!/bin/sh
set -eu
umask 077
cd "$(dirname "$0")"

if [ "$(uname -s)" != Darwin ]; then
  printf '%s\n' 'Worker này dành cho macOS. Trên Ubuntu, chạy ./login.sh để đăng nhập và khởi động bot Docker.' >&2
  exit 1
fi

java_home=$(/usr/libexec/java_home -v 25)
if [ ! -s data/session.enc ]; then
  printf '%s\n' 'Chạy ./login.sh để lưu phiên Shopee trên Mac trước.' >&2
  exit 1
fi
./gradlew --console=plain installBrowser bootJar

directory="$HOME/Library/Application Support/shopee-affiliate-bot/worker"
label=vn.affiliate.bot.worker
domain="gui/$(id -u)"
agents="$HOME/Library/LaunchAgents"
plist="$agents/$label.plist"
mkdir -p "$directory" "$agents"

if [ -f .env.mac-worker ]; then
  BOT_REPORT_WORKER_TOKEN=$(sed -n 's/^BOT_REPORT_WORKER_TOKEN=//p' .env.mac-worker)
else
  BOT_REPORT_WORKER_TOKEN=$(openssl rand -hex 32)
fi
export BOT_REPORT_WORKER_TOKEN
BOT_REPORT_WORKER_PORT=17832
export BOT_REPORT_WORKER_PORT

"$java_home/bin/java" -jar build/libs/bot.jar mac-worker-config "$directory"
install -m 600 build/libs/bot.jar "$directory/bot.jar.new"
install -m 600 data/session.enc "$directory/session.enc.new"
mv -f "$directory/bot.jar.new" "$directory/bot.jar"
mv -f "$directory/session.enc.new" "$directory/session.enc"

staged=$(mktemp "$agents/$label.XXXXXX")
trap 'rm -f "$staged"' EXIT
plutil -create xml1 "$staged"
plutil -insert Label -string "$label" "$staged"
plutil -insert ProgramArguments -array "$staged"
plutil -insert ProgramArguments.0 -string "$java_home/bin/java" "$staged"
plutil -insert ProgramArguments.1 -string '-jar' "$staged"
plutil -insert ProgramArguments.2 -string "$directory/bot.jar" "$staged"
plutil -insert ProgramArguments.3 -string mac-worker "$staged"
plutil -insert WorkingDirectory -string "$directory" "$staged"
plutil -insert EnvironmentVariables -dictionary "$staged"
plutil -insert EnvironmentVariables.PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD -string 1 "$staged"
plutil -insert KeepAlive -bool YES "$staged"
plutil -insert StandardOutPath -string "$directory/worker.log" "$staged"
plutil -insert StandardErrorPath -string "$directory/worker-error.log" "$staged"
plutil -lint "$staged"
if launchctl print "$domain/$label" >/dev/null 2>&1; then
  launchctl bootout "$domain/$label"
fi
mv -f "$staged" "$plist"
launchctl bootstrap "$domain" "$plist"

if [ ! -f .env.mac-worker ]; then
  (
    set -C
    printf 'BOT_REPORT_WORKER_URL=http://host.docker.internal:%s\nBOT_REPORT_WORKER_TOKEN=%s\n' \
      "$BOT_REPORT_WORKER_PORT" "$BOT_REPORT_WORKER_TOKEN" > .env.mac-worker
  )
fi
printf '%s\n' 'Đã cài worker Chromium trên Mac.'
