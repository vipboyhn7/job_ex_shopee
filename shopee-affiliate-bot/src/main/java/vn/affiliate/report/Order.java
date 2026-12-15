package vn.affiliate.report;

import java.math.BigDecimal;

public record Order(String id, String status, String orderedAt, BigDecimal commission) {
    Order merge(Order previous) {
        if (previous == null)
            return this;
        return new Order(id, status == null ? previous.status : status,
                orderedAt == null ? previous.orderedAt : orderedAt,
                commission == null ? previous.commission : commission);
    }
}
