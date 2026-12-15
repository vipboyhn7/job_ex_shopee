package vn.affiliate.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import vn.affiliate.persistence.entity.NotificationChannelEntity;

public interface NotificationChannelRepository extends JpaRepository<NotificationChannelEntity, String> {
    @Modifying
    @Transactional
    @Query(value = """
        INSERT INTO notification_channels(channel,enabled,recipient,page_id,encrypted_token)
        VALUES (:channel,:enabled,:recipient,:pageId,:token)
        ON CONFLICT(channel) DO UPDATE SET enabled=excluded.enabled,recipient=excluded.recipient,page_id=excluded.page_id,
        encrypted_token=COALESCE(excluded.encrypted_token,notification_channels.encrypted_token)
        """, nativeQuery = true)
    void upsert(String channel, boolean enabled, String recipient, String pageId, byte[] token);
}
