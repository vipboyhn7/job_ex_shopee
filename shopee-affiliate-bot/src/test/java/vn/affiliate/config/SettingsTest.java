package vn.affiliate.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import vn.affiliate.shopee.Shopee;
import vn.affiliate.shopee.ShopeeReportSource;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {
    @TempDir Path directory;

    @Test void ideStartedFromRepositoryRootUsesTheSameSessionAsLoginScript() throws Exception {
        Path project = Files.createDirectory(directory.resolve("shopee-affiliate-bot"));
        Files.createFile(project.resolve("settings.gradle"));
        Files.writeString(project.resolve(".env"), "SESSION_ENCRYPTION_KEY=" + "a".repeat(64) + "\n");
        var settings = Settings.load(directory, Map.of());
        assertEquals(project.resolve("data/session.enc"), settings.session());

        var source = new ShopeeReportSource(settings, new Shopee(settings));
        assertFalse(source.ready());
        Files.createDirectories(settings.data());
        Files.createFile(settings.session());
        assertTrue(source.ready());
    }

    @Test void preservesAnExplicitDataPathAndHonorsDotenvInTheWorkingDirectory() throws Exception {
        Path project = Files.createDirectory(directory.resolve("shopee-affiliate-bot"));
        Files.createFile(project.resolve("settings.gradle"));
        Files.writeString(project.resolve(".env"), "BOT_PORT=8080\n");
        Path explicit = directory.resolve("custom");
        assertEquals(explicit, Settings.load(directory, Map.of("BOT_DATA_DIR", explicit.toString())).data());

        Files.writeString(directory.resolve(".env"), "BOT_PORT=9000\n");
        assertEquals("9000", Settings.load(directory, Map.of()).get("BOT_PORT"));
    }
}
