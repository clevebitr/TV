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

/** TVmaze 搜索与 externals.imdb 端点构造及基础解析。 */
final class TvMazeApi {

    static final String ID = "tvmaze";
    static final String BASE = "https://api.tvmaze.com";

    private static final String TAG = "TvMazeApi";

    private TvMazeApi() {
    }

    /** 搜索剧集条目：area 优先取电视台国家，其次网络平台国家，口径与 Provider 详情一致。 */
    static final class ShowItem {

        final String id;
        final String name;
        final int year;
        final String area;

        ShowItem(String id, String name, int year, String area) {
            this.id = id;
            this.name = name;
            this.year = year;
            this.area = area;
        }
    }

    interface SearchCallback {
        void onResult(List<ShowItem> items, boolean ok);
    }

    interface ImdbCallback {
        void onResult(String imdbId, boolean ok);
    }

    /** 搜索剧集：请求保持无额外 UA、Accept JSON 与 q 参数。 */
    static void searchShows(String keyword, String schedulerKey, RequestScheduler.Priority priority, SearchCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/search/shows");
        if (base == null) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("q", keyword).build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            List<ShowItem> items;
            try {
                items = parseShows(body);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 TVmaze 搜索失败: " + schedulerKey, e);
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            callback.onResult(items, true);
        });
    }

    /** 请求剧集详情并取 externals.imdb；HTTP/解析失败 ok=false，成功但无编号为空串 ok=true。 */
    static void showExternalImdb(String showId, String schedulerKey, RequestScheduler.Priority priority, ImdbCallback callback) {
        HttpUrl base = HttpUrl.parse(BASE + "/shows/" + showId);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        Request request = new Request.Builder().url(base).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            String imdbId;
            try {
                JsonObject root = JsonSupport.parseObject(body);
                if (root == null) {
                    callback.onResult("", false);
                    return;
                }
                imdbId = imdbId(root);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 TVmaze 外部编号失败: " + schedulerKey, e);
                callback.onResult("", false);
                return;
            }
            callback.onResult(imdbId, true);
        });
    }

    /** 剧集详情里的 externals.imdb，供 Provider 详情与 IMDb 解析复用。 */
    static String imdbId(JsonObject show) {
        JsonObject externals = JsonSupport.obj(show, "externals");
        return MetadataUtil.normalizeImdbId(JsonSupport.str(externals, "imdb"));
    }

    /** 剧集国家/地区：network 优先，缺失回退 webChannel；名称优先，缺失回退代码。 */
    static String area(JsonObject show) {
        JsonObject network = JsonSupport.obj(show, "network");
        if (network == null) network = JsonSupport.obj(show, "webChannel");
        JsonObject country = JsonSupport.obj(network, "country");
        String name = JsonSupport.str(country, "name");
        if (!name.isEmpty()) return TitleMatcher.countryName(name);
        String code = JsonSupport.str(country, "code");
        return code.isEmpty() ? "" : TitleMatcher.countryName(code);
    }

    private static List<ShowItem> parseShows(String body) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return Collections.emptyList();
        List<ShowItem> items = new ArrayList<>();
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject show = JsonSupport.obj(element.getAsJsonObject(), "show");
            if (show == null) continue;
            String id = JsonSupport.str(show, "id");
            String name = JsonSupport.str(show, "name");
            if (id.isEmpty() || name.isEmpty()) continue;
            int year = TitleMatcher.parseYear(JsonSupport.str(show, "premiered"));
            items.add(new ShowItem(id, name, year, area(show)));
        }
        return items;
    }
}
