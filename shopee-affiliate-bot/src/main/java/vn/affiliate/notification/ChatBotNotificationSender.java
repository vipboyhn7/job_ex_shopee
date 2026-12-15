package vn.affiliate.notification;

import vn.affiliate.config.Settings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.core.io.FileSystemResource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import vn.affiliate.notification.NotificationSettings.Channel;
import vn.affiliate.notification.NotificationSettings.Destination;

final class ChatBotNotificationSender implements NotificationSender {
    private final Channel channel;
    private final RestClient client;
    private final Settings settings;
    private final String endpoint;
    private final String attachmentMethod;
    private final String attachmentField;

    ChatBotNotificationSender(Channel channel, RestClient client, Settings settings,
                              String endpoint, String attachmentMethod, String attachmentField) {
        this.channel = channel;
        this.client = client;
        this.settings = settings;
        this.endpoint = endpoint;
        this.attachmentMethod = attachmentMethod;
        this.attachmentField = attachmentField;
    }

    @Override
    public Channel channel() {
        return channel;
    }

    @Override
    public Result send(Destination destination, boolean document, String content) throws IOException {
        var request = client.post().uri(endpoint + destination.token() + (document ? attachmentMethod : "/sendMessage"));
        Object body = document ? attachment(destination.recipient(), content)
            : Map.of("chat_id", destination.recipient(), "text", content);
        return NotificationTransport.exchange(request.body(body), json -> {
            var ok = json.get("ok");
            return ok != null && !ok.isJsonNull() && ok.getAsBoolean();
        }, "error_code");
    }

    private LinkedMultiValueMap<String, Object> attachment(String recipient, String content) throws IOException {
        Path path = settings.reports().resolve(content);
        if (!path.getFileName().toString().equals(content) || !content.matches(".*\\.(csv|xlsx)")
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 50_000_000)
            throw new IllegalArgumentException("Tệp báo cáo không hợp lệ.");
        var parts = new LinkedMultiValueMap<String, Object>();
        parts.add("chat_id", recipient);
        parts.add(attachmentField, new FileSystemResource(path));
        return parts;
    }
}
