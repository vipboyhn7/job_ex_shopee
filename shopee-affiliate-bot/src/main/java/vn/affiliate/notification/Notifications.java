package vn.affiliate.notification;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.affiliate.notification.NotificationSettings.Channel;
import vn.affiliate.notification.NotificationSettings.Destination;

@Service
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

    public void enqueue(String run, String kind, String content, boolean keepTelegramHistory) {
        for (var view : channels.views()) {
            var channel = Channel.valueOf(view.id());
            if (kind.equals("document") && !channel.files) continue;
            if (!view.enabled() && !(keepTelegramHistory && channel == Channel.telegram)) continue;
            outbox.enqueue(run, kind, content, channel, view.enabled() ? view.target() : "");
        }
    }

    public void deliver(boolean force) {
        boolean configured = false;
        boolean failed = false;
        for (var channel : Channel.values()) {
            while (true) {
                Destination destination;
                try { destination = channels.destination(channel); }
                catch (IllegalStateException e) {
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
        String error = "Không kết nối được " + channel.label + " hoặc không đọc được tệp.";
        try {
            var result = senders.get(channel).send(destination, delivery.getKind().equals("document"), delivery.getContent());
            if (result.sent()) {
                delivery.markSent(System.currentTimeMillis());
                return true;
            }
            if (result.errorCode() != null) error = channel.label + " trả lỗi " + result.errorCode();
            if (result.retryAfterSeconds() != null) retry = Math.max(retry, result.retryAfterSeconds());
        } catch (Exception ignored) {
            // HTTP exceptions can include the secret token in the request URI.
        }
        delivery.defer(error, System.currentTimeMillis() + 1000L * retry);
        return false;
    }
}
