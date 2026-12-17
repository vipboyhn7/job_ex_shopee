package vn.affiliate.config;

import io.github.cdimascio.dotenv.Dotenv;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;

public record Settings(Map<String,Object> values) {
    public static Settings load() {
        return load(Path.of("").toAbsolutePath(), System.getenv());
    }

    static Settings load(Path workingDirectory, Map<String,String> environment) {
        Path directory = configurationDirectory(workingDirectory);
        var values = new HashMap<String,Object>();
        Dotenv.configure().directory(directory.toString()).ignoreIfMissing().load()
            .entries(Dotenv.Filter.DECLARED_IN_ENV_FILE)
            .forEach(entry -> values.put(entry.getKey(), entry.getValue().replaceFirst("^'(.*)'$", "$1")));
        environment.forEach((key,value) -> {
            if (key.matches("(BOT|SHOPEE|TELEGRAM|DEFAULT|POSTGRES|ADMIN|SESSION|REPORT|SCHEDULE|DB)_.*"))
                values.put(key, value);
        });

        if (!workingDirectory.equals(directory)) {
            var settings = new Settings(values);
            values.put("BOT_DATA_DIR", directory.resolve(settings.get("BOT_DATA_DIR", "data")).normalize().toString());
        }
        return new Settings(Map.copyOf(values));
    }

    private static Path configurationDirectory(Path workingDirectory) {
        Path project = workingDirectory.resolve("shopee-affiliate-bot");
        if (!Files.isRegularFile(workingDirectory.resolve(".env"))
                && Files.isRegularFile(project.resolve("settings.gradle"))
                && Files.isRegularFile(project.resolve(".env"))) {
            return project;
        }
        return workingDirectory;
    }

    public String get(String key, String fallback) {
        var value = (String) values.get(key);
        return value == null || value.isBlank() ? fallback : value.strip();
    }
    public String get(String key) { return get(key, ""); }
    public String required(String key) {
        if (get(key).isBlank()) throw new IllegalArgumentException("Thiếu " + key);
        return get(key);
    }
    public int number(String key, int fallback, int min, int max) {
        int n = Integer.parseInt(get(key, String.valueOf(fallback)));
        if (n < min || n > max) throw new IllegalArgumentException("Giá trị " + key + " ngoài giới hạn.");
        return n;
    }
    public boolean flag(String key, boolean fallback) {
        return switch (get(key, Boolean.toString(fallback))) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(key + " phải là true hoặc false.");
        };
    }
    public ZoneId zone() { return ZoneId.of(get("BOT_TIMEZONE", "Asia/Ho_Chi_Minh")); }
    public Path data() { return Path.of(get("BOT_DATA_DIR","data")).toAbsolutePath(); }
    public Path reports() { return data().resolve("reports"); }
    public Path session() { return data().resolve("session.enc"); }
    public String format() {
        String format = get("REPORT_FORMAT", "csv");
        if (!Set.of("csv","xlsx","both").contains(format)) throw new IllegalArgumentException("Kiểm tra REPORT_FORMAT.");
        return format;
    }
    public static boolean shopee(URI url) {
        return "https".equals(url.getScheme()) && "affiliate.shopee.vn".equals(url.getHost())
            && url.getUserInfo() == null && (url.getPort() == -1 || url.getPort() == 443);
    }
    public URI url(String name, String path) {
        URI url = URI.create("https://affiliate.shopee.vn/").resolve(get(name,path));
        if (!shopee(url)) throw new IllegalArgumentException("Kiểm tra tên miền của " + name);
        return url;
    }
}
