package vn.affiliate;

import java.math.BigDecimal;
import java.math.MathContext;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

record Order(String id, String status, String orderedAt, BigDecimal commission) {
    Order merge(Order previous) {
        if (previous == null)
            return this;
        return new Order(id, status == null ? previous.status : status,
                orderedAt == null ? previous.orderedAt : orderedAt,
                commission == null ? previous.commission : commission);
    }
}

final class OrderParser {
    private final Map<String, List<String>> fields = new HashMap<>();
    private final Map<String, Totals> totals = new LinkedHashMap<>();
    private final BigDecimal divisor;
    private final String locale;
    private boolean hasCommission;

    private static class Totals {
        String status, date;
        BigDecimal order, lines = BigDecimal.ZERO;
        boolean missing;
    }

    OrderParser(Settings config, boolean api) {
        divisor = BigDecimal.valueOf(api ? config.number("SHOPEE_API_AMOUNT_DIVISOR", 1, 1, 1_000_000_000) : 1);
        locale = api ? "auto" : config.get("SHOPEE_EXPORT_NUMBER_LOCALE", "auto");
        if (!Set.of("auto", "vi-VN", "en-US").contains(locale))
            throw new IllegalArgumentException("Sai định dạng số.");
        aliases("orderId", "order_id", "ID đơn hàng", "order_sn", "Mã đơn hàng", "Mã đơn");
        aliases("status", "order_status", "conversion_status", "status", "Trạng thái đơn hàng", "Trạng thái đơn",
                "Trạng thái");
        aliases("orderedAt", "purchase_time", "order_time", "order_date", "create_time", "Thời gian đặt hàng",
                "Ngày đặt hàng");
        aliases("orderCommission", "order_commission", "total_order_commission", "total_commission",
                "Tổng hoa hồng đơn hàng", "Tổng hoa hồng của đơn hàng", "Hoa hồng");
        aliases("lineCommission", "item_commission", "product_commission", "item_total_commission", "commission",
                "Total Product Commission", "Tổng hoa hồng sản phẩm", "Hoa hồng sản phẩm");
        JsonParser.parseString(config.get("SHOPEE_FIELD_MAP", "{}")).getAsJsonObject().entrySet().forEach(entry -> {
            var field = entry.getKey();
            var names = new ArrayList<String>();
            for (var alias : entry.getValue().getAsJsonArray()) {
                if (key(alias.getAsString()).isEmpty())
                    throw new IllegalArgumentException("Tên cột trống.");
                names.add(key(alias.getAsString()));
            }
            if (!fields.containsKey(field) || names.isEmpty())
                throw new IllegalArgumentException("Kiểm tra SHOPEE_FIELD_MAP.");
            names.addAll(fields.get(field));
            fields.put(field, names);
        });
    }

    private void aliases(String name, String... values) {
        fields.put(name, Arrays.stream(values).map(OrderParser::key).toList());
    }

    static String key(String name) {
        return Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replace('đ', 'd').replaceAll("\\(\\s*(?:₫|d|vnd)\\s*\\)", "")
                .replaceAll("[^a-z0-9]", "");
    }

    boolean isOrderId(String key) {
        return fields.get("orderId").contains(key);
    }

    boolean header(List<String> columns) {
        return fields.get("orderId").stream().anyMatch(columns::contains)
                && (fields.get("orderCommission").stream().anyMatch(columns::contains)
                        || fields.get("lineCommission").stream().anyMatch(columns::contains));
    }

    private static Map<String, JsonElement> normalized(JsonElement input) {
        var row = new HashMap<String, JsonElement>();
        input.getAsJsonObject().entrySet().forEach(e -> row.put(key(e.getKey()), e.getValue()));
        return row;
    }

    private JsonElement find(Map<String, JsonElement> row, String field) {
        for (String name : fields.get(field)) {
            var value = row.get(name);
            if (value != null && field.endsWith("Commission"))
                hasCommission = true;
            if (text(value) != null)
                return value;
        }
        return null;
    }

    static String text(JsonElement value) {
        return value == null || !value.isJsonPrimitive() || value.getAsString().isBlank() ? null
                : value.getAsString().strip();
    }

    private BigDecimal money(JsonElement value) {
        String s = text(value);
        if (s == null || s.matches("(?i)-|–|—|n/a"))
            return null;
        s = s.replaceAll("(?iU)\\s|₫|đ|vnd", "").replaceFirst("^\\((.*)\\)$", "-$1");
        if (!value.getAsJsonPrimitive().isNumber()) {
            if (locale.equals("vi-VN") || (locale.equals("auto") && s.lastIndexOf(',') > s.lastIndexOf('.')
                    && !s.matches("[+-]?\\d{1,3}(,\\d{3})+"))) {
                s = s.replace(".", "").replace(',', '.');
            } else {
                if (locale.equals("auto") && s.matches("[+-]?\\d{1,3}(\\.\\d{3}){2,}"))
                    s = s.replace(".", "");
                s = s.replace(",", "");
            }
        }
        if (!s.matches("[+-]?(?:\\d+(?:\\.\\d+)?|\\.\\d+)(?:[Ee][+-]?\\d{1,2})?"))
            throw new IllegalArgumentException("Hoa hồng sai định dạng.");
        return new BigDecimal(s).divide(divisor, new MathContext(40));
    }

    private static JsonArray children(Map<String, JsonElement> row, String... keys) {
        for (var name : keys) {
            var value = row.get(name);
            if (value != null && value.isJsonArray() && !value.getAsJsonArray().isEmpty())
                return value.getAsJsonArray();
        }
        return null;
    }

    void add(JsonElement input) {
        add(input, Map.of());
    }

    private void add(JsonElement input, Map<String, JsonElement> parent) {
        var row = new HashMap<>(parent);
        row.putAll(normalized(input));
        var orders = children(row, "orders", "orderlist");
        if (orders != null) {
            // A conversion's commission cannot be attributed to each child.
            var shared = new HashMap<String, JsonElement>();
            for (String field : List.of("status", "orderedAt"))
                for (String name : fields.get(field))
                    if (row.containsKey(name))
                        shared.put(name, row.get(name));
            for (var child : orders)
                add(child, shared);
            return;
        }
        var id = text(find(row, "orderId"));
        if (id == null || id.matches("(?i)\\d+(?:\\.\\d+)?e[+-]?\\d+"))
            throw new IllegalArgumentException("Thiếu mã đơn hoặc mã đơn mất độ chính xác.");
        var t = totals.computeIfAbsent(id, k -> new Totals());
        if (t.status == null)
            t.status = text(find(row, "status"));
        if (t.date == null)
            t.date = text(find(row, "orderedAt"));
        var amount = money(find(row, "orderCommission"));
        if (amount != null) {
            if (t.order != null && t.order.compareTo(amount) != 0)
                throw new IllegalArgumentException("Hoa hồng cấp đơn không nhất quán.");
            t.order = amount;
        }
        var items = children(row, "items", "orderitems", "itemlist");
        if (items == null)
            line(t, row);
        else
            for (var item : items)
                line(t, normalized(item));
    }

    private void line(Totals t, Map<String, JsonElement> row) {
        var amount = money(find(row, "lineCommission"));
        if (amount == null)
            t.missing = true;
        else
            t.lines = t.lines.add(amount);
    }

    List<Order> result() {
        if (!totals.isEmpty() && !hasCommission)
            throw new IllegalArgumentException("Không tìm thấy cột hoa hồng.");
        var orders = new ArrayList<Order>();
        totals.forEach((id, t) -> orders.add(new Order(id, t.status, t.date,
                t.order != null ? t.order : t.missing ? null : t.lines)));
        return orders;
    }
}
