package vn.affiliate.notification;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.affiliate.notification.NotificationSettings.Channel;
import vn.affiliate.notification.NotificationSettings.Destination;
import vn.affiliate.persistence.entity.DeliveryEntity;
import vn.affiliate.persistence.repository.DeliveryRepository;

@Repository
@RequiredArgsConstructor
public class NotificationOutbox {
    private final DeliveryRepository repository;

    public void enqueue(String run, String kind, String content, Channel channel, String target) {
        repository.save(new DeliveryEntity(run, kind, content, channel.name(), target));
    }

    DeliveryEntity lockNext(Destination destination, long deadline) {
        return repository.lockNext(destination.channel().name(), destination.target(), deadline).orElse(null);
    }

    public long pendingCount() {
        return repository.countPendingNotifications();
    }
}
