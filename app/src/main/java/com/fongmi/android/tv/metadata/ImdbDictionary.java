package com.fongmi.android.tv.metadata;

import android.util.Log;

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

    /** 清空进程内 IMDb 解析记忆，供清空缓存后重新解析。 */
    static void clearMemory() {
        synchronized (LOCK) {
            MEMORY.clear();
        }
    }

    /** 回写详情里拿到的 IMDb 编号，供后续页面与 fetcher 复用；同一键重复写入只保留首次。 */
    static void remember(String title, int year, String imdbId) {
        String id = MetadataUtil.normalizeImdbId(imdbId);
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
        String direct = MetadataUtil.normalizeImdbId(directId);
        if (direct.isEmpty()) direct = MetadataUtil.extractImdbId(title, english);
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
            if (!keyword.isEmpty() && TitleMatcher.containsCjk(keyword)) {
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
        String query = TitleMatcher.containsCjk(title) ? TitleMatcher.searchTitle(title) : keyword;
        if (query == null || query.trim().isEmpty()) query = keyword;
        if (query == null || query.trim().isEmpty()) {
            callback.onResult("", true);
            return;
        }
        String searchKey = "imdb-suggest:" + TitleMatcher.normalize(query);
        String finalQuery = query;
        DoubanApi.suggest(finalQuery, searchKey, priority, (items, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                String subjectId = pickDoubanSubject(items, finalQuery, year, mediaType);
                if (subjectId.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                DoubanApi.subjectImdb(subjectId, "imdb-page:" + subjectId, priority, (imdbId, imdbOk) -> callback.onResult(imdbId, imdbOk));
            } catch (Exception e) {
                Log.w(TAG, "解析豆瓣 IMDb 候选失败: " + finalQuery, e);
                callback.onResult("", false);
            }
        });
    }

    private static String pickDoubanSubject(List<DoubanApi.SuggestItem> items, String keyword, int year, String mediaType) {
        String normalized = TitleMatcher.normalize(keyword);
        String bestId = "";
        double bestScore = LOOKUP_THRESHOLD;
        for (DoubanApi.SuggestItem item : items) {
            String id = item.id;
            String title = item.title;
            String subTitle = item.subTitle;
            String type = item.type.toLowerCase(Locale.ROOT);
            if (id.isEmpty() || title.isEmpty() || (!type.equals("movie") && !type.equals("tv"))) continue;
            int candidateYear = TitleMatcher.parseYear(item.year);
            double score = TitleMatcher.lookupScore(normalized, title, subTitle, candidateYear, type, mediaType, year);
            if (score <= bestScore) continue;
            bestScore = score;
            bestId = id;
        }
        return bestId;
    }

    /** TMDB：搜索条目后请求详情 external_ids.imdb_id。 */
    private static void lookupTmdb(String keyword, int year, String mediaType, RequestScheduler.Priority priority, LookupCallback callback) {
        String apiKey = MediaMetadataSetting.getTmdbKey();
        if (!MediaMetadataSetting.isTmdbEnabled() || apiKey.isEmpty()) {
            callback.onResult("", true);
            return;
        }
        String type = "tv".equals(mediaType) ? "tv" : ("movie".equals(mediaType) ? "movie" : "multi");
        String searchKey = "imdb-search:" + type + ":" + TitleMatcher.normalize(keyword);
        TmdbApi.search(type, keyword, apiKey, searchKey, priority, (items, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                TmdbHit hit = pickTmdbHit(items, keyword, year, mediaType);
                if (hit == null) {
                    callback.onResult("", true);
                    return;
                }
                TmdbApi.externalImdbId(hit.type, hit.id, apiKey, "imdb-detail:" + hit.type + ":" + hit.id, priority, (imdbId, imdbOk) -> callback.onResult(imdbId, imdbOk));
            } catch (Exception e) {
                Log.w(TAG, "解析 TMDB IMDb 候选失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static TmdbHit pickTmdbHit(List<TmdbApi.SearchItem> items, String keyword, int year, String mediaType) {
        String normalized = TitleMatcher.normalize(keyword);
        TmdbHit best = null;
        double bestScore = TitleMatcher.MATCH_THRESHOLD;
        for (TmdbApi.SearchItem item : items) {
            if (!"tv".equals(item.mediaType) && !"movie".equals(item.mediaType)) continue;
            if (item.id.isEmpty()) continue;
            double score = TitleMatcher.lookupScore(normalized, item.title, item.originalTitle, item.year, item.mediaType, mediaType, year);
            if (score <= bestScore) continue;
            bestScore = score;
            best = new TmdbHit(item.mediaType, item.id);
        }
        return best;
    }

    /** TVmaze：搜索剧集后请求详情 externals.imdb。 */
    private static void lookupTvmaze(String keyword, int year, String mediaType, RequestScheduler.Priority priority, LookupCallback callback) {
        if (!MediaMetadataSetting.isTvMazeEnabled() || !"tv".equals(mediaType)) {
            callback.onResult("", true);
            return;
        }
        String searchKey = "imdb-search:" + TitleMatcher.normalize(keyword);
        TvMazeApi.searchShows(keyword, searchKey, priority, (shows, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                String showId = pickTvmazeShowId(shows, keyword, year);
                if (showId.isEmpty()) {
                    callback.onResult("", true);
                    return;
                }
                TvMazeApi.showExternalImdb(showId, "imdb-detail:" + showId, priority, (imdbId, imdbOk) -> callback.onResult(imdbId, imdbOk));
            } catch (Exception e) {
                Log.w(TAG, "解析 TVmaze IMDb 候选失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static String pickTvmazeShowId(List<TvMazeApi.ShowItem> shows, String keyword, int year) {
        String normalized = TitleMatcher.normalize(keyword);
        String bestId = "";
        double bestScore = TitleMatcher.MATCH_THRESHOLD;
        for (TvMazeApi.ShowItem show : shows) {
            if (show.id.isEmpty() || show.name.isEmpty()) continue;
            double score = TitleMatcher.lookupScore(normalized, show.name, "", show.year, "", "", year);
            if (score <= bestScore) continue;
            bestScore = score;
            bestId = show.id;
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
            String id = MetadataUtil.normalizeImdbId(field(item, "imdbID"));
            if (id.isEmpty()) continue;
            String title = field(item, "Title");
            String type = field(item, "Type");
            String candidateType = "series".equalsIgnoreCase(type) ? "tv" : "movie";
            int candidateYear = TitleMatcher.parseYear(field(item, "Year"));
            double score = TitleMatcher.lookupScore(normalizedKeyword, title, "", candidateYear, candidateType, mediaType, year);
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
        WikidataApi.searchEntities(keyword, TitleMatcher.containsCjk(keyword) ? "zh" : "en", 5, "imdb-search:" + keyword, priority, (ids, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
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
        WikidataApi.fetchEntities(ids, "claims", null, null, "imdb-claims:" + keyword, priority, (root, ok) -> {
            if (!ok) {
                callback.onResult("", false);
                return;
            }
            try {
                callback.onResult(parseWikidataId(root, ids), true);
            } catch (Exception e) {
                Log.w(TAG, "解析 Wikidata IMDb 编号失败: " + keyword, e);
                callback.onResult("", false);
            }
        });
    }

    private static String parseWikidataId(JsonObject root, List<String> ids) {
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
                String imdbId = MetadataUtil.normalizeImdbId(value.getAsString());
                if (!imdbId.isEmpty()) return imdbId;
            }
        }
        return "";
    }

    private static String field(JsonObject root, String key) {
        String value = JsonSupport.str(root, key);
        return value.equalsIgnoreCase("N/A") ? "" : value;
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
