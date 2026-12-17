# Shopee Affiliate Bot

Ứng dụng Java 25, Spring Boot 4.2 và Gradle Wrapper. Trang quản trị dùng Thymeleaf, Bootstrap và Spring Security. PostgreSQL lưu lịch, đơn, lịch sử và hàng đợi Telegram. Playwright Java mở Chromium để lấy báo cáo chuyển đổi. Bản Node.js cũ nằm trong `legacy/`.

## Chạy bằng Docker Compose

### Ubuntu với Docker Compose

Sau khi cài Docker Engine và Docker Compose, chạy lệnh này từ thư mục `shopee-affiliate-bot`.

```sh
./login.sh
```

Script tạo `.env` bằng OpenSSL nếu còn thiếu và tải image đã build. Mở đường dẫn được in trong terminal, nhập mật khẩu tạm, đăng nhập Shopee và hoàn tất xác minh rồi nhấn Enter ở terminal. Script lưu phiên mã hóa vào volume `affiliate-data` và khởi động PostgreSQL cùng bot. Lượt lấy báo cáo trực tiếp trong Docker dùng Chromium có giao diện trên màn hình ảo.

Nếu cổng 6080 đang bận, dùng `BOT_LOGIN_PORT=6081 ./login.sh`. Trên Ubuntu Server, có thể mở cửa sổ đăng nhập qua `ssh -L 6080:127.0.0.1:6080 user@server` rồi chạy `./login.sh` trong phiên SSH đó.

Mở [trang quản trị](http://127.0.0.1:8080) và đăng nhập bằng tài khoản mặc định `admin` cùng `ADMIN_PASSWORD` trong `.env`. Chạy lại `./login.sh` khi Shopee yêu cầu xác minh lại. Giữ kín `.env`, tệp phiên và báo cáo.

### Dùng Chromium trên Mac với bot Docker

Trên Mac, `./login.sh` mặc định dùng JDK 25 và Chromium cục bộ. Nếu đã cài Google Chrome trên macOS, đặt `SHOPEE_MAC_BROWSER_CHANNEL=chrome` trong `.env` để dùng bản đó. Docker tiếp tục dùng Chromium đi kèm Playwright. Nếu muốn bot Docker trên cùng máy lấy báo cáo bằng Chromium của macOS, chạy `./install-mac-worker.sh` sau khi lưu phiên. Worker được khởi động tự động khi bạn đăng nhập macOS.

Script tạo `.env.mac-worker` riêng cho thông tin kết nối nội bộ. Áp dụng bằng `docker compose up -d --no-build bot` với image có hỗ trợ worker và `.env` đã được tạo bằng `./setup.sh`. Khi phiên Shopee cần xác minh lại, `./login.sh` cập nhật phiên cho worker. Khi đổi bộ lọc Shopee trong `.env`, chạy lại `./install-mac-worker.sh` để đồng bộ cấu hình sang Mac.

Để lấy báo cáo cho một kỳ riêng, chọn **Từ ngày** và **Đến ngày** rồi bấm **Chạy ngay**. Shopee cho chọn kỳ tối đa 90 ngày đến hết hôm qua. Lựa chọn chỉ áp dụng cho lượt chạy đó. Để trống hai ô để dùng kỳ mặc định. Các thiết lập nâng cao cho lịch tự động vẫn có thể khai báo riêng trong `.env`.

Mở **Kênh thông báo** trên trang quản trị để lưu token và ID người nhận, rồi bật từng kênh. Telegram và Zalo gửi tóm tắt cùng tệp báo cáo. Messenger gửi tóm tắt từ Facebook Page trong cửa sổ tương tác do Meta cho phép. Cấu hình Telegram từ `.env` được dùng cho đến khi lưu Telegram trên giao diện.

**Chạy ngay** hiện trạng thái xuất báo cáo trong lúc xử lý. Tùy chọn **Tự tải báo cáo khi xong** được bật sẵn và dùng được khi có kênh thông báo. Nếu xuất cả hai định dạng, trình duyệt tự tải CSV và cả hai có liên kết trong lịch sử. Lịch sử cũng hiển thị thông báo đã gửi, đang chờ hoặc sẽ thử lại. Nếu Shopee trả 0 đơn, giao diện vẫn cho tải báo cáo. CSV giữ tiêu đề gốc khi Shopee có cung cấp. Nếu API không trả đơn, CSV lấy tiêu đề trực tiếp từ bảng báo cáo trên Shopee. Khi bảng không hiển thị, bot dùng 7 tiêu đề dự phòng tương ứng giao diện Shopee hiện tại. Tin tóm tắt ghi kỳ báo cáo và số đơn. Zalo và Telegram gửi kèm tệp nếu đã bật.

PostgreSQL lưu token đã mã hóa bằng AES-GCM với khóa dẫn xuất từ `SESSION_ENCRYPTION_KEY` trên máy chạy bot. Giữ khóa khi phục hồi DB. Khi nhập token từ máy khác, truy cập qua HTTPS hoặc SSH tunnel. Khi nền tảng nhận tin nhưng phản hồi bị mất, lần gửi lại có thể tạo tin trùng.

Docker chỉ công bố web tại 127.0.0.1 và PostgreSQL tại 127.0.0.1:5438. Có thể dùng SSH tunnel để xem giao diện trên VPS. Volume `affiliate-postgres` lưu DB, `affiliate-data` lưu phiên và báo cáo. Tránh xóa volume khi nâng cấp. Nếu đăng nhập trên máy khác, dùng cùng khóa `SESSION_ENCRYPTION_KEY` ở hai máy và chuyển tệp phiên qua kênh bảo mật. Trên máy chạy Docker có thể nhập tệp bằng lệnh sau.

```sh
docker compose exec -T bot sh -c 'umask 077; cat > /app/data/session.enc.new && mv /app/data/session.enc.new /app/data/session.enc' < data/session.enc
```

## Xem log của bot

- Đăng nhập Shopee qua `./login.sh` hiển thị bước đang thực hiện và kết quả ngay trong terminal.
- Log bot Docker ghi nguồn báo cáo, kỳ báo cáo, số đơn, tệp đã tạo, kết quả gửi từng kênh và thời điểm thử lại. Dùng `runId` để đối chiếu cùng một lượt chạy.
- Mac worker ghi các bước lấy báo cáo vào `worker.log`. Khi dùng cùng phiên bản với bot Docker, log hai nơi có cùng `runId`.

```sh
docker compose logs -f --tail=100 bot
tail -n 100 -F "$HOME/Library/Application Support/shopee-affiliate-bot/worker/worker.log"
```

## Đặt giờ chạy

- Chọn **Sửa** bên cạnh lịch `default` để thay các mốc 08:00, 12:00 và 20:00 giờ Việt Nam. Chọn 07:30 và nhập `13,21` vào ô giờ bổ sung để chạy lúc 07:30, 13:30 và 21:30. Dùng **Thêm lịch** nếu cần phút khác.
- Chọn các ngày trong tuần hoặc đặt lặp mỗi 15 phút, 30 phút, mỗi giờ. Cron nâng cao chấp nhận 5 trường kiểu cũ hoặc 6 trường với giây ở đầu. Mỗi lịch có múi giờ riêng. Đặt độ trễ bằng 0 để bỏ khoảng chờ ngẫu nhiên.
- Trong **Kỳ báo cáo**, nhập số ngày gần nhất tính đến hết hôm qua, tối đa 90 ngày. Đặt `0` để dùng kỳ mặc định. Lịch mới mặc định theo múi giờ `Asia/Ho_Chi_Minh`.
- Khi lưu, ứng dụng cập nhật lịch ngay. Thao tác sửa giữ nguyên trạng thái tạm dừng. Tạm dừng hoặc xóa không hủy báo cáo đang chạy. Lịch sử tải 10 lượt mỗi đợt và giữ liên kết tải tệp của từng lượt.
- `DEFAULT_CRON` và `DEFAULT_JITTER_SECONDS` chỉ áp dụng lúc khởi tạo lần đầu. Bot đọc lại thay đổi ngoài giao diện sau mỗi `SCHEDULE_POLL_SECONDS` giây. Bot bỏ qua các mốc lúc ứng dụng dừng, thiếu tệp phiên hoặc đang lấy báo cáo. Thời gian hiển thị là mốc trước khi cộng độ trễ.
- PostgreSQL dùng khóa tư vấn để tránh chạy chồng. Mỗi lần lưu đơn, lịch sử và hàng đợi nằm trong một giao dịch. Một đơn là mới khi mã đơn chưa có trong DB. Nếu chưa có hoa hồng cấp đơn, bot cộng hoa hồng cấp sản phẩm khi đủ các dòng.

## Phát triển trên máy cá nhân

Cần JDK 25, Docker và cổng 8080 trống. Chỉ chạy một bản web trên cùng cổng. Nếu đang dùng bản Docker, dừng riêng service bot bằng `docker compose stop bot`.

```sh
./setup.sh
docker compose up -d --wait db
./gradlew installBrowser
./gradlew test -Pintegration bootJar
./gradlew bootRun
```

Lệnh `./gradlew test` chạy kiểm thử đơn vị. `-Pintegration` chạy cả Chromium với trang mô phỏng và PostgreSQL cục bộ trong schema tạm. Telegram được mô phỏng khi kiểm thử. Gradle tạo `build/libs/bot.jar`. Ứng dụng đọc `.env` từ thư mục làm việc. Biến môi trường có độ ưu tiên cao hơn.

```sh
./login.sh --local
java -jar build/libs/bot.jar run
java -jar build/libs/bot.jar deliver
```

Lệnh `run` lấy báo cáo ngay. Lệnh `deliver` thử gửi lại cả mục chưa đến hạn. Với Docker dùng `docker compose run --rm bot run` hoặc `docker compose run --rm bot deliver`.

## CI/CD với GitHub Actions

Workflow [CI/CD](../.github/workflows/ci-cd.yml) chạy kiểm thử đơn vị và tích hợp với PostgreSQL 17 và Chromium khi mở hoặc cập nhật pull request vào `main`. Khi push trực tiếp hoặc merge pull request vào `main`, workflow chạy lại kiểm thử. Nếu tất cả đều đạt, workflow build image từ `Dockerfile` và đẩy hai tag `latest` và `sha-<mã commit đầy đủ>` lên Docker Hub.

Tạo repository `shopee-affiliate-bot` trên Docker Hub. Trong repository GitHub, vào **Settings → Secrets and variables → Actions** và thêm các giá trị sau.

| Mục | Tên | Giá trị |
| --- | --- | --- |
| Variables | `DOCKERHUB_USERNAME` | Tên tài khoản Docker Hub sở hữu repository image |
| Secrets | `DOCKERHUB_TOKEN` | [Token Docker Hub](https://docs.docker.com/security/access-tokens/) có quyền ghi image |

Compose dùng image `error502nht/shopee-affiliate-bot:latest` trên Docker Hub. Workflow phát hành cho cả `linux/amd64` và `linux/arm64`.

Trên máy đang chạy bot, dùng `sh deploy.sh` để kiểm tra bản mới. Script cập nhật service `bot` khi cả bot lẫn PostgreSQL đang chạy. Compose tạo lại container bot khi image hoặc cấu hình thay đổi và dùng `.env` cùng các volume hiện có.

Trên máy Mac đã bật tác vụ `vn.affiliate.bot.deploy`, `launchd` gọi script qua Docker Desktop mỗi 5 phút khi người dùng đăng nhập. Tác vụ gắn thư mục dự án ở chế độ chỉ đọc và dùng socket Docker Desktop để cập nhật container. Xem trạng thái bằng `launchctl print gui/$(id -u)/vn.affiliate.bot.deploy`.

## Nhập dữ liệu Node.js cũ

Nếu có dữ liệu thật, dừng bot cũ, sao lưu SQLite cùng thư mục báo cáo và giữ khóa mã hóa cũ. Chạy nhập **trước khi khởi động web lần đầu trên một DB PostgreSQL trống**. Chương trình từ chối ghi đè dữ liệu. Các cột và bảng phải theo bản Node.js trong `legacy/`.

```sh
docker compose up -d --wait db
./gradlew bootJar
# Dữ liệu cũ nằm tại data/affiliate-bot.db, data/session.enc và data/reports/
java -jar build/libs/bot.jar import-sqlite
```

Nếu tệp SQLite nằm trong volume Docker cũ, dùng `docker compose run --rm bot import-sqlite` với cùng tên dự án Compose và volume `affiliate-data`. Không nhập lần hai. Lệnh đọc SQLite ở chế độ chỉ đọc và chuyển lịch, đơn, lịch sử, lượt chạy và các mục Telegram. Tệp báo cáo và phiên vẫn nằm ở thư mục dữ liệu, cần chuyển kèm nếu đổi máy hoặc đổi volume.

## Nguồn báo cáo

Đối chiếu cấu hình trong `.env.example` với tài khoản khi chạy lần đầu. Shopee có thể thay đổi tên nút, bộ lọc hoặc cấu trúc phản hồi.

| Biến | Cách dùng |
| --- | --- |
| `SHOPEE_REPORT_SOURCE` | `auto` ưu tiên tải CSV/XLSX, sau đó thử API của dashboard. `export` hoặc `api` chỉ dùng nguồn chỉ định. |
| `SHOPEE_LOOKBACK_DAYS` | 0 dùng kỳ mặc định. Số dương tính cả hôm nay theo `BOT_TIMEZONE`. Cần cấu hình `SHOPEE_FROM_SELECTOR`, `SHOPEE_TO_SELECTOR`, `SHOPEE_SEARCH_SELECTOR`. |
| `SHOPEE_EXPORT_SELECTOR` | Nút xuất. Có thể thêm `SHOPEE_EXPORT_CONFIRM_SELECTOR`, `SHOPEE_EXPORT_DOWNLOAD_SELECTOR`, `SHOPEE_REPORT_BUSY_SELECTOR` tùy giao diện. |
| `SHOPEE_API_PATH_REGEX` | Lọc XHR/fetch trên miền Affiliate. Thêm `SHOPEE_API_OPERATION` nếu dùng GraphQL. |
| `SHOPEE_API_ROWS_PATH` | Đường dẫn JSON đến danh sách. Cấu hình `SHOPEE_API_HAS_MORE_PATH`, `SHOPEE_API_TOTAL_PAGES_PATH`, `SHOPEE_NEXT_SELECTOR` khi cần. Chỉ đặt `SHOPEE_API_SINGLE_PAGE=true` khi đã xác nhận phản hồi chứa toàn bộ kỳ. |
| `SHOPEE_FIELD_MAP` | JSON bổ sung tên cột cho `orderId`, `status`, `orderedAt`, `orderCommission`, `lineCommission`. |
| `SHOPEE_EXPORT_NUMBER_LOCALE` | `auto`, `vi-VN` hoặc `en-US`. Với API, chỉnh `SHOPEE_API_AMOUNT_DIVISOR` theo đơn vị nguồn. |
| `REPORT_FORMAT` | `csv`, `xlsx` hoặc `both`. CSV giữ tên và thứ tự cột cùng các dòng trong báo cáo Shopee. Khi dùng API, CSV dùng tên trường của API và giữ dữ liệu lồng nhau dưới dạng JSON trong ô. Tệp nằm ở `data/reports/`. Khi nhập CSV vào Excel, đặt mã đơn là văn bản để giữ đủ chữ số. |
