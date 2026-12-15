package vn.affiliate.notification;

import vn.affiliate.config.Settings;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import vn.affiliate.notification.NotificationSettings.Channel;

@Configuration(proxyBeanMethods = false)
class NotificationConfiguration {
    @Bean
    static RestClient notificationClient() {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(45));
        return RestClient.builder().requestFactory(factory).build();
    }

    @Bean
    static NotificationSender telegramSender(@Qualifier("notificationClient") RestClient client, Settings settings) {
        return new ChatBotNotificationSender(Channel.telegram, client, settings,
            "https://api.telegram.org/bot", "/sendDocument", "document");
    }

    @Bean
    static NotificationSender zaloSender(@Qualifier("notificationClient") RestClient client, Settings settings) {
        return new ChatBotNotificationSender(Channel.zalo, client, settings,
            "https://bot-api.zaloplatforms.com/bot", "/sendFile", "file");
    }

    @Bean
    static NotificationSender messengerSender(@Qualifier("notificationClient") RestClient client) {
        return new MessengerNotificationSender(client);
    }
}
