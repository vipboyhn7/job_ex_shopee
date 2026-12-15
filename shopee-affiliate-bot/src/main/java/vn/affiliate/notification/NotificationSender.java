package vn.affiliate.notification;

import java.io.IOException;
import vn.affiliate.notification.NotificationSettings.Channel;
import vn.affiliate.notification.NotificationSettings.Destination;

interface NotificationSender {
    Channel channel();

    Result send(Destination destination, boolean document, String content) throws IOException;

    record Result(boolean sent, Integer errorCode, Integer retryAfterSeconds) {}
}
