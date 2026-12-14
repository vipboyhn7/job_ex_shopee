# Shopee Affiliate Bot

Bot Node.js 20+ và TypeScript lấy báo cáo chuyển đổi từ dashboard Shopee Affiliate bằng Chromium. SQLite lưu lịch, đơn hàng, các lần thay đổi của đơn và hàng đợi Telegram. Báo cáo xuất theo từng đơn dưới dạng CSV, Excel hoặc cả hai.

## Chạy trên máy local

```bash
cd shopee-affiliate-bot
npm ci
npx playwright install chromium
cp .env.example .env
chmod 600 .env
node -p "require('node:crypto').randomBytes(32).toString('hex')"
```

Điền khóa vừa tạo vào `SESSION_ENCRYPTION_KEY`. Tạo bot qua BotFather, điền `TELEGRAM_BOT_TOKEN` và `TELEGRAM_CHAT_ID` của nơi nhận. Với chat riêng, gửi `/start` cho bot trước. Với nhóm hoặc kênh, cấp quyền gửi tin nhắn và file cho bot.

```bash
npm run build
npm run auth:capture
npm run report:run
npm start
```

`auth:capture` mở Chromium có giao diện. Đăng nhập và hoàn tất xác minh ngay trên Shopee, rồi nhấn Enter trong terminal. Script mở trang Báo cáo chuyển đổi để kiểm tra và ghi `data/session.enc` bằng AES-256-GCM, IV ngẫu nhiên và tag xác thực. Phiên Playwright gồm cookie, local storage và IndexedDB. Chạy lại lệnh khi Shopee yêu cầu đăng nhập lại hoặc khi đổi khóa mã hóa.

`report:run` chạy ngay và thử gửi các mục đang đến hạn trong hàng đợi. File nằm ở `data/reports/`. Dùng `npm run report:deliver` để gửi lại các mục đang chờ, kể cả mục đang trong thời gian chờ thử lại. Nếu Telegram nhận rồi kết nối bị ngắt trước khi bot ghi nhận kết quả, một lần thử lại có thể gửi trùng mục đó.

## Đổi lịch đang chạy

```bash
npm run schedule -- list
npm run schedule -- set default '0 7,13,21 * * *' Asia/Ho_Chi_Minh 45
npm run schedule -- set cuoi-tuan '30 9 * * 6,0' Asia/Ho_Chi_Minh 20
npm run schedule -- pause cuoi-tuan
npm run schedule -- resume cuoi-tuan
```

`DEFAULT_CRON` tự tạo lịch `default` lúc SQLite chưa có lịch này. Mặc định là 08:00, 12:00 và 20:00 theo giờ Việt Nam. Các lệnh CLI ghi trực tiếp vào `data/affiliate-bot.db`. Tiến trình đọc lại cấu hình sau mỗi `SCHEDULE_POLL_SECONDS` giây. `set` bật lịch đã lưu và giữ timezone/jitter đã có nếu bạn bỏ qua hai đối số đó.

Mỗi lần đến lịch, bot chờ ngẫu nhiên từ 0 đến số giây jitter đã đặt. Các tiến trình dùng cùng một SQLite được bảo vệ bởi lease có gia hạn. Bot bỏ qua lượt đến hạn trong lúc đang lấy báo cáo hoặc khi tiến trình dừng. Bot giữ file và yêu cầu gửi để thử lại sau khi khởi động lại.

## Nguồn và nội dung báo cáo

Shopee có mục Báo cáo chuyển đổi và chức năng xuất dữ liệu trên dashboard. Hãy kiểm tra tên nút, cột và bộ lọc trên tài khoản khi chạy lần đầu. [Hướng dẫn Affiliate Dashboard của Shopee](https://help.shopee.vn/portal/10/article/122906-H%C6%B0%E1%BB%9Bng-d%E1%BA%ABn-thao-t%C3%A1c-tr%C3%AAn-trang-Affiliate-Dashboard)

| Thiết lập                     | Cách dùng                                                                                                                                                                                                                                                                                                                                          |
| ----------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `SHOPEE_REPORT_SOURCE=auto`   | Ưu tiên file CSV/XLSX Shopee tải từ dashboard. Nếu không lấy hoặc đọc được file, worker thử phản hồi API.                                                                                                                                                                                                                                          |
| `SHOPEE_REPORT_SOURCE=export` | Dùng nút Xuất dữ liệu. Điền `SHOPEE_EXPORT_SELECTOR`, `SHOPEE_EXPORT_CONFIRM_SELECTOR` và `SHOPEE_EXPORT_DOWNLOAD_SELECTOR` nếu tài khoản có menu định dạng hoặc bước chờ tải. Selector cuối cần trỏ đến kết quả của yêu cầu vừa tạo.                                                                                                              |
| `SHOPEE_REPORT_SOURCE=api`    | Playwright đọc XHR/fetch mà dashboard phát ra. Dùng Network trong DevTools để xác định `SHOPEE_API_PATH_REGEX` và các đường dẫn JSON trong `.env.example`. Với GraphQL, điền thêm `SHOPEE_API_OPERATION`.                                                                                                                                          |
| Phân trang API                | Worker dùng metadata phân trang hoặc nút Trang tiếp theo. Cấu hình `SHOPEE_NEXT_SELECTOR` nếu nút mặc định không khớp. Chỉ bật `SHOPEE_API_SINGLE_PAGE` sau khi xác nhận phản hồi luôn chứa toàn bộ dữ liệu áp dụng cho kỳ lọc. Worker báo lỗi nếu chưa xác nhận được trang cuối.                                                                  |
| Khoảng ngày                   | `SHOPEE_LOOKBACK_DAYS=0` dùng kỳ lọc Shopee đang hiển thị khi mở dashboard. Số dương lấy số ngày lịch gần nhất, gồm hôm nay, theo `BOT_TIMEZONE`. Điền selector của hai ô ngày có thể nhập và nút tìm kiếm. Ở chế độ export, dùng `SHOPEE_REPORT_BUSY_SELECTOR` nếu giao diện có trạng thái đang tải hoặc cấu hình regex để đợi phản hồi tìm kiếm. |
| Dữ liệu                       | `SHOPEE_FIELD_MAP` thêm alias cho `orderId`, `status`, `orderedAt`, `orderCommission` và `lineCommission`. Cấu hình `SHOPEE_API_AMOUNT_DIVISOR` nếu số tiền API được lưu theo đơn vị nhỏ hơn VND. Cấu hình `SHOPEE_EXPORT_NUMBER_LOCALE` nếu định dạng thập phân của file cần được chỉ rõ.                                                         |
| File Telegram                 | `REPORT_FORMAT=csv\|xlsx\|both`. Telegram Bot API hỗ trợ tài liệu đến 50 MB. [Telegram sendDocument](https://core.telegram.org/bots/api#senddocument)                                                                                                                                                                                              |

Một đơn được xem là mới vào lần đầu mã đơn xuất hiện trong SQLite. Vì vậy, lần chạy đầu tiên tính toàn bộ đơn trong kỳ là đơn mới. Bot dùng hoa hồng cấp đơn khi có. Khi nguồn chỉ có hoa hồng cấp sản phẩm, bot cộng các dòng sản phẩm của cùng đơn. Telegram hiển thị số tiền do nguồn báo cáo cho mọi trạng thái và chỉ ra số đơn thiếu số liệu hoa hồng. File XLSX lưu mã đơn dưới dạng văn bản để giữ đủ chữ số. Khi mở CSV trong Excel, nhập cột mã đơn dưới dạng văn bản.

## Docker Compose

Dùng `auth:capture` trên máy local trước. Trên máy chạy Docker, tạo `.env` với cùng khóa mã hóa và đặt file mã hóa tại `./data/session.enc` để nhập vào volume. Chạy các lệnh từ thư mục dự án.

```bash
docker compose build
docker compose run --rm -T bot sh -c 'umask 077; cat > /app/data/session.enc.new && mv /app/data/session.enc.new /app/data/session.enc' < data/session.enc
docker compose up -d
docker compose logs -f bot
```

```bash
docker compose exec bot node dist/index.js schedule list
docker compose exec bot node dist/index.js schedule set default '0 7,13,21 * * *' Asia/Ho_Chi_Minh 30
docker compose exec bot node dist/index.js run
```

Volume `affiliate-data` lưu SQLite, phiên mã hóa và báo cáo giữa các lần tạo lại container. Dùng `docker compose cp bot:/app/data/reports ./reports-export` để lấy báo cáo về host. Giữ `.env` và thư mục dữ liệu ở nơi chỉ người vận hành truy cập. Chromium chạy với người dùng `pwuser` và hồ sơ seccomp từ Playwright v1.66.0. Docker host cần hỗ trợ user namespaces để bật Chromium sandbox. [Playwright Docker](https://playwright.dev/docs/docker)
