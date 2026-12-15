package vn.affiliate.common;

import com.google.gson.JsonElement;

public final class JsonValues {
    private JsonValues() {}

    public static JsonElement path(JsonElement obj, String path) {
        if (path.isEmpty())
            return obj;
        for (String part : path.split("\\.")) {
            if (obj == null || !obj.isJsonObject())
                return null;
            obj = obj.getAsJsonObject().get(part);
        }
        return obj;
    }
}
