package vn.affiliate.persistence.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "runs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RunEntity {
    @Id
    private String id;
    private String scheduleName;
    private Long scheduledFor;
    private long startedAt;
    private Long finishedAt;
    private String status;
    private String source;
    private Integer orderCount;
    private Integer newOrderCount;
    private String error;
    private String reportFiles;
}
