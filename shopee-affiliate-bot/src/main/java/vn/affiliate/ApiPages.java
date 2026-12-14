package vn.affiliate;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.microsoft.playwright.Locator;

final class ApiPages {
    private static final String[] ROWS = ("data.conversionReport.nodes data.conversion_report.list data.conversionReport.list "
            +
            "data.list data.items data.records data.rows data.orders data.conversion_list data list items records rows orders")
            .split(" ");
    private static final String[] PAGING = ("data.conversionReport.pageInfo data.conversion_report.pagination data.pagination "
            +
            "data.pageInfo data.page_info pagination pageInfo page_info data ").split(" ", -1);
    private final Settings config;
    private final Set<JsonArray> seen = new HashSet<>();
    private final OrderParser parser;
    private int count;

    ApiPages(Settings config) {
        this.config = config;
        parser = new OrderParser(config, true);
    }

    static JsonElement path(JsonElement obj, String path) {
        if (path.isEmpty())
            return obj;
        for (String part : path.split("\\.")) {
            if (obj == null || !obj.isJsonObject())
                return null;
            obj = obj.getAsJsonObject().get(part);
        }
        return obj;
    }

    static JsonElement decode(String json) {
        var root = JsonParser.parseString(json);
        var errors = path(root, "errors");
        for (String key : List.of("error", "error_code")) {
            var v = path(root, key);
            if (v != null && !v.isJsonNull()
                    && (!v.isJsonPrimitive() || !Set.of("", "0", "false").contains(v.getAsString())))
                throw new IllegalStateException("Shopee báo lỗi truy vấn.");
        }
        if ("false".equals(OrderParser.text(path(root, "success")))
                || errors != null && errors.isJsonArray() && !errors.getAsJsonArray().isEmpty())
            throw new IllegalStateException("Shopee báo lỗi truy vấn.");
        return root;
    }

    private String meta(JsonElement root, String override, String... keys) {
        if (!override.isEmpty()) {
            var value = OrderParser.text(path(root, override));
            if (value == null)
                throw new IllegalArgumentException("Sai đường dẫn phân trang.");
            return value;
        }
        for (var base : PAGING)
            for (var key : keys) {
                var value = OrderParser.text(path(path(root, base), key));
                if (value != null)
                    return value;
            }
        return null;
    }

    boolean add(JsonElement root, Locator next) {
        var rowsPath = config.get("SHOPEE_API_ROWS_PATH");
        var rows = path(root, rowsPath);
        if (rowsPath.isEmpty() && !root.isJsonArray()) {
            rows = Arrays.stream(ROWS).map(p -> path(root, p)).filter(Objects::nonNull).filter(JsonElement::isJsonArray)
                    .findFirst().orElse(null);
        }
        if (rows == null || !rows.isJsonArray()) {
            // The conversion report returns data.list=null for a successful empty first page.
            var conversionList = path(root, "data.list");
            if (!seen.isEmpty() || !(rowsPath.isEmpty() || rowsPath.equals("data.list"))
                    || conversionList == null || !conversionList.isJsonNull()
                    || !"0".equals(OrderParser.text(path(root, "code")))
                    || !"0".equals(OrderParser.text(path(root, "data.total_count"))))
                throw new IllegalArgumentException("Kiểm tra SHOPEE_API_ROWS_PATH.");
            rows = new JsonArray();
        }
        var batch = rows.getAsJsonArray();
        if (!seen.add(batch))
            throw new IllegalStateException("Trang báo cáo trùng lặp.");
        batch.forEach(parser::add);
        count += batch.size();
        var flag = meta(root, config.get("SHOPEE_API_HAS_MORE_PATH"), "has_more", "hasMore", "hasNextPage",
                "has_next_page");
        var pages = meta(root, config.get("SHOPEE_API_TOTAL_PAGES_PATH"), "total_pages", "totalPages", "page_count",
                "pageCount");
        var total = meta(root, "", "total_count", "totalCount", "total");
        boolean more;
        if (flag != null)
            more = switch (flag) {
                case "1", "true" -> true;
                case "0", "false" -> false;
                default -> throw new IllegalArgumentException("Cờ phân trang không hợp lệ.");
            };
        else if (pages != null)
            more = seen.size() < Integer.parseUnsignedInt(pages);
        else if (total != null)
            more = count < Long.parseLong(total);
        else if (next != null && next.isVisible())
            more = !next.isDisabled();
        else if (config.flag("SHOPEE_API_SINGLE_PAGE", false))
            more = false;
        else
            throw new IllegalStateException("Chưa xác nhận được trang cuối.");
        if (more && (batch.isEmpty() || seen.size() >= config.number("SHOPEE_MAX_PAGES", 100, 1, 1000)))
            throw new IllegalStateException("Trang rỗng hoặc vượt giới hạn trang.");
        return more;
    }

    List<Order> orders() {
        return parser.result();
    }
}
