package vn.affiliate.persistence.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import vn.affiliate.persistence.entity.ScheduleEntity;

public interface ScheduleRepository extends JpaRepository<ScheduleEntity, String> {
    List<ScheduleEntity> findAllByOrderByNameAsc();

    @Modifying
    @Transactional
    @Query(value = "INSERT INTO bot_meta VALUES ('initialized') ON CONFLICT DO NOTHING", nativeQuery = true)
    int markInitialized();

    @Modifying
    @Transactional
    @Query(value = """
        INSERT INTO schedules(name,cron,time_zone,jitter_seconds,enabled,lookback_days)
        VALUES (:name,:cron,:zone,:jitter,:enabled,:lookbackDays) ON CONFLICT DO NOTHING
        """, nativeQuery = true)
    int insert(String name, String cron, String zone, int jitter, int enabled, int lookbackDays);

    @Modifying
    @Transactional
    @Query("""
        UPDATE ScheduleEntity s SET s.cron=:cron, s.zone=:zone, s.jitter=:jitter, s.lookbackDays=:lookbackDays
        WHERE s.name=:name
        """)
    int update(String name, String cron, String zone, int jitter, int lookbackDays);

    @Modifying
    @Transactional
    @Query("UPDATE ScheduleEntity s SET s.enabled=:enabled WHERE s.name=:name")
    void setEnabled(String name, int enabled);

    @Modifying
    @Transactional
    @Query("DELETE FROM ScheduleEntity s WHERE s.name=:name")
    void remove(String name);
}
