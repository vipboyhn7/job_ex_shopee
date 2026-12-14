package vn.affiliate;

import com.google.gson.JsonParser;
import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

@Service
class Telegram {
    private final Settings c;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RestClient client;

    @org.springframework.beans.factory.annotation.Autowired
    Telegram(Settings c, JdbcTemplate db, TransactionTemplate tx) {
        this(c,db,tx,telegramClient());
    }

    Telegram(Settings c, JdbcTemplate db, TransactionTemplate tx, RestClient client) {
        this.c=c;
        this.db=db;
        this.tx=tx;
        this.client=client;
    }

    private static RestClient telegramClient() {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(45));
        return RestClient.builder().requestFactory(factory).build();
    }
    boolean configured() {
        return c.get("TELEGRAM_BOT_TOKEN").matches("\\d+:[a-zA-Z0-9_-]+")
            && c.get("TELEGRAM_CHAT_ID").matches("-?\\d+|@[a-zA-Z0-9_]+");
    }
    void deliver(boolean force) {
        if (!configured()) {
            if (force) throw new IllegalStateException("Thiếu cấu hình Telegram.");
            return;
        }
        while (true) {
            var sent = tx.execute(status -> next(force));
            if (sent == null) return;
            if (!sent) {
                if (force) throw new IllegalStateException("Không gửi được Telegram. Mục đang chờ thử lại.");
                return;
            }
        }
    }
    private Boolean next(boolean force) {
        var rows = db.queryForList("""
            SELECT * FROM deliveries d WHERE sent_at IS NULL AND next_attempt_at<=?
            AND NOT EXISTS (SELECT 1 FROM deliveries p WHERE p.run_id=d.run_id AND p.id<d.id AND p.sent_at IS NULL)
            ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
            """,force ? Long.MAX_VALUE : System.currentTimeMillis());
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        var id = row.get("id");
        int retry = Math.min(900,30 << Math.min(5,(int)row.get("attempts")));
        String error = "Không kết nối được Telegram hoặc không đọc được tệp.";
        try {
            String content = (String) row.get("content");
            boolean document = row.get("kind").equals("document");
            var req = client.post().uri("https://api.telegram.org/bot"+c.required("TELEGRAM_BOT_TOKEN")+
                (document ? "/sendDocument" : "/sendMessage"));
            if (document) {
                Path path = c.reports().resolve(content);
                if (!path.getFileName().toString().equals(content) || !content.matches(".*\\.(csv|xlsx)")
                    || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)>50_000_000)
                    throw new IllegalArgumentException("Tệp báo cáo không hợp lệ.");
                var parts = new LinkedMultiValueMap<String,Object>();
                parts.add("chat_id",c.required("TELEGRAM_CHAT_ID"));
                parts.add("document",new FileSystemResource(path));
                req.body(parts);
            } else req.body(Map.of("chat_id",c.required("TELEGRAM_CHAT_ID"),"text",content));
            var result = req.exchange((request,response) -> JsonParser.parseString(response.bodyTo(String.class)).getAsJsonObject());
            if (result.get("ok").getAsBoolean()) {
                db.update("UPDATE deliveries SET sent_at=?,last_error=NULL,attempts=attempts+1 WHERE id=?",System.currentTimeMillis(),id);
                return true;
            }
            error = "Telegram trả lỗi "+result.get("error_code").getAsInt();
            var wait = ApiPages.path(result,"parameters.retry_after");
            if (wait != null) retry = Math.max(retry,wait.getAsInt());
        } catch (Exception ignored) {
            // HTTP exceptions can include the secret token in the request URI.
        }
        db.update("UPDATE deliveries SET last_error=?,attempts=attempts+1,next_attempt_at=? WHERE id=?",
            error,System.currentTimeMillis()+1000L*retry,id);
        return false;
    }
}
