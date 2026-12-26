package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.HttpUrl;
import okhttp3.Request;

/** 中英译名解析：豆瓣为主，Wikidata 与 TMDB 兜底，结果缓存在本地。 */
public final class TitleDictionary {

    /** 回调在后台线程执行，调用方需自行切回主线程。 */
    public interface Callback {
        void onResult(String englishTitle);
    }

    /** 单个数据源的解析结果：ok 为 false 表示请求失败或未配置，不能据此写空结果负缓存。 */
    private interface AliasSource {
        void onResult(String english, boolean ok);
    }

    private static final String DOUBAN_URL = "https://movie.douban.com/j/subject_suggest";
    private static final String TMDB_URL = "https://api.themoviedb.org/3/search/multi";
    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
    /** 豆瓣条目名与查询标题的最低相似度，避免把衍生剧当成别名。 */
    private static final double DOUBAN_ALIAS_THRESHOLD = 0.9;
    /** 译名链整体超时，避免某个源不可达拖慢搜索。 */
    private static final long RESOLVE_TIMEOUT_MS = 2500L;
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "title-dictionary");
        thread.setDaemon(true);
        return thread;
    });

    private TitleDictionary() {
    }

    public static void resolve(String title, Callback callback) {
        resolve(title, RequestScheduler.Priority.MANUAL, callback);
    }

    static void resolve(String title, RequestScheduler.Priority priority, Callback callback) {
        String keyword = title == null ? "" : title.trim();
        if (keyword.isEmpty() || !containsCjk(keyword)) {
            if (callback != null) callback.onResult("");
            return;
        }
        AtomicBoolean finished = new AtomicBoolean();
        AtomicReference<ScheduledFuture<?>> timeout = new AtomicReference<>();
        // 只回调一次：真实结果到达时取消兜底定时，兜底先触发时丢弃迟到结果
        Callback once = english -> {
            if (!finished.compareAndSet(false, true)) return;
            ScheduledFuture<?> pending = timeout.get();
            if (pending != null) pending.cancel(false);
            if (callback != null) callback.onResult(english == null ? "" : english);
        };
        timeout.set(TIMER.schedule(() -> once.onResult(""), RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        // 缓存查询与整条解析链都在后台线程执行，调用线程（含主线程）不做任何 I/O
        TIMER.execute(() -> {
            try {
                start(keyword, priority, once);
            } catch (Throwable ignored) {
                once.onResult("");
            }
        });
    }

    private static void start(String keyword, RequestScheduler.Priority priority, Callback callback) {
        String cached = MetadataCache.getAlias(keyword);
        if (cached != null) {
            callback.onResult(cached);
            return;
        }
        // 查询时去掉「第X季」等季号后缀，豆瓣与 Wikidata 才能命中整剧条目
        String search = TitleMatcher.searchTitle(keyword);
        String target = search.isEmpty() ? keyword : search;
        resolveDouban(target, priority, (english, doubanOk) -> {
            if (!english.isEmpty()) {
                cache(keyword, english, callback);
                return;
            }
            WikidataTitle.resolve(target, priority, (wikidata, wikidataOk) -> {
                if (!wikidata.isEmpty()) {
                    cache(keyword, wikidata, callback);
                    return;
                }
                resolveTmdb(target, priority, (tmdb, tmdbOk) -> {
                    if (!tmdb.isEmpty()) {
                        cache(keyword, tmdb, callback);
                        return;
                    }
                    // 只有确实走完解析链且各源 HTTP 成功、确实无译名时才写空结果负缓存；
                    // 请求失败或未配置 TMDB Key 都不写，避免把网络问题按失败结果缓存 6 小时
                    if (doubanOk && wikidataOk && tmdbOk) {
                        try {
                            MetadataCache.putAlias(keyword, "");
                        } catch (Throwable ignored) {
                        }
                    }
                    callback.onResult("");
                });
            });
        });
    }

    private static void cache(String keyword, String english, Callback callback) {
        String value = english == null ? "" : english.trim();
        try {
            MetadataCache.putAlias(keyword, value);
        } catch (Throwable ignored) {
        }
        callback.onResult(value);
    }

    private static void resolveDouban(String keyword, RequestScheduler.Priority priority, AliasSource source) {
        HttpUrl base = HttpUrl.parse(DOUBAN_URL);
        if (base == null) {
            source.onResult("", false);
            return;
        }
        HttpUrl url = base.newBuilder().addQueryParameter("q", keyword).build();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://movie.douban.com/")
                .header("Accept", "application/json")
                .build();
        RequestScheduler.get().enqueue("douban", "alias:" + keyword, priority, request, (body, failed) -> {
            if (failed || body == null) {
                source.onResult("", false);
                return;
            }
            try {
                source.onResult(pickDoubanAlias(keyword, body), true);
            } catch (Throwable ignored) {
                source.onResult("", false);
            }
        });
    }

    /** 只接受与查询标题高度一致的豆瓣条目，取其 sub_title 作为英文原名。 */
    private static String pickDoubanAlias(String keyword, String body) {
        JsonArray root = JsonSupport.parseArray(body);
        if (root == null) return "";
        String normalized = TitleMatcher.normalize(keyword);
        String bestAlias = "";
        double bestScore = DOUBAN_ALIAS_THRESHOLD;
        for (JsonElement element : root) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String alias = JsonSupport.str(item, "sub_title");
            if (alias.isEmpty() || !hasAliasScript(alias)) continue;
            double score = TitleMatcher.similarity(normalized, TitleMatcher.normalize(JsonSupport.str(item, "title")));
            if (score < bestScore) continue;
            bestScore = score;
            bestAlias = alias;
        }
        return bestAlias;
    }

    private static void resolveTmdb(String keyword, RequestScheduler.Priority priority, AliasSource source) {
        String apiKey = MediaMetadataSetting.getTmdbKey();
        if (apiKey.isEmpty()) {
            source.onResult("", false);
            return;
        }
        HttpUrl base = HttpUrl.parse(TMDB_URL);
        if (base == null) {
            source.onResult("", false);
            return;
        }
        HttpUrl url = base.newBuilder()
                .addQueryParameter("api_key", apiKey)
                .addQueryParameter("language", "zh-CN")
                .addQueryParameter("query", keyword)
                .build();
        Request request = new Request.Builder().url(url).header("Accept", "application/json").build();
        RequestScheduler.get().enqueue("tmdb", "alias:" + keyword, priority, request, (body, failed) -> {
            if (failed || body == null) {
                source.onResult("", false);
                return;
            }
            try {
                source.onResult(pickTmdbAlias(body), true);
            } catch (Throwable ignored) {
                source.onResult("", false);
            }
        });
    }

    private static String pickTmdbAlias(String body) {
        JsonObject root = JsonSupport.parseObject(body);
        JsonArray results = JsonSupport.arr(root, "results");
        if (results == null) return "";
        for (JsonElement element : results) {
            if (element == null || !element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String type = JsonSupport.str(item, "media_type");
            if (!"movie".equals(type) && !"tv".equals(type)) continue;
            String alias = "tv".equals(type) ? JsonSupport.str(item, "original_name") : JsonSupport.str(item, "original_title");
            if (!alias.isEmpty() && hasAliasScript(alias)) return alias;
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

    /** 别名需包含拉丁、韩文、假名、西里尔等可检索文字，纯中文译名不当作别名。 */
    private static boolean hasAliasScript(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
            if (c >= 0xAC00 && c <= 0xD7A3) return true;
            if (c >= 0x1100 && c <= 0x11FF) return true;
            if (c >= 0x3040 && c <= 0x30FF) return true;
            if (c >= 0x0400 && c <= 0x04FF) return true;
            if (c >= 0x0370 && c <= 0x03FF) return true;
            if (c >= 0x0E00 && c <= 0x0E7F) return true;
        }
        return false;
    }

    private static boolean hasLatin(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
        }
        return false;
    }
}
