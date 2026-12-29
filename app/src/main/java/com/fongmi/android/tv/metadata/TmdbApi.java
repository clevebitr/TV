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

/** TMDB v3 搜索与 external_ids 端点构造及基础解析。 */
final class TmdbApi {

    static final String ID = "tmdb";
    static final String BASE = "https://api.themoviedb.org/3";

    private static final String TAG = "TmdbApi";

    private TmdbApi() {
    }

    /** 搜索条目：字段已按 media_type 取电影/剧集口径，year/area 为派生值。 */
    static final class SearchItem {

        final String id;
        final String mediaType;
        final String title;
        final String originalTitle;
        final int year;
        final String area;
        /** 通过 IMDb 直查命中的编号；普通标题搜索为空串。 */
        final String imdbId;

        SearchItem(String id, String mediaType, String title, String originalTitle, int year, String area) {
            this(id, mediaType, title, originalTitle, year, area, "");
        }

        SearchItem(String id, String mediaType, String title, String originalTitle, int year, String area, String imdbId) {
            this.id = id;
            this.mediaType = mediaType;
            this.title = title;
            this.originalTitle = originalTitle;
            this.year = year;
            this.area = area;
            this.imdbId = imdbId == null ? "" : imdbId;
        }
    }

    interface SearchCallback {
        void onResult(List<SearchItem> items, boolean ok);
    }

    interface ImdbCallback {
        void onResult(String imdbId, boolean ok);
    }

    /** 搜索 movie/tv/multi：缺 Key 或 URL/请求解析失败时 ok=false。 */
    static void search(String searchType, String keyword, String apiKey, String schedulerKey, RequestScheduler.Priority priority, SearchCallback callback) {
        if (apiKey == null || apiKey.isEmpty()) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl base = HttpUrl.parse(BASE + "/search/" + searchType);
        if (base == null) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("query", keyword)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            List<SearchItem> items;
            try {
                items = parseSearch(searchType, body);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 TMDB 搜索失败: " + schedulerKey, e);
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            callback.onResult(items, true);
        });
    }

    /** 通过 IMDb 编号直查 TMDB 条目：解析 movie_results 与 tv_results，命中项携带 imdbId。 */
    static void findByImdb(String imdbId, String apiKey, String schedulerKey, RequestScheduler.Priority priority, SearchCallback callback) {
        if (apiKey == null || apiKey.isEmpty() || imdbId == null || imdbId.isEmpty()) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl base = HttpUrl.parse(BASE + "/find/" + imdbId);
        if (base == null) {
            callback.onResult(Collections.emptyList(), false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("external_source", "imdb_id")
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(ID, schedulerKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult(Collections.emptyList(), false);
                return;
            }
            try {
                callback.onResult(parseFindResults(body, imdbId), true);
            } catch (Exception e) {
                AppLog.w(TAG, "解析 TMDB IMDb 直查失败: " + schedulerKey, e);
                callback.onResult(Collections.emptyList(), false);
            }
        });
    }

    private static List<SearchItem> parseFindResults(String body, String imdbId) {
        JsonObject root = JsonSupport.parseObject(body);
        if (root == null) return Collections.emptyList();
        List<SearchItem> items = new ArrayList<>();
        appendFindItems(items, JsonSupport.arr(root, "movie_results"), "movie", imdbId);
        appendFindItems(items, JsonSupport.arr(root, "tv_results"), "tv", imdbId);
        return items;
    }

    private static void appendFindItems(List<SearchItem> items, JsonArray array, String mediaType, String imdbId) {
        if (array == null) return;
        boolean tv = "tv".equals(mediaType);
        for (JsonElement element : array) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            if (id.isEmpty()) continue;
            String title = tv ? JsonSupport.str(item, "name") : JsonSupport.str(item, "title");
            String originalTitle = tv ? JsonSupport.str(item, "original_name") : JsonSupport.str(item, "original_title");
            String date = tv ? JsonSupport.str(item, "first_air_date") : JsonSupport.str(item, "release_date");
            String area = "";
            JsonArray countries = JsonSupport.arr(item, "origin_country");
            if (countries != null && countries.size() > 0) {
                String code = countries.get(0).isJsonNull() ? "" : countries.get(0).getAsString();
                area = TitleMatcher.countryName(code);
            }
            items.add(new SearchItem(id, mediaType, title, originalTitle, TitleMatcher.parseYear(date), area, imdbId));
        }
    }

    /** 请求条目详情 external_ids 并取 IMDb 编号；HTTP/解析失败 ok=false，成功但无编号为空串 ok=true。 */
    static void externalImdbId(String type, String externalId, String apiKey, String schedulerKey, RequestScheduler.Priority priority, ImdbCallback callback) {
        if (apiKey == null || apiKey.isEmpty()) {
            callback.onResult("", false);
            return;
        }
        HttpUrl base = HttpUrl.parse(BASE + "/" + type + "/" + externalId);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("append_to_response", "external_ids")
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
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
                imdbId = MetadataUtil.normalizeImdbId(JsonSupport.str(JsonSupport.obj(root, "external_ids"), "imdb_id"));
                if (imdbId.isEmpty()) imdbId = MetadataUtil.normalizeImdbId(JsonSupport.str(root, "imdb_id"));
            } catch (Exception e) {
                AppLog.w(TAG, "解析 TMDB 外部编号失败: " + schedulerKey, e);
                callback.onResult("", false);
                return;
            }
            callback.onResult(imdbId, true);
        });
    }

    /** 详情响应里的 external_ids.imdb_id，字段口径与 Provider 详情解析保持一致。 */
    static String imdbId(JsonObject detail) {
        JsonObject externalIds = JsonSupport.obj(detail, "external_ids");
        return MetadataUtil.normalizeImdbId(JsonSupport.str(externalIds, "imdb_id"));
    }

    private static List<SearchItem> parseSearch(String searchType, String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray results = JsonSupport.arr(root, "results");
        if (results == null) return Collections.emptyList();
        List<SearchItem> items = new ArrayList<>();
        for (JsonElement element : results) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String mediaType = JsonSupport.str(item, "media_type");
            if (mediaType.isEmpty()) mediaType = "tv".equals(searchType) || "movie".equals(searchType) ? searchType : "";
            if (!"tv".equals(mediaType) && !"movie".equals(mediaType)) continue;
            boolean tv = "tv".equals(mediaType);
            String id = JsonSupport.str(item, "id");
            String title = tv ? JsonSupport.str(item, "name") : JsonSupport.str(item, "title");
            String originalTitle = tv ? JsonSupport.str(item, "original_name") : JsonSupport.str(item, "original_title");
            String date = tv ? JsonSupport.str(item, "first_air_date") : JsonSupport.str(item, "release_date");
            int year = TitleMatcher.parseYear(date);
            String area = "";
            JsonArray countries = JsonSupport.arr(item, "origin_country");
            if (countries != null && countries.size() > 0) {
                String code = countries.get(0).isJsonNull() ? "" : countries.get(0).getAsString();
                area = TitleMatcher.countryName(code);
            }
            items.add(new SearchItem(id, mediaType, title, originalTitle, year, area));
        }
        return items;
    }
}
