package vn.affiliate.shopee;

import vn.affiliate.config.Settings;
import vn.affiliate.report.Report;
import vn.affiliate.report.ReportLoginRequired;
import vn.affiliate.report.ReportPeriod;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

@Slf4j
public final class ReportWorker {
    private static final String PATH = "/report";
    private static final String RUN_HEADER = "X-Report-Run-Id";
    private static final Pattern RUN_ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final String CONFIG_FILE = "worker.json";
    private static final String TOKEN = "BOT_REPORT_WORKER_TOKEN";
    private static final Gson JSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    static boolean configured(Settings config) {
        return !config.get("BOT_REPORT_WORKER_URL").isEmpty();
    }

    public static Report fetch(Settings config, ReportPeriod period) throws InterruptedException {
        var address = URI.create(config.required("BOT_REPORT_WORKER_URL"));
        if (!"http".equals(address.getScheme()) || address.getHost() == null
                || !Set.of("127.0.0.1", "host.docker.internal").contains(address.getHost())
                || address.getUserInfo() != null || address.getPort() < 1)
            throw new IllegalArgumentException("Kiểm tra BOT_REPORT_WORKER_URL.");
        var body = period==null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(
            JSON.toJson(Map.of("from",period.from().toString(),"to",period.to().toString())));
        var request = HttpRequest.newBuilder(address.resolve(PATH))
            .header("Authorization", "Bearer " + token(config))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(timeout(config)))
            .POST(body);
        String runId = MDC.get("runId");
        if (runId != null && RUN_ID.matcher(runId).matches()) request.header(RUN_HEADER, runId);
        HttpResponse<String> response;
        try {
            response = HTTP.send(request.build(),HttpResponse.BodyHandlers.ofString(UTF_8));
        } catch (HttpTimeoutException e) {
            throw new IllegalStateException("Mac quá thời gian lấy báo cáo.");
        } catch (IOException e) {
            throw new IllegalStateException("Không kết nối được worker trên Mac. Kiểm tra phiên đăng nhập macOS và worker.");
        }
        if (response.statusCode() != 200)
            log.warn("Mac worker từ chối hoặc lỗi khi lấy báo cáo runId={} http={}", runId, response.statusCode());
        switch (response.statusCode()) {
            case 400 -> throw new IllegalArgumentException("Worker Mac từ chối kỳ báo cáo. Kiểm tra ngày đã chọn.");
            case 401 -> throw new IllegalStateException("Worker trên Mac từ chối khóa kết nối.");
            case 409 -> throw new ReportLoginRequired();
            case 503 -> throw new IllegalStateException("Worker trên Mac đang lấy báo cáo khác.");
            case 504 -> throw new IllegalStateException("Mac quá thời gian lấy báo cáo.");
            case 200 -> { }
            default -> throw new IllegalStateException("Worker trên Mac không đọc được báo cáo. Xem log của worker.");
        }
        var report = JSON.fromJson(response.body(),Report.class);
        if (report == null || report.source() == null || report.range() == null || report.orders() == null)
            throw new IllegalStateException("Worker trên Mac trả báo cáo không hợp lệ.");
        if (period != null && !period.label().equals(report.range()))
            throw new IllegalStateException("Worker Mac chưa trả đúng kỳ đã chọn. Kiểm tra phiên bản worker.");
        return report;
    }

    public static void writeConfig(Settings config, Path directory) throws IOException {
        var values = new HashMap<String,Object>();
        config.values().forEach((key,value) -> {
            if (key.startsWith("SHOPEE_") || Set.of("BOT_TIMEZONE", "BOT_RUN_TIMEOUT_SECONDS",
                    "SESSION_ENCRYPTION_KEY").contains(key)) values.put(key,value);
        });
        values.put(TOKEN,token(config));
        values.put("BOT_DATA_DIR",directory.toAbsolutePath().toString());
        values.put("BOT_REPORT_WORKER_PORT",config.get("BOT_REPORT_WORKER_PORT","17832"));
        var staged = Files.createTempFile(directory,"worker-",".json");
        try {
            Files.writeString(staged,JSON.toJson(values));
            Files.move(staged,directory.resolve(CONFIG_FILE),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    public static void serve() throws IOException {
        var type = new TypeToken<Map<String,Object>>() {}.getType();
        var config = new Settings(JSON.fromJson(Files.readString(Path.of(CONFIG_FILE)),type));
        var shopee = new Shopee(config);
        start(config.number("BOT_REPORT_WORKER_PORT",17832,1024,65535),token(config),timeout(config),config.zone(),
            period -> shopee.fetch(false,period));
        log.info("Worker Chromium trên Mac đã sẵn sàng.");
    }

    @FunctionalInterface
    public interface Collector {
        Report fetch(ReportPeriod period) throws Exception;
    }

    private record Dates(String from, String to) {}

    public static HttpServer start(int port, String token, int timeout, ZoneId zone, Collector collector) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",port),0);
        var available = new Semaphore(1);
        var authorization = ("Bearer " + token).getBytes(UTF_8);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext(PATH,exchange -> {
            try (exchange) {
                if (!PATH.equals(exchange.getRequestURI().getPath()) || !"POST".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(404,-1);
                    return;
                }
                var header = exchange.getRequestHeaders().getFirst("Authorization");
                if (header == null || !MessageDigest.isEqual(authorization,header.getBytes(UTF_8))) {
                    exchange.sendResponseHeaders(401,-1);
                    return;
                }
                ReportPeriod period;
                try {
                    var body = exchange.getRequestBody().readNBytes(1025);
                    if (body.length > 1024) throw new IllegalArgumentException("Kỳ báo cáo không hợp lệ.");
                    var dates = body.length==0 ? null : JSON.fromJson(new String(body,UTF_8),Dates.class);
                    period = dates==null ? null : ReportPeriod.parse(java.util.Objects.toString(dates.from(),""),
                        java.util.Objects.toString(dates.to(),""),LocalDate.now(zone).minusDays(1));
                } catch (IllegalArgumentException | com.google.gson.JsonParseException e) {
                    exchange.sendResponseHeaders(400,-1);
                    return;
                }
                if (!available.tryAcquire()) {
                    exchange.sendResponseHeaders(503,-1);
                    return;
                }
                String requestedId = exchange.getRequestHeaders().getFirst(RUN_HEADER);
                String runId = requestedId != null && RUN_ID.matcher(requestedId).matches() ? requestedId : null;
                log.info("Mac worker nhận yêu cầu báo cáo runId={} kỳ={}", runId,
                    period == null ? "mặc định" : period.label());
                collect(exchange,timeout,() -> collector.fetch(period),available,runId);
            }
        });
        server.start();
        return server;
    }

    private static void collect(HttpExchange exchange, int timeout, Callable<Report> collector,
                                Semaphore available, String runId) throws IOException {
        var task = new FutureTask<>(() -> {
            try (var ignored = MDC.putCloseable("runId", runId)) {
                return collector.call();
            }
        });
        Thread.startVirtualThread(() -> {
            try { task.run(); }
            finally { available.release(); }
        });
        byte[] result;
        try {
            var report = task.get(timeout,TimeUnit.SECONDS);
            result = JSON.toJson(report).getBytes(UTF_8);
            log.info("Mac worker đã lấy báo cáo runId={} nguồn={} sốĐơn={}",
                runId, report.source(), report.orders().size());
        } catch (TimeoutException e) {
            log.warn("Mac worker lấy báo cáo quá thời gian runId={} timeoutGiây={}", runId, timeout);
            exchange.sendResponseHeaders(504,-1);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException e) {
            var cause = e.getCause();
            log.warn("Mac worker lấy báo cáo thất bại runId={} lỗi={}", runId, cause.getClass().getSimpleName());
            exchange.sendResponseHeaders(cause instanceof ReportLoginRequired ? 409 : 502,-1);
            return;
        } finally {
            task.cancel(true);
        }
        exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        exchange.sendResponseHeaders(200,result.length);
        exchange.getResponseBody().write(result);
    }

    private static String token(Settings config) {
        var value = config.required(TOKEN);
        if (!value.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Kiểm tra khóa kết nối worker trên Mac.");
        return value;
    }

    private static int timeout(Settings config) {
        return config.number("BOT_RUN_TIMEOUT_SECONDS",600,10,7200);
    }
}
