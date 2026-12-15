package vn.affiliate.notification;

import lombok.RequiredArgsConstructor;
import java.util.Map;
import org.springframework.web.client.RestClient;
import vn.affiliate.notification.NotificationSettings.Channel;
import vn.affiliate.notification.NotificationSettings.Destination;

@RequiredArgsConstructor
final class MessengerNotificationSender implements NotificationSender {
    private final RestClient client;


    @Override
    public Channel channel() {
        return Channel.messenger;
    }

    @Override
    public Result send(Destination destination, boolean document, String content) {
        // Messenger sends the summary as text, including any historical queued content.
        var request = client.post().uri("https://graph.facebook.com/v27.0/" + destination.pageId() + "/messages")
            .headers(headers -> headers.setBearerAuth(destination.token()))
            .body(Map.of("recipient", Map.of("id", destination.recipient()), "messaging_type", "UPDATE",
                "message", Map.of("text", content)));
        return NotificationTransport.exchange(request, json -> {
            var id = json.get("message_id");
            return id != null && !id.isJsonNull();
        }, "error.code");
    }
}
