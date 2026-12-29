package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.log.AppLog;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** 豆瓣非官方接口的端点构造与基础解析：suggest 建议与条目页 IMDb。 */
final class DoubanApi {

    static final String ID = "douban";
    static final String SUGGEST_URL = "https://movie.douban.com/j/subject_suggest";
    static final String SUBJECT_URL = "https://movie.douban.com/subject/";

    private static final String TAG = "DoubanApi";

    private DoubanApi() {
    }

    /** suggest 建议条目原始字段；字段缺失按空串保留，由调用方按各自业务过滤。 */
    static final class SuggestItem {

        final String id;
        final String title;
        final String subTitle;
        final String year;
        final String type;

        SuggestItem(String id, String title, String subTitle, String year, String type) {
            this.id = id;
            this.title = title;
            this.subTitle = subTitle;
            this.year = year;
            this.type = type;
        }
    }

    interface SuggestCallback {
        void onResult(List<SuggestItem> items, boolean ok);
    }

    interface ImdbCallback {
        void onResult(String imdbId, boolean ok);
    }

    /** 请求豆瓣 suggest：仅 HTTP 失败或解析异常时 ok=false，合法 JSON 无数组按空结果成功处理。 */
    static void suggest(String keyword, String schedulerKey, RequestScheduler.Priority priority, SuggestCallback callback) {
        HttpUrl base = HttpUrl.parse(SUGGEST_URL);
        if (base == null) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("q", keyword).build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MetadataHttp.MOBILE_UA)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            List<SuggestItem> items;
            try {
                items = parseSuggest(body);
            } catch (Exception e) {
                AppLog.w(TAG, "解析豆瓣建议失败: " + schedulerKey, e);
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            callback.onResult(items, true);
        });
    }

    /** 请求豆瓣条目页并提取「IMDb: ttXXXX」；HTTP 失败或解析异常归为失败。 */
    static void subjectImdb(String subjectId, String schedulerKey, RequestScheduler.Priority priority, ImdbCallback callback) {
        if (subjectId == null || !subjectId.matches("\\d+")) {
            callback.onResult("", true);
            return;
        }
        HttpUrl base = HttpUrl.parse(SUBJECT_URL + subjectId + "/");
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        Request request = new Request.Builder()
                .url(base)
                .header("User-Agent", MetadataHttp.DESKTOP_UA)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            String imdbId;
            try {
                imdbId = extractImdbFromPage(body);
            } catch (Exception e) {
                AppLog.w(TAG, "解析豆瓣条目页 IMDb 失败: " + subjectId, e);
                callback.onResult("", false);
                return;
            }
            callback.onResult(imdbId, true);
        });
    }

    private static List<SuggestItem> parseSuggest(String body) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return Collections.emptyList();
        List<SuggestItem> items = new ArrayList<>();
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            items.add(new SuggestItem(
                    JsonSupport.str(item, "id"),
                    JsonSupport.str(item, "title"),
                    JsonSupport.str(item, "sub_title"),
                    JsonSupport.str(item, "year"),
                    JsonSupport.str(item, "type")));
        }
        return items;
    }

    private static String extractImdbFromPage(String body) {
        if (body == null || body.isEmpty()) return "";
        int index = body.toLowerCase(java.util.Locale.ROOT).indexOf("imdb");
        if (index >= 0) {
            int end = Math.min(body.length(), index + 400);
            String near = MetadataUtil.extractImdbId(body.substring(index, end));
            if (!near.isEmpty()) return near;
        }
        return MetadataUtil.extractImdbId(body);
    }
}
