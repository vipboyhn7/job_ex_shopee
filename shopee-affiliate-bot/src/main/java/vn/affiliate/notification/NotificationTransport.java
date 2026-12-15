package vn.affiliate.notification;

import vn.affiliate.common.JsonValues;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.function.Predicate;
import org.springframework.web.client.RestClient;
import vn.affiliate.notification.NotificationSender.Result;

final class NotificationTransport {
    private NotificationTransport() {}

    static Result exchange(RestClient.RequestBodySpec request, Predicate<JsonObject> success, String errorPath) {
        var response = request.exchange((req, res) -> JsonParser.parseString(res.bodyTo(String.class)).getAsJsonObject());
        if (success.test(response)) return new Result(true, null, null);
        var code = integerAt(response, errorPath);
        Integer retryAfter;
        try {
            retryAfter = integerAt(response, "parameters.retry_after");
        } catch (IllegalStateException | NumberFormatException | UnsupportedOperationException e) {
            retryAfter = null;
        }
        return new Result(false, code, retryAfter);
    }

    private static Integer integerAt(JsonObject response, String path) {
        var value = JsonValues.path(response, path);
        return value == null || value.isJsonNull() ? null : value.getAsInt();
    }
}
