package vn.affiliate;

import io.github.cdimascio.dotenv.Dotenv;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;

record Settings(Map<String,Object> values) {
    static Settings load() {
        var values = new HashMap<String,Object>();
        Dotenv.configure().ignoreIfMissing().load().entries(Dotenv.Filter.DECLARED_IN_ENV_FILE)
            .forEach(e -> values.put(e.getKey(), e.getValue().replaceFirst("^'(.*)'$", "$1")));
        System.getenv().forEach((key,value) -> {
            if (key.matches("(BOT|SHOPEE|TELEGRAM|DEFAULT|POSTGRES|ADMIN|SESSION|REPORT|SCHEDULE|DB)_.*"))
                values.put(key, value);
        });
        return new Settings(Map.copyOf(values));
    }

    String get(String key, String fallback) {
        var value = (String) values.get(key);
        return value == null || value.isBlank() ? fallback : value.strip();
    }
    String get(String key) { return get(key, ""); }
    String required(String key) {
        if (get(key).isBlank()) throw new IllegalArgumentException("Thiếu " + key);
        return get(key);
    }
    int number(String key, int fallback, int min, int max) {
        int n = Integer.parseInt(get(key, String.valueOf(fallback)));
        if (n < min || n > max) throw new IllegalArgumentException("Giá trị " + key + " ngoài giới hạn.");
        return n;
    }
    boolean flag(String key, boolean fallback) {
        return switch (get(key, Boolean.toString(fallback))) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(key + " phải là true hoặc false.");
        };
    }
    ZoneId zone() { return ZoneId.of(get("BOT_TIMEZONE", "Asia/Ho_Chi_Minh")); }
    Path data() { return Path.of(get("BOT_DATA_DIR","data")).toAbsolutePath(); }
    Path reports() { return data().resolve("reports"); }
    Path session() { return data().resolve("session.enc"); }
    String format() {
        String format = get("REPORT_FORMAT", "csv");
        if (!Set.of("csv","xlsx","both").contains(format)) throw new IllegalArgumentException("Kiểm tra REPORT_FORMAT.");
        return format;
    }
    static boolean shopee(URI url) {
        return "https".equals(url.getScheme()) && "affiliate.shopee.vn".equals(url.getHost())
            && url.getUserInfo() == null && (url.getPort() == -1 || url.getPort() == 443);
    }
    URI url(String name, String path) {
        URI url = URI.create("https://affiliate.shopee.vn/").resolve(get(name,path));
        if (!shopee(url)) throw new IllegalArgumentException("Kiểm tra tên miền của " + name);
        return url;
    }
}
