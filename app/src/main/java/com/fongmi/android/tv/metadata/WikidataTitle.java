package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.fongmi.android.tv.BuildConfig;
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

    private static final String TAG = "WikidataTitle";
    private static final String API_BASE = "https://www.wikidata.org/w/api.php";
    private static final String USER_AGENT = "clevebitr/TV/" + BuildConfig.VERSION_NAME + " (Android) (https://github.com/clevebitr/TV)";
    private static final String PROVIDER = "wikidata";

    private WikidataTitle() {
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
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata 标题搜索结果失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    /** 反向解析：按外文关键词搜索实体，取排序靠前的纯中文标签。 */
    static void resolveReverse(String keyword, RequestScheduler.Priority priority, Callback callback) {
        if (keyword == null || keyword.isEmpty() || containsCjk(keyword)) {
            callback.onResult("", false);
            return;
        }
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult("", false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbsearchentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("search", keyword)
                .addQueryParameter("language", reverseLanguage(keyword))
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
                fetchChineseLabels(keyword, ids, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata 反向标题搜索结果失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static void fetchChineseLabels(String keyword, List<String> ids, RequestScheduler.Priority priority, Callback callback) {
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
                .addQueryParameter("languages", "zh|zh-cn|zh-hans|zh-hant|zh-tw")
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
                callback.onResult(pickChinese(body, ids), true);
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata 中文标签失败: " + keyword, e);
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
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata 英文标签失败: " + keyword, e);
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

    private static String pickChinese(String body, List<String> ids) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return "";
        for (String id : ids) {
            JsonObject entity = JsonSupport.obj(entities, id);
            if (entity == null) continue;
            JsonObject labels = JsonSupport.obj(entity, "labels");
            for (String lang : new String[]{"zh-cn", "zh", "zh-hans", "zh-hant", "zh-tw"}) {
                JsonObject entry = JsonSupport.obj(labels, lang);
                String value = JsonSupport.str(entry, "value");
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }

    /** 按外文关键词文字选择 Wikidata 搜索语言，其余拉丁类默认走英文标签检索。 */
    private static String reverseLanguage(String keyword) {
        for (int i = 0; i < keyword.length(); i++) {
            char c = keyword.charAt(i);
            if (c >= 0x3040 && c <= 0x30FF) return "ja";
            if ((c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x1100 && c <= 0x11FF)) return "ko";
            if (c >= 0x0400 && c <= 0x04FF) return "ru";
            if (c >= 0x0E00 && c <= 0x0E7F) return "th";
            if (c >= 0x0600 && c <= 0x06FF) return "ar";
        }
        return "en";
    }

    private static boolean containsCjk(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }
}
