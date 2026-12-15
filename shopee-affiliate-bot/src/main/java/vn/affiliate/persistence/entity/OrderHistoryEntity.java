package vn.affiliate.persistence.entity;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "order_history")
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderHistoryEntity {
    @EmbeddedId
    private OrderHistoryId id;
    private long observedAt;
    private String status;
    private String orderedAt;
    private BigDecimal commissionVnd;
}
