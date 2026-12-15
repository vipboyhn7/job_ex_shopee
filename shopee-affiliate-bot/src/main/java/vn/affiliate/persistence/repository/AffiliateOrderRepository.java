package vn.affiliate.persistence.repository;

import java.math.BigDecimal;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import vn.affiliate.persistence.entity.AffiliateOrderEntity;
import vn.affiliate.report.Order;

public interface AffiliateOrderRepository extends JpaRepository<AffiliateOrderEntity, String> {
    @Query("""
        SELECT new vn.affiliate.report.Order(o.orderId, o.status, o.orderedAt, o.commissionVnd)
        FROM AffiliateOrderEntity o WHERE o.orderId=:id
        """)
    Optional<Order> snapshot(String id);

    @Modifying
    @Query(value = """
        INSERT INTO affiliate_orders(order_id,status,ordered_at,commission_vnd,first_seen_at,last_seen_at)
        VALUES (:id,:status,:orderedAt,:commission,:observedAt,:observedAt)
        ON CONFLICT(order_id) DO UPDATE SET status=excluded.status, ordered_at=excluded.ordered_at,
          commission_vnd=excluded.commission_vnd, last_seen_at=excluded.last_seen_at
        """, nativeQuery = true)
    void observe(String id, String status, String orderedAt, BigDecimal commission, long observedAt);
}
