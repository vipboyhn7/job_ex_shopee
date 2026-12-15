package vn.affiliate.migration;

import vn.affiliate.config.Settings;
import vn.affiliate.schedule.Schedule;

import lombok.RequiredArgsConstructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Collections;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LegacyImport {
    private final JdbcTemplate db;
    private final Settings c;


    @Transactional(rollbackFor = Exception.class)
    public void execute() throws Exception {
        Path file = c.data().resolve("affiliate-bot.db");
        if (!Files.isRegularFile(file))
            throw new IllegalStateException("Thiếu affiliate-bot.db trong thư mục dữ liệu.");
        var tables = List.of("schedules", "runs", "affiliate_orders", "order_history", "deliveries");
        db.execute("LOCK TABLE bot_meta," + String.join(",", tables) + " IN EXCLUSIVE MODE");
        for (String table : tables) {
            if (db.queryForObject("SELECT EXISTS(SELECT 1 FROM " + table + ")", Boolean.class))
                throw new IllegalStateException("Chỉ được nhập vào PostgreSQL trống, trước lần chạy web đầu tiên.");
        }
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + file.toUri() + "?mode=ro")) {
            conn.setAutoCommit(false);
            for (String table : tables) {
                var columns = db.queryForList("""
                        SELECT column_name FROM information_schema.columns WHERE table_schema=current_schema()
                        AND table_name=? AND (table_name<>'deliveries' OR column_name NOT IN ('channel','target'))
                        AND (table_name<>'schedules' OR column_name<>'lookback_days')
                        AND (table_name<>'runs' OR column_name<>'report_files')
                        ORDER BY ordinal_position
                        """, String.class, table);
                String names = String.join(",", columns);
                String sql = "INSERT INTO " + table + "(" + names + ") VALUES ("
                        + String.join(",", Collections.nCopies(columns.size(), "?")) + ")";
                try (var st = conn.createStatement(); var rs = st.executeQuery("SELECT " + names + " FROM " + table)) {
                    while (rs.next()) {
                        var row = new Object[columns.size()];
                        for (int i = 0; i < row.length; i++)
                            row[i] = columns.get(i).equals("commission_vnd")
                                    ? rs.getBigDecimal(i + 1)
                                    : rs.getObject(i + 1);
                        if (table.equals("schedules"))
                            Schedule.parse(rs.getString("cron"));
                        db.update(sql, row);
                    }
                }
            }
        }
        db.execute(
                "SELECT setval(pg_get_serial_sequence('deliveries','id'),COALESCE(max(id),0)+1,false) FROM deliveries");
        db.update("UPDATE runs SET status='abandoned',finished_at=? WHERE status='running'",
                System.currentTimeMillis());
        db.update("INSERT INTO bot_meta VALUES ('initialized')");
    }
}
