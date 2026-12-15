package vn.affiliate.persistence.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "deliveries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DeliveryEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String runId;
    private String kind;
    private String content;
    private int attempts;
    private long nextAttemptAt;
    private Long sentAt;
    private String lastError;
    private String channel;
    private String target;

    public DeliveryEntity(String runId, String kind, String content, String channel, String target) {
        this.runId = runId;
        this.kind = kind;
        this.content = content;
        this.channel = channel;
        this.target = target;
    }

    public void markSent(long now) {
        sentAt = now;
        lastError = null;
        attempts++;
    }

    public void defer(String error, long retryAt) {
        lastError = error;
        nextAttemptAt = retryAt;
        attempts++;
    }
}
