package vn.affiliate;

import vn.affiliate.config.Settings;
import vn.affiliate.migration.LegacyImport;
import vn.affiliate.notification.Notifications;
import vn.affiliate.report.Reports;
import vn.affiliate.shopee.ReportWorker;
import vn.affiliate.shopee.Shopee;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Application {
    @Bean
    Settings settings() {
        return Settings.load();
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("mac-worker")) {
            ReportWorker.serve();
            return;
        }
        var config = Settings.load();
        if (args.length == 2 && args[0].equals("mac-worker-config")) {
            ReportWorker.writeConfig(config,java.nio.file.Path.of(args[1]));
            return;
        }
        if (args.length == 1 && args[0].equals("auth")) {
            new Shopee(config).capture();
            return;
        }
        var app = new SpringApplication(Application.class);
        app.setDefaultProperties(config.values());
        boolean cli = args.length == 1 && !args[0].startsWith("--");
        if (cli)
            app.setWebApplicationType(WebApplicationType.NONE);
        var context = app.run(args);
        if (cli) {
            try (context) {
                switch (args[0]) {
                    case "run" -> {
                        if (!context.getBean(Reports.class).run(null, null))
                            throw new IllegalStateException("Đã có lượt chạy khác.");
                    }
                    case "deliver" -> context.getBean(Notifications.class).deliver(true);
                    case "import-sqlite" -> context.getBean(LegacyImport.class).execute();
                    default -> throw new IllegalArgumentException("Lệnh hợp lệ gồm auth, run, deliver, import-sqlite.");
                }
            }
        }
    }
}
