package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.log.AppLog;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** Wikidata 公开接口 wbsearchentities / wbgetentities 的端点构造与基础解析。 */
final class WikidataApi {

    static final String ID = "wikidata";
    static final String API_BASE = "https://www.wikidata.org/w/api.php";

    private static final String TAG = "WikidataApi";

    private WikidataApi() {
    }

    interface IdsCallback {
        void onResult(List<String> ids, boolean ok);
    }

    interface EntityCallback {
        void onResult(@Nullable JsonObject root, boolean ok);
    }

    /** 搜索实体并返回 Q 编号；无结果按空列表成功处理。 */
    static void searchEntities(String keyword, String language, int limit, String schedulerKey, RequestScheduler.Priority priority, IdsCallback callback) {
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbsearchentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("search", keyword)
                .addQueryParameter("language", language)
                .addQueryParameter("uselang", "zh")
                .addQueryParameter("type", "item")
                .addQueryParameter("limit", String.valueOf(limit))
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MetadataHttp.USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            List<String> ids;
            try {
                ids = parseSearchIds(JsonSupport.parseObject(body));
            } catch (Exception e) {
                AppLog.w(TAG, "解析 Wikidata 搜索失败: " + schedulerKey, e);
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            callback.onResult(ids, true);
        });
    }

    /** 按 Q 编号批量取实体；languages/sitefilter 为空时保持现有省略参数行为。 */
    static void fetchEntities(List<String> ids, String props, @Nullable String languages, @Nullable String sitefilter, String schedulerKey, RequestScheduler.Priority priority, EntityCallback callback) {
        HttpUrl base = HttpUrl.parse(API_BASE);
        if (base == null) {
            callback.onResult(null, false);
            return;
        }
        HttpUrl.Builder builder = base.newBuilder()
                .addQueryParameter("action", "wbgetentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("ids", String.join("|", ids))
                .addQueryParameter("props", props);
        if (languages != null && !languages.isEmpty()) builder.addQueryParameter("languages", languages);
        if (sitefilter != null && !sitefilter.isEmpty()) builder.addQueryParameter("sitefilter", sitefilter);
        Request request = new Request.Builder()
                .url(builder.build())
                .header("User-Agent", MetadataHttp.USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(null, false);
                return;
            }
            JsonObject root;
            try {
                root = JsonSupport.parseObject(body);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 Wikidata 实体失败: " + schedulerKey, e);
                callback.onResult(null, false);
                return;
            }
            callback.onResult(root, true);
        });
    }

    /** 从 wbsearchentities 响应提取去重且保持顺序的 Q 编号。 */
    static List<String> parseSearchIds(JsonObject root) {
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

    /** 按语言顺序取首个非空标签；labels 缺失时返回空串。 */
    static String pickLabel(JsonObject labels, String[] languageOrder) {
        if (labels == null || languageOrder == null) return "";
        for (String lang : languageOrder) {
            if (lang == null) continue;
            JsonObject entry = JsonSupport.obj(labels, lang);
            String value = JsonSupport.str(entry, "value");
            if (!value.isEmpty()) return value;
        }
        return "";
    }
}
