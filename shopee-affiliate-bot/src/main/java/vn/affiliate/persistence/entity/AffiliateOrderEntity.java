package vn.affiliate.persistence.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "affiliate_orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AffiliateOrderEntity {
    @Id
    private String orderId;
    private String status;
    private String orderedAt;
    private BigDecimal commissionVnd;
    private long firstSeenAt;
    private long lastSeenAt;
}
