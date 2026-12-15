package vn.affiliate.report;

import java.util.Arrays;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import vn.affiliate.persistence.repository.RunRepository;

@Repository
@RequiredArgsConstructor
public class RunHistory {
    public record Cursor(long startedAt, String id) {}
    public record Entry(Cursor cursor, String scheduleName, String status, Integer orderCount, Integer newOrderCount,
                 String error, List<String> links) {}
    public record Page(List<Entry> entries, Cursor next) {}

    private static final int PAGE_SIZE = 10;

    private final RunRepository repository;

    public Page page(Cursor before) {
        var rows = before == null ? repository.firstPage(PAGE_SIZE + 1)
            : repository.nextPage(before.startedAt(), before.id(), PAGE_SIZE + 1);
        var entries = rows.stream().limit(PAGE_SIZE).map(row -> {
            var cursor = new Cursor(row.getStartedAt(), row.getId());
            var files = row.getFiles();
            return new Entry(cursor, row.getScheduleName(), row.getStatus(), row.getOrderCount(), row.getNewOrderCount(),
                row.getError(), files == null ? List.of() : Arrays.asList(files.split(",")));
        }).toList();
        return new Page(entries, rows.size() > PAGE_SIZE ? entries.getLast().cursor() : null);
    }
}
