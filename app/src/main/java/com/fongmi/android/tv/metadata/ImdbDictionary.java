package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.fongmi.android.tv.BuildConfig;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;
import okhttp3.Request;

/**
 * IMDb 编号解析：标题/备注/站点编号内嵌 tt 编号 → OMDb 搜索 → TMDB → TVmaze → Wikidata P345 → 豆瓣；
 * 结果缓存到本地，供需要 IMDb 编号的 fetcher 复用，任一来源详情解析到编号也会回写缓存。
 */
final class ImdbDictionary {

    interface Callback {
        void onResult(String imdbId, boolean failed);
    }

    private interface LookupCallback {
        void onResult(String imdbId, boolean ok);
    }

    private static final String TAG = "ImdbDictionary";
    private static final String OMDB_BASE = "https://www.omdbapi.com/";
    private static final String WIKIDATA_API = "https://www.wikidata.org/w/api.php";
    private static final String TMDB_API = "https://api.themoviedb.org/3/";
    private static final String TVMAZE_API = "https://api.tvmaze.com";
    private static final String DOUBAN_SUGGEST = "https://movie.douban.com/j/subject_suggest";
    private static final String DOUBAN_SUBJECT = "https://movie.douban.com/subject/";
    private static final String USER_AGENT = "clevebitr/TV/" + BuildConfig.VERSION_NAME + " (Android) (https://github.com/clevebitr/TV)";
    private static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36";
    private static final Pattern IMDB_PATTERN = Pattern.compile("(?i)(?<![a-z0-9])tt\\d{6,10}(?![a-z0-9])");
    private static final Pattern IMDB_EXACT = Pattern.compile("(?i)^tt\\d{6,10}$");
    /** 豆瓣/中文标题与候选标题的最低匹配分，低于该值不采用，避免误写 IMDb 编号。 */
    private static final double LOOKUP_THRESHOLD = 72.0;

    private static final int MEMORY_MAX = 256;
    private static final Object LOCK = new Object();
    private static final Map<String, List<Callback>> IN_FLIGHT = new HashMap<>();
    private static final Map<String, String> MEMORY = new LinkedHashMap<>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MEMORY_MAX;
        }
    };
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "imdb-dictionary");
        thread.setDaemon(true);
        return thread;
    });

    private ImdbDictionary() {
    }

    /** 从标题、备注或站点编号中提取内嵌的 IMDb 编号。 */
    static String extract(String... texts) {
        if (texts == null) return "";
        for (String text : texts) {
            if (text == null || text.isEmpty()) continue;
            Matcher matcher = IMDB_PATTERN.matcher(text);
            if (matcher.find()) return matcher.group().toLowerCase(Locale.ROOT);
        }
        return "";
    }

    /** 校验并归一化 IMDb 编号，非法值返回空串。 */
    static String normalizeId(String value) {
        if (value == null) return "";
        String id = value.trim().toLowerCase(Locale.ROOT);
        return IMDB_EXACT.matcher(id).matches() ? id : "";
    }

    /** 清空进程内 IMDb 解析记忆，供清空缓存后重新解析。 */
    static void clearMemory() {
        synchronized (LOCK) {
            MEMORY.clear();
        }
    }

    /** 回写详情里拿到的 IMDb 编号，供后续页面与 fetcher 复用；同一键重复写入只保留首次。 */
    static void remember(String title, int year, String imdbId) {
        String id = normalizeId(imdbId);
        if (id.isEmpty()) return;
        String key = MetadataCache.imdbKey(title, year);
        if (key == null) return;
        synchronized (LOCK) {
            if (id.equals(MEMORY.get(key))) return;
            MEMORY.put(key, id);
        }
        try {
            MetadataCache.putImdbId(title, year, id);
        } catch (Exception e) {
            Log.w(TAG, "写入 IMDb 缓存失败: " + key, e);
        }
    }

    static void resolve(String title, String english, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        resolve(title, english, year, mediaType, "", priority, callback);
    }

    static void resolve(String title, String english, int year, String mediaType, String directId, RequestScheduler.Priority priority, Callback callback) {
        if (callback == null) return;
        String direct = normalizeId(directId);
        if (direct.isEmpty()) direct = extract(title, english);
        if (!direct.isEmpty()) {
            callback.onResult(direct, false);
            return;
        }
        String cleanTitle = title == null ? "" : title.trim();
        String key = MetadataCache.imdbKey(cleanTitle, year);
        if (key == null) {
            callback.onResult("", false);
            return;
        }
        synchronized (LOCK) {
            List<Callback> pending = IN_FLIGHT.get(key);
            if (pending != null) {
                pending.add(callback);
                return;
            }
            pending = new ArrayList<>();
            pending.add(callback);
            IN_FLIGHT.put(key, pending);
        }
        EXECUTOR.execute(() -> start(cleanTitle, english, year, mediaType, priority, key));
    }

    private static void start(String title, String english, int year, String mediaType, RequestScheduler.Priority priority, String key) {
        try {
            String memory = memoryGet(key);
            if (memory != null) {
                finish(key, memory, false);
                return;
            }
            String cached = MetadataCache.getImdbId(title, year);
            if (cached != null) {
                memoryPut(key, cached);
                finish(key, cached, false);
                return;
            }
            String preferred = english == null ? "" : english.trim();
            String keyword = preferred.isEmpty() ? (TitleMatcher.searchTitle(title).isEmpty() ? title : TitleMatcher.searchTitle(title)) : preferred;
            if (!keyword.isEmpty() && containsCjk(keyword)) {
                TitleDictionary.resolve(keyword, priority, resolved -> {
                    String searchKeyword = resolved == null || resolved.isEmpty() ? keyword : resolved;
                    resolveNetwork(key, title, searchKeyword, year, mediaType, priority);
                });
                return;
            }
            resolveNetwork(key, title, keyword, year, mediaType, priority);
        } catch (Exception e) {
            Log.w(TAG, "解析 IMDb 编号任务异常: " + key, e);
            finish(key, "", true);
        }
    }

    private static void resolveNetwork(String key, String title, String keyword, int year, String mediaType, RequestScheduler.Priority priority) {
        if (keyword == null || keyword.isEmpty()) {
            finish(key, "", true);
            return;
        }
        java.util.concurrent.atomic.AtomicBoolean anyFailed = new java.util.concurrent.atomic.AtomicBoolean(false);
        // 快且便宜的来源优先，豆瓣页面抓取放最后，避免再因为两个 0.5 req/s 请求拖慢整条资料链
        lookupOmdbSearch(keyword, year, mediaType, priority, (omdbId, omdbOk) -> {
            if (!omdbOk) anyFailed.set(true);
            if (!omdbId.isEmpty()) {
                cacheAndFinish(key, title, year, omdbId, false);
                return;
            }
            lookupTmdb(keyword, year, mediaType, priority, (tmdbId, tmdbOk) -> {
                if (!tmdbOk) anyFailed.set(true);
                if (!tmdbId.isEmpty()) {
                    cacheAndFinish(key, title, year, tmdbId, false);
                    return;
                }
                lookupTvmaze(keyword, year, mediaType, priority, (tvmazeId, tvmazeOk) -> {
                    if (!tvmazeOk) anyFailed.set(true);
                    if (!tvmazeId.isEmpty()) {
                        cacheAndFinish(key, title, year, tvmazeId, false);
                        return;
                    }
                    lookupWikidata(keyword, priority, (wikiId, wikiOk) -> {
                        if (!wikiOk) anyFailed.set(true);
                        if (!wikiId.isEmpty()) {
                            cacheAndFinish(key, title, year, wikiId, false);
                            return;
                        }
                        lookupDouban(title, keyword, year, mediaType, priority, (doubanId, doubanOk) -> {
                            if (!doubanOk) anyFailed.set(true);
                            if (!doubanId.isEmpty()) {
                                cacheAndFinish(key, title, year, doubanId, false);
                                return;
                            }
                            if (!anyFailed.get()) cacheAndFinish(key, title, year, "", false);
                            else finish(key, "", true);
                        });
                    });
                });
            });
        });
    }

    private static void cacheAndFinish(String key, String title, int year, String imdbId, boolean failed) {
        if (!failed) {
            try {
                if (imdbId == null || imdbId.isEmpty()) {
                    memoryPut(key, "");
                    MetadataCache.putImdbId(title, year, "");
                } else {
                    remember(title, year, imdbId);
                }
            } catch (Exception e) {
                Log.w(TAG, "缓存 IMDb 编号失败: " + key, e);
            }
        }
        finish(key, imdbId, failed);
    }

    private static void finish(String key, String imdbId, boolean failed) {
        List<Callback> callbacks;
        synchronized (LOCK) {
            callbacks = IN_FLIGHT.remove(key);
        }
        if (callbacks == null) return;
        String value = imdbId == null ? "" : imdbId;
        for (Callback callback : callbacks) {
            try {
                callback.onResult(value, failed);
            } catch (Exception e) {
                Log.w(TAG, "IMDb 回调执行异常: " + key, e);
            }
        }
    }

    private static String memoryGet(String key) {
        synchronized (LOCK) {
            return MEMORY.containsKey(key) ? MEMORY.get(key) : null;
        }
    }

    private static void memoryPut(String key, String value) {
        if (key == null) return;
        synchronized (LOCK) {
            MEMORY.put(key, value == null ? "" : value);
        }
    }

    /** 豆瓣：先按条目建议接口定位 subject，再从条目页读取「IMDb: ttXXXX」；失败安静回落后续来源。 */
    private static void lookupDouban(String title, String keyword, int year, String mediaType, RequestScheduler.Priority priority, LookupCallback callback) {
        if (!MediaMetadataSetting.isDoubanEnabled()) {
            callback.onResult("", true);
            return;
        }
        String query = containsCjk(title) ? TitleMatcher.searchTitle(title) : keyword;
        if (query == null || query.trim().isEmpty()) query = keyword;
        if (query == null || query.trim().isEmpty()) {
            callback.onResult("", true);
            return;
        }
        HttpUrl base = HttpUrl.parse(DOUBAN_SUGGEST);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("q", query).build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", DoubanProvider.MOBILE_UA)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "application/json")
                .build();
        String searchKey = "imdb-suggest:" + TitleMatcher.normalize(query);
        String finalQuery = query;
        RequestScheduler.get().enqueue(DoubanProvider.ID, searchKey, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                String subjectId = pickDoubanSubject(body, finalQuery, year, mediaType);
                if (subjectId.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                fetchDoubanSubjectPage(subjectId, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析豆瓣 IMDb 候选失败: " + finalQuery, e);
                callback.onResult("", false);
            }
        });
    }

    private static String pickDoubanSubject(String body, String keyword, int year, String mediaType) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return "";
        String normalized = TitleMatcher.normalize(keyword);
        String bestId = "";
        double bestScore = LOOKUP_THRESHOLD;
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = JsonSupport.str(item, "id");
            String title = JsonSupport.str(item, "title");
            String subTitle = JsonSupport.str(item, "sub_title");
            String type = JsonSupport.str(item, "type").toLowerCase(Locale.ROOT);
            if (id.isEmpty() || title.isEmpty() || (!type.equals("movie") && !type.equals("tv"))) continue;
            double similarity = TitleMatcher.similarity(normalized, TitleMatcher.normalize(title));
            if (!subTitle.isEmpty()) similarity = Math.max(similarity, TitleMatcher.similarity(normalized, TitleMatcher.normalize(subTitle)));
            double score = similarity * 100.0;
            if (mediaType != null && !mediaType.isEmpty()) score += type.equals(mediaType) ? 6 : -6;
            int candidateYear = TitleMatcher.parseYear(JsonSupport.str(item, "year"));
            if (year > 0 && candidateYear > 0) {
                int diff = Math.abs(year - candidateYear);
                if (diff == 0) score += 8;
                else if (diff == 1) score += 2;
                else score -= Math.min(42, (diff - 1) * 7);
            }
            if (score <= bestScore) continue;
            bestScore = score;
            bestId = id;
        }
        return bestId;
    }

    private static void fetchDoubanSubjectPage(String subjectId, RequestScheduler.Priority priority, LookupCallback callback) {
        if (!subjectId.matches("\\d+")) {
            callback.onResult("", true);
            return;
        }
        HttpUrl base = HttpUrl.parse(DOUBAN_SUBJECT + subjectId + "/");
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        Request request = new Request.Builder()
                .url(base)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build();
        RequestScheduler.get().enqueue(DoubanProvider.ID, "imdb-page:" + subjectId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                callback.onResult(extractImdbFromPage(body), true);
            } catch (Exception e) {
                Log.w(TAG, "解析豆瓣条目页 IMDb 失败: " + subjectId, e);
                callback.onResult("", false);
            }
        });
    }

    private static String extractImdbFromPage(String body) {
        if (body == null || body.isEmpty()) return "";
        int index = body.toLowerCase(Locale.ROOT).indexOf("imdb");
        if (index >= 0) {
            int end = Math.min(body.length(), index + 400);
            String near = extract(body.substring(index, end));
            if (!near.isEmpty()) return near;
        }
        return extract(body);
    }

    /** TMDB：搜索条目后请求详情 external_ids.imdb_id。 */
    private static void lookupTmdb(String keyword, int year, String mediaType, RequestScheduler.Priority priority, LookupCallback callback) {
        String apiKey = MediaMetadataSetting.getTmdbKey();
        if (!MediaMetadataSetting.isTmdbEnabled() || apiKey.isEmpty()) {
            callback.onResult("", true);
            return;
        }
        String type = "tv".equals(mediaType) ? "tv" : ("movie".equals(mediaType) ? "movie" : "multi");
        HttpUrl base = HttpUrl.parse(TMDB_API + "search/" + type);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("query", keyword)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(TmdbProvider.ID, "imdb-search:" + type + ":" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                TmdbHit hit = pickTmdbHit(body, keyword, year, mediaType);
                if (hit == null) {
                    callback.onResult("", true);
                    return;
                }
                fetchTmdbExternalIds(apiKey, hit, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析 TMDB IMDb 候选失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static void fetchTmdbExternalIds(String apiKey, TmdbHit hit, RequestScheduler.Priority priority, LookupCallback callback) {
        HttpUrl base = HttpUrl.parse(TMDB_API + hit.type + "/" + hit.id);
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
        RequestScheduler.get().enqueue(TmdbProvider.ID, "imdb-detail:" + hit.type + ":" + hit.id, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                JsonObject root = JsonSupport.parseObject(body);
                if (root == null) {
                    callback.onResult("", false);
                    return;
                }
                JsonObject externalIds = JsonSupport.obj(root, "external_ids");
                String imdbId = normalizeId(JsonSupport.str(externalIds, "imdb_id"));
                if (imdbId.isEmpty()) imdbId = normalizeId(JsonSupport.str(root, "imdb_id"));
                callback.onResult(imdbId, true);
            } catch (Exception e) {
                Log.w(TAG, "解析 TMDB 外部编号失败: " + hit.type + ":" + hit.id, e);
                callback.onResult("", false);
            }
        });
    }

    private static TmdbHit pickTmdbHit(String body, String keyword, int year, String mediaType) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray results = JsonSupport.arr(root, "results");
        if (results == null) return null;
        String normalized = TitleMatcher.normalize(keyword);
        TmdbHit best = null;
        double bestScore = TitleMatcher.MATCH_THRESHOLD;
        for (JsonElement element : results) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String itemType = JsonSupport.str(item, "media_type");
            if (itemType.isEmpty()) itemType = "tv".equals(mediaType) || "movie".equals(mediaType) ? mediaType : "";
            if (!"tv".equals(itemType) && !"movie".equals(itemType)) continue;
            String id = JsonSupport.str(item, "id");
            if (id.isEmpty()) continue;
            String title = "tv".equals(itemType) ? JsonSupport.str(item, "name") : JsonSupport.str(item, "title");
            String original = "tv".equals(itemType) ? JsonSupport.str(item, "original_name") : JsonSupport.str(item, "original_title");
            double similarity = TitleMatcher.similarity(normalized, TitleMatcher.normalize(title));
            if (!original.isEmpty()) similarity = Math.max(similarity, TitleMatcher.similarity(normalized, TitleMatcher.normalize(original)));
            double score = similarity * 100.0;
            if (mediaType != null && !mediaType.isEmpty()) score += itemType.equals(mediaType) ? 6 : -6;
            String date = "tv".equals(itemType) ? JsonSupport.str(item, "first_air_date") : JsonSupport.str(item, "release_date");
            int candidateYear = TitleMatcher.parseYear(date);
            if (year > 0 && candidateYear > 0) {
                int diff = Math.abs(year - candidateYear);
                if (diff == 0) score += 8;
                else if (diff == 1) score += 2;
                else score -= Math.min(42, (diff - 1) * 7);
            }
            if (score <= bestScore) continue;
            bestScore = score;
            best = new TmdbHit(itemType, id);
        }
        return best;
    }

    /** TVmaze：搜索剧集后请求详情 externals.imdb。 */
    private static void lookupTvmaze(String keyword, int year, String mediaType, RequestScheduler.Priority priority, LookupCallback callback) {
        if (!MediaMetadataSetting.isTvMazeEnabled() || !"tv".equals(mediaType)) {
            callback.onResult("", true);
            return;
        }
        HttpUrl base = HttpUrl.parse(TVMAZE_API + "/search/shows");
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("q", keyword).build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(TvMazeProvider.ID, "imdb-search:" + TitleMatcher.normalize(keyword), priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                String showId = pickTvmazeShowId(body, keyword, year);
                if (showId.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                fetchTvmazeExternal(showId, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析 TVmaze IMDb 候选失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static void fetchTvmazeExternal(String showId, RequestScheduler.Priority priority, LookupCallback callback) {
        HttpUrl base = HttpUrl.parse(TVMAZE_API + "/shows/" + showId);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        Request request = new Request.Builder().url(base).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(TvMazeProvider.ID, "imdb-detail:" + showId, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                JsonObject root = JsonSupport.parseObject(body);
                if (root == null) {
                    callback.onResult("", false);
                    return;
                }
                JsonObject externals = JsonSupport.obj(root, "externals");
                callback.onResult(normalizeId(JsonSupport.str(externals, "imdb")), true);
            } catch (Exception e) {
                Log.w(TAG, "解析 TVmaze 外部编号失败: " + showId, e);
                callback.onResult("", false);
            }
        });
    }

    private static String pickTvmazeShowId(String body, String keyword, int year) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return "";
        String normalized = TitleMatcher.normalize(keyword);
        String bestId = "";
        double bestScore = TitleMatcher.MATCH_THRESHOLD;
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject show = JsonSupport.obj(element.getAsJsonObject(), "show");
            if (show == null) continue;
            String id = JsonSupport.str(show, "id");
            String name = JsonSupport.str(show, "name");
            if (id.isEmpty() || name.isEmpty()) continue;
            double score = TitleMatcher.similarity(normalized, TitleMatcher.normalize(name)) * 100.0;
            int candidateYear = TitleMatcher.parseYear(JsonSupport.str(show, "premiered"));
            if (year > 0 && candidateYear > 0) {
                int diff = Math.abs(year - candidateYear);
                if (diff == 0) score += 8;
                else if (diff == 1) score += 2;
                else score -= Math.min(42, (diff - 1) * 7);
            }
            if (score <= bestScore) continue;
            bestScore = score;
            bestId = id;
        }
        return bestId;
    }

    private static void lookupOmdbSearch(String keyword, int year, String mediaType, RequestScheduler.Priority priority, LookupCallback callback) {
        String apiKey = MediaMetadataSetting.getOmdbKey();
        if (!MediaMetadataSetting.isOmdbEnabled() || apiKey.isEmpty()) {
            callback.onResult("", true);
            return;
        }
        if (!OmdbProvider.acquireRequest(apiKey)) {
            callback.onResult("", false);
            return;
        }
        HttpUrl base = HttpUrl.parse(OMDB_BASE);
        if (base == null) {
            callback.onResult("", false);
            return;
        }
        HttpUrl.Builder builder = base.newBuilder()
                .addQueryParameter("apikey", apiKey)
                .addQueryParameter("s", keyword);
        if ("tv".equals(mediaType)) builder.addQueryParameter("type", "series");
        else if ("movie".equals(mediaType)) builder.addQueryParameter("type", "movie");
        Request request = new Request.Builder().url(builder.build()).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue(OmdbProvider.ID, "imdb-search:" + TitleMatcher.normalize(keyword) + ":" + year + ":" + mediaType, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                JsonObject root = JsonSupport.parseObject(body);
                if (root == null) {
                    callback.onResult("", false);
                    return;
                }
                if (!"True".equalsIgnoreCase(JsonSupport.str(root, "Response"))) {
                    OmdbProvider.noteApiError(apiKey, root);
                    callback.onResult("", !OmdbProvider.isApiError(root));
                    return;
                }
                callback.onResult(pickOmdbId(root, keyword, year, mediaType), true);
            } catch (Exception e) {
                Log.w(TAG, "解析 OMDb IMDb 结果失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static String pickOmdbId(JsonObject root, String keyword, int year, String mediaType) {
        JsonArray search = JsonSupport.arr(root, "Search");
        if (search == null) return "";
        String bestId = "";
        double bestScore = TitleMatcher.MATCH_THRESHOLD;
        String normalizedKeyword = TitleMatcher.normalize(keyword);
        for (JsonElement element : search) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String id = normalizeId(field(item, "imdbID"));
            if (id.isEmpty()) continue;
            String title = field(item, "Title");
            String type = field(item, "Type");
            String candidateType = "series".equalsIgnoreCase(type) ? "tv" : "movie";
            int candidateYear = TitleMatcher.parseYear(field(item, "Year"));
            double score = TitleMatcher.similarity(normalizedKeyword, TitleMatcher.normalize(title)) * 100.0;
            if (mediaType != null && !mediaType.isEmpty()) score += candidateType.equals(mediaType) ? 6 : -6;
            if (year > 0 && candidateYear > 0) {
                int diff = Math.abs(year - candidateYear);
                if (diff == 0) score += 8;
                else if (diff == 1) score += 2;
                else score -= Math.min(42, (diff - 1) * 7);
            }
            if (score <= bestScore) continue;
            bestScore = score;
            bestId = id;
        }
        return bestId;
    }

    private static void lookupWikidata(String keyword, RequestScheduler.Priority priority, LookupCallback callback) {
        if (!MediaMetadataSetting.isWikidataEnabled()) {
            callback.onResult("", true);
            return;
        }
        HttpUrl base = HttpUrl.parse(WIKIDATA_API);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbsearchentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("search", keyword)
                .addQueryParameter("language", containsCjk(keyword) ? "zh" : "en")
                .addQueryParameter("uselang", "zh")
                .addQueryParameter("type", "item")
                .addQueryParameter("limit", "5")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue("wikidata", "imdb-search:" + keyword, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                List<String> ids = parseSearchIds(body);
                if (ids.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                fetchWikidataId(keyword, ids, priority, callback);
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata IMDb 候选失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static void fetchWikidataId(String keyword, List<String> ids, RequestScheduler.Priority priority, LookupCallback callback) {
        HttpUrl base = HttpUrl.parse(WIKIDATA_API);
        if (base == null) {
            callback.onResult("", true);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("action", "wbgetentities")
                .addQueryParameter("format", "json")
                .addQueryParameter("ids", String.join("|", ids))
                .addQueryParameter("props", "claims")
                .build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue("wikidata", "imdb-claims:" + keyword, priority, request, (body, failed) -> {
            if (failed || body == null) {
                callback.onResult("", false);
                return;
            }
            try {
                callback.onResult(parseWikidataId(body, ids), true);
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata IMDb 编号失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static List<String> parseSearchIds(String body) {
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

    private static String parseWikidataId(String body, List<String> ids) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonObject entities = JsonSupport.obj(root, "entities");
        if (entities == null) return "";
        for (String id : ids) {
            JsonObject entity = JsonSupport.obj(entities, id);
            if (entity == null) continue;
            JsonObject claims = JsonSupport.obj(entity, "claims");
            JsonArray property = JsonSupport.arr(claims, "P345");
            if (property == null) continue;
            for (JsonElement element : property) {
                if (element == null || !element.isJsonObject()) continue;
                JsonObject claim = element.getAsJsonObject();
                JsonObject mainsnak = JsonSupport.obj(claim, "mainsnak");
                JsonObject dataValue = JsonSupport.obj(mainsnak, "datavalue");
                if (dataValue == null) continue;
                JsonElement value = dataValue.get("value");
                if (value == null || !value.isJsonPrimitive()) continue;
                String imdbId = normalizeId(value.getAsString());
                if (!imdbId.isEmpty()) return imdbId;
            }
        }
        return "";
    }

    private static String field(JsonObject root, String key) {
        String value = JsonSupport.str(root, key);
        return value.equalsIgnoreCase("N/A") ? "" : value;
    }

    private static boolean containsCjk(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    private static final class TmdbHit {

        final String type;
        final String id;

        TmdbHit(String type, String id) {
            this.type = type;
            this.id = id;
        }
    }
}
