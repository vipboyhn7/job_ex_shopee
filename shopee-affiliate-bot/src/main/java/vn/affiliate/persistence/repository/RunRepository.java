package vn.affiliate.persistence.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import vn.affiliate.persistence.entity.RunEntity;

public interface RunRepository extends JpaRepository<RunEntity, String> {
    String HISTORY = """
        SELECT r.id,r.started_at AS "startedAt",r.schedule_name AS "scheduleName",r.status,
          r.order_count AS "orderCount",r.new_order_count AS "newOrderCount",r.error,
          COALESCE(r.report_files,d.files) AS files,d.sent,d.pending,d.retry
        FROM runs r
        LEFT JOIN LATERAL (
          SELECT string_agg(DISTINCT content,',' ORDER BY content) FILTER (WHERE kind='document') AS files,
            count(*) FILTER (WHERE sent_at IS NOT NULL) AS sent,
            count(*) FILTER (WHERE sent_at IS NULL AND (target<>'' OR attempts>0)) AS pending,
            count(*) FILTER (WHERE sent_at IS NULL AND last_error IS NOT NULL) AS retry
          FROM deliveries WHERE run_id=r.id
        ) d ON true
        """;

    interface HistoryRow {
        String getId();
        long getStartedAt();
        String getScheduleName();
        String getStatus();
        Integer getOrderCount();
        Integer getNewOrderCount();
        String getError();
        String getFiles();
        long getSent();
        long getPending();
        long getRetry();
    }

    @Query(value = HISTORY + "ORDER BY started_at DESC,id DESC LIMIT :size", nativeQuery = true)
    List<HistoryRow> firstPage(int size);

    @Query(value = HISTORY + "WHERE (started_at,id) < (:startedAt,:id) ORDER BY started_at DESC,id DESC LIMIT :size", nativeQuery = true)
    List<HistoryRow> nextPage(long startedAt, String id, int size);

    @Query(value = HISTORY + "WHERE r.id=:id", nativeQuery = true)
    Optional<HistoryRow> findProgress(String id);

    @Modifying
    @Query("UPDATE RunEntity r SET r.status='abandoned', r.finishedAt=:start WHERE r.status='running'")
    void abandonRunning(long start);

    @Modifying
    @Query(value = """
        INSERT INTO runs(id,schedule_name,scheduled_for,started_at,status)
        VALUES (:id,:schedule,:tick,:start,'running') ON CONFLICT DO NOTHING
        """, nativeQuery = true)
    int begin(String id, String schedule, Long tick, long start);

    @Modifying
    @Query("UPDATE RunEntity r SET r.status='failed', r.error=:reason, r.finishedAt=:finishedAt WHERE r.id=:id")
    void fail(String id, String reason, long finishedAt);

    @Modifying(flushAutomatically = true)
    @Query("""
        UPDATE RunEntity r SET r.status='succeeded', r.finishedAt=:finishedAt, r.source=:source,
          r.orderCount=:total, r.newOrderCount=:fresh, r.reportFiles=:files WHERE r.id=:id
        """)
    void complete(String id, String source, int total, int fresh, long finishedAt, String files);
}
