package vn.affiliate.persistence.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "notification_channels")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotificationChannelEntity {
    @Id
    private String channel;
    private boolean enabled;
    private String recipient;
    private String pageId;
    private byte[] encryptedToken;
}
