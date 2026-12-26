package com.fongmi.android.tv.metadata;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** 用 Wikidata 把中文标题解析为英文原名，供只支持英文关键词的搜索源使用。 */
final class WikidataTitle {

    interface Callback {
        void onResult(String englishTitle, boolean ok);
    }

    private static final String API_BASE = "https://www.wikidata.org/w/api.php";
    private static final String USER_AGENT = "clevebitr/TV/5.9.8 (Android) (https://github.com/clevebitr/TV)";
    private static final String PROVIDER = "wikidata";

    private WikidataTitle() {
    }

    static boolean needResolve(String keyword) {
        return keyword != null && !keyword.isEmpty() && containsCjk(keyword);
    }

    /** 解析失败或无英文标签时回调空字符串，调用方自行回落原关键词。 */
    static void resolve(String keyword, RequestScheduler.Priority priority, Callback callback) {
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null || keyword == null || keyword.isEmpty()) {
            callback.onResult("", false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbsearchentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("search", keyword)
                .addQueryParameter("language", "zh")
                .addQueryParameter("uselang", "zh")
                .addQueryParameter("type", "item")
                .addQueryParameter("limit", "5")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(PROVIDER, "title-search:" + keyword, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                List<String> ids = parseIds(body);
                if (ids.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                fetchLabels(keyword, ids, priority, callback);
            } catch (Throwable ignored) {
                callback.onResult("", false);
            }
        });
    }

    private static void fetchLabels(String keyword, List<String> ids, RequestScheduler.Priority priority, Callback callback) {
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult("", false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbgetentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("ids", String.join("|", ids))
                .addQueryParameter("props", "labels")
                .addQueryParameter("languages", "en|zh|zh-cn|zh-tw")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(PROVIDER, "title-labels:" + keyword, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                callback.onResult(pickEnglish(body, ids), true);
            } catch (Throwable ignored) {
                callback.onResult("", false);
            }
        });
    }

    private static List<String> parseIds(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray search = JsonSupport.arr(root, "search");
        List<String> ids = new ArrayList<>();
        if (search == null) return ids;
        for (JsonElement element : search) {
            if (element == null || !element.isJsonObject()) continue;
            String id = JsonSupport.str(element.getAsJsonObject(), "id");
            if (id.startsWith("Q") && !ids.contains(id)) ids.add(id);
        }
        return ids;
    }

    /** 按搜索排序取第一个有英文标签的实体。 */
    private static String pickEnglish(String body, List<String> ids) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return "";
        for (String id : ids) {
            JsonObject entity = JsonSupport.obj(entities, id);
            if (entity == null) continue;
            JsonObject labels = JsonSupport.obj(entity, "labels");
            JsonObject english = JsonSupport.obj(labels, "en");
            String value = JsonSupport.str(english, "value");
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static boolean containsCjk(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }
}
