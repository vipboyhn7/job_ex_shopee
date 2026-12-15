package vn.affiliate.schedule;

import java.util.List;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import vn.affiliate.persistence.repository.ScheduleRepository;

@Repository
@RequiredArgsConstructor
public class ScheduleStore {
    private final ScheduleRepository repository;
    private final TransactionTemplate tx;

    void initialize(Supplier<Schedule> defaultSchedule) {
        tx.executeWithoutResult(status -> {
            if (repository.markInitialized() == 1) insert(defaultSchedule.get());
        });
    }

    public List<Schedule> all() {
        return repository.findAllByOrderByNameAsc().stream().map(row ->
            new Schedule(row.getName(), row.getCron(), row.getZone(), row.getJitter(),
                row.getEnabled() == 1, row.getLookbackDays())).toList();
    }

    public boolean insert(Schedule schedule) {
        return repository.insert(schedule.name(), schedule.cron(), schedule.zone(), schedule.jitter(),
            schedule.enabled() ? 1 : 0, schedule.lookbackDays()) != 0;
    }

    public boolean update(Schedule schedule) {
        return repository.update(schedule.name(), schedule.cron(), schedule.zone(), schedule.jitter(), schedule.lookbackDays()) != 0;
    }

    public void setEnabled(String name, boolean enabled) {
        repository.setEnabled(name, enabled ? 1 : 0);
    }

    public void delete(String name) {
        repository.remove(name);
    }
}
