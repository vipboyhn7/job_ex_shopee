package vn.affiliate.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "schedules")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ScheduleEntity {
    @Id
    private String name;
    private String cron;
    @Column(name = "time_zone")
    private String zone;
    @Column(name = "jitter_seconds")
    private int jitter;
    private int enabled;
    private int lookbackDays;
}
