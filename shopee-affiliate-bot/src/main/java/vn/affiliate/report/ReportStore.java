package vn.affiliate.report;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.function.BooleanSupplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import vn.affiliate.persistence.entity.OrderHistoryEntity;
import vn.affiliate.persistence.entity.OrderHistoryId;
import vn.affiliate.persistence.repository.AffiliateOrderRepository;
import vn.affiliate.persistence.repository.RunRepository;

@Repository
@RequiredArgsConstructor
public class ReportStore {
    private final JdbcTemplate jdbc;
    private final RunRepository runs;
    private final AffiliateOrderRepository orders;

    @PersistenceContext
    private EntityManager entities;

    boolean withRunLock(BooleanSupplier run) {
        // Keep a separate JDBC session for the advisory lock across the report transactions.
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection -> {
            try (var statement = connection.createStatement()) {
                try (var result = statement.executeQuery("SELECT pg_try_advisory_lock(65711204)")) {
                    if (!result.next() || !result.getBoolean(1)) return false;
                }
                try {
                    return run.getAsBoolean();
                } finally {
                    statement.execute("SELECT pg_advisory_unlock(65711204)");
                }
            }
        }));
    }

    @Transactional
    public boolean begin(String id, String schedule, Long tick, long start) {
        runs.abandonRunning(start);
        return runs.begin(id, schedule, tick, start) != 0;
    }

    void fail(String id, String reason, long finishedAt) {
        runs.fail(id, reason, finishedAt);
    }

    int saveOrders(String run, Report report, long observedAt) {
        int fresh = 0;
        for (Order order : report.orders()) {
            Order previous = orders.snapshot(order.id()).orElse(null);
            if (previous == null) fresh++;
            Order item = order.merge(previous);
            orders.observe(item.id(), item.status(), item.orderedAt(), item.commission(), observedAt);
            if (!item.equals(previous)) entities.persist(new OrderHistoryEntity(
                new OrderHistoryId(item.id(), run), observedAt, item.status(), item.orderedAt(), item.commission()));
        }
        return fresh;
    }

    void complete(String id, Report report, int fresh, long finishedAt, String files) {
        runs.complete(id, report.source(), report.orders().size(), fresh, finishedAt, files);
    }
}
