package vn.affiliate.persistence.repository;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import vn.affiliate.persistence.entity.DeliveryEntity;

public interface DeliveryRepository extends JpaRepository<DeliveryEntity, Long> {
    @Query(value = """
        SELECT d.* FROM deliveries d WHERE sent_at IS NULL AND next_attempt_at<=:deadline
          AND channel=:channel AND target IN ('',:target)
          AND NOT EXISTS (SELECT 1 FROM deliveries p WHERE p.run_id=d.run_id AND p.id<d.id
            AND p.sent_at IS NULL AND p.channel=d.channel AND p.target IN ('',:target))
        ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    Optional<DeliveryEntity> lockNext(String channel, String target, long deadline);

    @Query(value = "SELECT count(*) FROM deliveries WHERE sent_at IS NULL AND (target<>'' OR attempts>0)", nativeQuery = true)
    long countPendingNotifications();
}
