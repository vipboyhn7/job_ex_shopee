package vn.affiliate;

import com.google.gson.JsonParser;
import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import vn.affiliate.NotificationSettings.Channel;
import vn.affiliate.NotificationSettings.Destination;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

@Service
class Notifications {
    private final Settings c;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RestClient client;
    private final NotificationSettings channels;

    @org.springframework.beans.factory.annotation.Autowired
    Notifications(Settings c, JdbcTemplate db, TransactionTemplate tx, NotificationSettings channels) {
        this(c,db,tx,channels,notificationClient());
    }

    Notifications(Settings c, JdbcTemplate db, TransactionTemplate tx, NotificationSettings channels, RestClient client) {
        this.c=c;
        this.db=db;
        this.tx=tx;
        this.client=client;
        this.channels=channels;
    }

    private static RestClient notificationClient() {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(45));
        return RestClient.builder().requestFactory(factory).build();
    }
    void enqueue(String run, String kind, String content, boolean keepTelegramHistory) {
        for (var view : channels.views()) {
            var channel = Channel.valueOf(view.id());
            if (kind.equals("document") && !channel.files) continue;
            if (!view.enabled() && !(keepTelegramHistory && channel==Channel.telegram)) continue;
            db.update("INSERT INTO deliveries(run_id,kind,content,channel,target) VALUES (?,?,?,?,?)",
                run,kind,content,channel.name(),view.enabled() ? view.target() : "");
        }
    }

    void deliver(boolean force) {
        boolean configured = false;
        boolean failed = false;
        for (var channel : Channel.values()) {
            while (true) {
                Destination destination;
                try { destination = channels.destination(channel); }
                catch (IllegalStateException e) {
                    failed=true;
                    break;
                }
                if (destination == null) break;
                configured=true;
                var sent = tx.execute(status -> next(force,destination));
                if (sent == null) break;
                if (!sent) {
                    failed=true;
                    break;
                }
            }
        }
        if (force && failed) throw new IllegalStateException("Có thông báo chưa gửi được. Kiểm tra cấu hình kênh và hàng đợi.");
        if (force && !configured) throw new IllegalStateException("Chưa bật kênh thông báo.");
    }
    private Boolean next(boolean force, Destination destination) {
        String target = destination.target();
        var rows = db.queryForList("""
            SELECT * FROM deliveries d WHERE sent_at IS NULL AND next_attempt_at<=? AND channel=? AND target IN ('',?)
            AND NOT EXISTS (SELECT 1 FROM deliveries p WHERE p.run_id=d.run_id AND p.id<d.id
              AND p.sent_at IS NULL AND p.channel=d.channel AND p.target IN ('',?))
            ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
            """,force ? Long.MAX_VALUE : System.currentTimeMillis(),destination.channel().name(),target,target);
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        var id = row.get("id");
        int retry = Math.min(900,30 << Math.min(5,(int)row.get("attempts")));
        var channel = destination.channel();
        String error = "Không kết nối được " + channel.label + " hoặc không đọc được tệp.";
        try {
            String content = (String) row.get("content");
            boolean document = row.get("kind").equals("document");
            var req = request(destination,document,content);
            var result = req.exchange((request,response) -> JsonParser.parseString(response.bodyTo(String.class)).getAsJsonObject());
            var ok = result.get(channel==Channel.messenger ? "message_id" : "ok");
            if (ok != null && !ok.isJsonNull() && (channel==Channel.messenger || ok.getAsBoolean())) {
                db.update("UPDATE deliveries SET sent_at=?,last_error=NULL,attempts=attempts+1 WHERE id=?",System.currentTimeMillis(),id);
                return true;
            }
            var code = ApiPages.path(result,channel==Channel.messenger ? "error.code" : "error_code");
            if (code != null && !code.isJsonNull()) error = channel.label + " trả lỗi " + code.getAsInt();
            var wait = ApiPages.path(result,"parameters.retry_after");
            if (wait != null) retry = Math.max(retry,wait.getAsInt());
        } catch (Exception ignored) {
            // HTTP exceptions can include the secret token in the request URI.
        }
        db.update("UPDATE deliveries SET last_error=?,attempts=attempts+1,next_attempt_at=? WHERE id=?",
            error,System.currentTimeMillis()+1000L*retry,id);
        return false;
    }

    private RestClient.RequestBodySpec request(Destination destination, boolean document, String content) throws java.io.IOException {
        var channel = destination.channel();
        if (channel == Channel.messenger) {
            return client.post().uri("https://graph.facebook.com/v27.0/"+destination.pageId()+"/messages")
                .headers(headers -> headers.setBearerAuth(destination.token()))
                .body(Map.of("recipient",Map.of("id",destination.recipient()),"messaging_type","UPDATE",
                    "message",Map.of("text",content)));
        }
        var endpoint = channel==Channel.telegram ? "https://api.telegram.org/bot" : "https://bot-api.zaloplatforms.com/bot";
        var method = document ? (channel==Channel.telegram ? "/sendDocument" : "/sendFile") : "/sendMessage";
        var request = client.post().uri(endpoint+destination.token()+method);
        if (!document) return request.body(Map.of("chat_id",destination.recipient(),"text",content));
        Path path = c.reports().resolve(content);
        if (!path.getFileName().toString().equals(content) || !content.matches(".*\\.(csv|xlsx)")
            || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)>50_000_000)
            throw new IllegalArgumentException("Tệp báo cáo không hợp lệ.");
        var parts = new LinkedMultiValueMap<String,Object>();
        parts.add("chat_id",destination.recipient());
        parts.add(channel==Channel.telegram ? "document" : "file",new FileSystemResource(path));
        return request.body(parts);
    }
}
