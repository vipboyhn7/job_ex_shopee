package vn.affiliate.report;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.affiliate.persistence.repository.RunRepository;

@Repository
@RequiredArgsConstructor
public class RunHistory {
    public record Cursor(long startedAt, String id) {}
    public record Entry(Cursor cursor, String scheduleName, String status, Integer orderCount, Integer newOrderCount,
                 String error, List<String> links, DeliveryProgress delivery) {
        public boolean emptyReport() {
            return status.equals("succeeded") && Integer.valueOf(0).equals(orderCount);
        }
    }
    public record Page(List<Entry> entries, Cursor next) {}
    public record DeliveryProgress(long sent, long pending, long retry) {
        public boolean hasNotifications() { return sent > 0 || pending > 0; }

        public String label() {
            if (!hasNotifications()) return "Tải trực tiếp · Chưa gửi qua kênh";
            if (pending == 0) return "Đã gửi " + sent + " thông báo";
            if (retry > 0) return sent + " đã gửi · " + retry + " sẽ thử lại";
            return sent + " đã gửi · " + pending + " đang chờ gửi";
        }
    }

    private static final int PAGE_SIZE = 10;

    private final RunRepository repository;

    public Page page(Cursor before) {
        var rows = before == null ? repository.firstPage(PAGE_SIZE + 1)
            : repository.nextPage(before.startedAt(), before.id(), PAGE_SIZE + 1);
        var entries = rows.stream().limit(PAGE_SIZE).map(RunHistory::entry).toList();
        return new Page(entries, rows.size() > PAGE_SIZE ? entries.getLast().cursor() : null);
    }

    public Optional<Entry> find(String id) {
        return repository.findProgress(id).map(RunHistory::entry);
    }

    private static Entry entry(RunRepository.HistoryRow row) {
        var cursor = new Cursor(row.getStartedAt(), row.getId());
        var files = row.getFiles();
        return new Entry(cursor, row.getScheduleName(), row.getStatus(), row.getOrderCount(), row.getNewOrderCount(),
            row.getError(), files == null || files.isEmpty() ? List.of() : Arrays.asList(files.split(",")),
            new DeliveryProgress(row.getSent(), row.getPending(), row.getRetry()));
    }
}
