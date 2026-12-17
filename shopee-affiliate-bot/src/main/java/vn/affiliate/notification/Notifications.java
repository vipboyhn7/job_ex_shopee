package vn.affiliate.notification;

import java.time.Instant;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.affiliate.notification.NotificationSettings.Channel;
import vn.affiliate.notification.NotificationSettings.Destination;

@Service
@Slf4j
public class Notifications {
    private final NotificationOutbox outbox;
    private final TransactionTemplate tx;
    private final NotificationSettings channels;
    private final Map<Channel, NotificationSender> senders;

    Notifications(NotificationOutbox outbox, TransactionTemplate tx, NotificationSettings channels,
                  List<NotificationSender> senders) {
        this.outbox = outbox;
        this.tx = tx;
        this.channels = channels;
        this.senders = senders.stream().collect(Collectors.toUnmodifiableMap(NotificationSender::channel, Function.identity()));
    }

    public void enqueue(String run, String kind, String content) {
        int queued = 0;
        for (var view : channels.views()) {
            var channel = Channel.valueOf(view.id());
            if (kind.equals("document") && !channel.files) continue;
            if (!view.enabled()) continue;
            outbox.enqueue(run, kind, content, channel, view.target());
            queued++;
            log.info("Đã xếp hàng thông báo runId={} kênh={} loại={}", run, channel.label, kind);
        }
        if (queued == 0 && kind.equals("text"))
            log.info("Chưa bật kênh thông báo runId={}. Báo cáo có thể tải từ trang quản trị nếu đã được tạo.", run);
    }

    public void deliver(boolean force) {
        boolean configured = false;
        boolean failed = false;
        for (var channel : Channel.values()) {
            while (true) {
                Destination destination;
                try { destination = channels.destination(channel); }
                catch (IllegalStateException e) {
                    if (force) log.warn("Không đọc được cấu hình kênh thông báo kênh={} lỗi={}",
                        channel.label, e.getClass().getSimpleName());
                    else log.debug("Không đọc được cấu hình kênh thông báo kênh={} lỗi={}",
                        channel.label, e.getClass().getSimpleName());
                    failed = true;
                    break;
                }
                if (destination == null) break;
                configured = true;
                var sent = tx.execute(status -> next(force, destination));
                if (sent == null) break;
                if (!sent) {
                    failed = true;
                    break;
                }
            }
        }
        if (force && failed) throw new IllegalStateException("Có thông báo chưa gửi được. Kiểm tra cấu hình kênh và hàng đợi.");
        if (force && !configured) throw new IllegalStateException("Chưa bật kênh thông báo.");
    }

    private Boolean next(boolean force, Destination destination) {
        var delivery = outbox.lockNext(destination, force ? Long.MAX_VALUE : System.currentTimeMillis());
        if (delivery == null) return null;
        int retry = Math.min(900, 30 << Math.min(5, delivery.getAttempts()));
        var channel = destination.channel();
        int attempt = delivery.getAttempts() + 1;
        log.info("Đang gửi thông báo runId={} deliveryId={} kênh={} loại={} lầnThử={}",
            delivery.getRunId(), delivery.getId(), channel.label, delivery.getKind(), attempt);
        String error = "Không kết nối được " + channel.label + " hoặc không đọc được tệp.";
        String failure = "không có mã lỗi";
        try {
            var result = senders.get(channel).send(destination, delivery.getKind().equals("document"), delivery.getContent());
            if (result.sent()) {
                delivery.markSent(System.currentTimeMillis());
                log.info("Kênh đã nhận thông báo runId={} deliveryId={} kênh={} loại={} lầnThử={}",
                    delivery.getRunId(), delivery.getId(), channel.label, delivery.getKind(), attempt);
                return true;
            }
            if (result.errorCode() != null) {
                failure = "mã " + result.errorCode();
                error = channel.label + " trả lỗi " + result.errorCode();
            }
            if (result.retryAfterSeconds() != null) retry = Math.max(retry, result.retryAfterSeconds());
        } catch (Exception e) {
            // HTTP exception messages can include the secret token in the request URI.
            failure = e.getClass().getSimpleName();
        }
        long retryAt = System.currentTimeMillis() + 1000L * retry;
        delivery.defer(error, retryAt);
        log.warn("Gửi thông báo thất bại runId={} deliveryId={} kênh={} loại={} lầnThử={} lỗi={} gửiLạiLúc={}",
            delivery.getRunId(), delivery.getId(), channel.label, delivery.getKind(), attempt, failure,
            Instant.ofEpochMilli(retryAt));
        return false;
    }
}
