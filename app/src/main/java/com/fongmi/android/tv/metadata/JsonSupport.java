package com.fongmi.android.tv.metadata;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Provider JSON 解析小工具，容错空值与类型不匹配。 */
final class JsonSupport {

    private JsonSupport() {
    }

    static JsonObject parseObject(String body) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            JsonElement element = JsonParser.parseString(body);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static JsonArray parseArray(String body) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            JsonElement element = JsonParser.parseString(body);
            return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String str(JsonObject object, String key) {
        if (object == null) return "";
        try {
            JsonElement element = object.get(key);
            if (element == null || element.isJsonNull()) return "";
            if (element.isJsonPrimitive()) return element.getAsString().trim();
            return element.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String firstNonEmpty(String first, String second) {
        return first != null && !first.isEmpty() ? first : (second == null ? "" : second);
    }

    static int integer(JsonObject object, String key) {
        if (object == null) return 0;
        try {
            JsonElement element = object.get(key);
            if (element == null || element.isJsonNull()) return 0;
            return element.getAsInt();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static long longValue(JsonObject object, String key) {
        if (object == null) return 0;
        try {
            JsonElement element = object.get(key);
            if (element == null || element.isJsonNull()) return 0;
            return element.getAsLong();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static double dbl(JsonObject object, String key) {
        if (object == null) return 0;
        try {
            JsonElement element = object.get(key);
            if (element == null || element.isJsonNull()) return 0;
            return element.getAsDouble();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static boolean bool(JsonObject object, String key, boolean fallback) {
        if (object == null) return fallback;
        try {
            JsonElement element = object.get(key);
            if (element == null || element.isJsonNull()) return fallback;
            return element.getAsBoolean();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    static JsonObject obj(JsonObject object, String key) {
        if (object == null) return null;
        try {
            JsonElement element = object.get(key);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static JsonArray arr(JsonObject object, String key) {
        if (object == null) return null;
        try {
            JsonElement element = object.get(key);
            return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 去除接口返回的 HTML 标签与常见实体，保留段落换行。 */
    static String stripHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        String text = html.replaceAll("(?i)<br\\s*/?>", "\n");
        text = text.replaceAll("(?i)</p>", "\n");
        text = text.replaceAll("<[^>]+>", "");
        text = text.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">");
        text = text.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    static String imageUrl(String base, String path) {
        if (path == null) return null;
        String value = path.trim();
        if (value.isEmpty()) return null;
        if (value.startsWith("http://") || value.startsWith("https://")) return value;
        if (value.startsWith("//")) return "https:" + value;
        if (!value.startsWith("/")) value = "/" + value;
        return base + value;
    }
}
