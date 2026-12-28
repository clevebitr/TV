package com.fongmi.android.tv.metadata;

import android.util.Log;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Task;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 中英译名双向解析：正向中文→外文沿用豆瓣为主、Wikidata 与 TMDB 兜底，反向非汉字→中文按 Wikidata、TMDB、豆瓣顺序，结果按方向缓存在本地。 */
public final class TitleDictionary {

    private static final String TAG = "TitleDictionary";

    /** 回调在后台线程执行，调用方需自行切回主线程。 */
    public interface Callback {
        void onResult(String alias);
    }

    /** 单个数据源的解析结果：ok 为 false 表示请求失败或未配置，不能据此写空结果负缓存。 */
    private interface AliasSource {
        void onResult(String alias, boolean ok);
    }

    private enum Direction {
        FORWARD(MetadataCache.ALIAS_DIRECTION_OUT),
        REVERSE(MetadataCache.ALIAS_DIRECTION_IN);

        final String cacheDirection;

        Direction(String cacheDirection) {
            this.cacheDirection = cacheDirection;
        }
    }

    /** 豆瓣条目名与查询标题的最低相似度，避免把衍生剧当成别名。 */
    private static final double DOUBAN_ALIAS_THRESHOLD = 0.9;
    /** 译名链整体超时，避免某个源不可达拖慢搜索。 */
    private static final long RESOLVE_TIMEOUT_MS = 2500L;

    private TitleDictionary() {
    }

    public static void resolve(String title, Callback callback) {
        resolve(title, 0, "", RequestScheduler.Priority.MANUAL, callback);
    }

    public static void resolve(String title, int year, String mediaType, Callback callback) {
        resolve(title, year, mediaType, RequestScheduler.Priority.MANUAL, callback);
    }

    /** 正向解析：中文主关键词解析外文原名，沿用既有公开语义。 */
    static void resolve(String title, RequestScheduler.Priority priority, Callback callback) {
        resolve(title, 0, "", priority, callback);
    }

    static void resolve(String title, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        resolve(title, Direction.FORWARD, year, mediaType, priority, callback);
    }

    public static void resolveReverse(String title, Callback callback) {
        resolveReverse(title, 0, "", RequestScheduler.Priority.MANUAL, callback);
    }

    public static void resolveReverse(String title, int year, String mediaType, Callback callback) {
        resolveReverse(title, year, mediaType, RequestScheduler.Priority.MANUAL, callback);
    }

    /** 反向解析：非汉字主关键词解析中文译名。 */
    static void resolveReverse(String title, RequestScheduler.Priority priority, Callback callback) {
        resolveReverse(title, 0, "", priority, callback);
    }

    static void resolveReverse(String title, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        resolve(title, Direction.REVERSE, year, mediaType, priority, callback);
    }

    /** 编排器回退共用入口：按主关键词是否含汉字选择解析方向。 */
    static void resolveAlias(String title, RequestScheduler.Priority priority, Callback callback) {
        resolveAlias(title, 0, "", priority, callback);
    }

    static void resolveAlias(String title, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        String keyword = title == null ? "" : title.trim();
        if (keyword.isEmpty()) {
            if (callback != null) callback.onResult("");
            return;
        }
        resolve(keyword, TitleMatcher.containsCjk(keyword) ? Direction.FORWARD : Direction.REVERSE, year, mediaType, priority, callback);
    }

    private static void resolve(String title, Direction direction, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        String keyword = title == null ? "" : title.trim();
        boolean forward = direction == Direction.FORWARD;
        if (keyword.isEmpty() || TitleMatcher.normalize(keyword).isEmpty() || (forward ? !TitleMatcher.containsCjk(keyword) : TitleMatcher.containsCjk(keyword))) {
            if (callback != null) callback.onResult("");
            return;
        }
        int contextYear = Math.max(0, year);
        String contextType = normalizeMediaType(mediaType);
        AtomicBoolean finished = new AtomicBoolean();
        AtomicReference<ScheduledFuture<?>> timeout = new AtomicReference<>();
        // 只回调一次：真实结果到达时取消兜底定时，兜底先触发时丢弃迟到结果
        Callback once = alias -> {
            if (!finished.compareAndSet(false, true)) return;
            ScheduledFuture<?> pending = timeout.get();
            if (pending != null) pending.cancel(false);
            if (callback != null) callback.onResult(alias == null ? "" : alias);
        };
        timeout.set(Task.scheduler().schedule(() -> once.onResult(""), RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        // 缓存查询与整条解析链都在后台线程执行，调用线程（含主线程）不做任何 I/O
        Task.execute(() -> {
            try {
                start(keyword, direction, contextYear, contextType, priority, once);
            } catch (Exception e) {
                Log.w(TAG, "译名解析任务异常: " + keyword + " " + direction, e);
                once.onResult("");
            }
        });
    }

    private static void start(String keyword, Direction direction, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        String cached = MetadataCache.getAlias(keyword, direction.cacheDirection, year, mediaType);
        if (cached != null) {
            callback.onResult(cached);
            return;
        }
        // 查询时去掉「第X季」等季号后缀，豆瓣与 Wikidata 才能命中整剧条目
        String search = TitleMatcher.searchTitle(keyword);
        String target = search.isEmpty() ? keyword : search;
        if (direction == Direction.FORWARD) startForward(keyword, target, year, mediaType, priority, callback);
        else startReverse(keyword, target, year, mediaType, priority, callback);
    }

    private static void startForward(String keyword, String target, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        resolveDouban(target, false, year, priority, (english, doubanOk) -> {
            if (!english.isEmpty()) {
                cache(keyword, Direction.FORWARD, year, mediaType, english, callback);
                return;
            }
            WikidataTitle.resolve(target, priority, (wikidata, wikidataOk) -> {
                if (!wikidata.isEmpty()) {
                    cache(keyword, Direction.FORWARD, year, mediaType, wikidata, callback);
                    return;
                }
                resolveTmdb(target, false, year, mediaType, priority, (tmdb, tmdbOk) -> {
                    if (!tmdb.isEmpty()) {
                        cache(keyword, Direction.FORWARD, year, mediaType, tmdb, callback);
                        return;
                    }
                    // 只有确实走完解析链且各源 HTTP 成功、确实无译名时才写空结果负缓存；
                    // 请求失败或未配置 TMDB Key 都不写，避免把网络问题按失败结果缓存 6 小时
                    if (doubanOk && wikidataOk && tmdbOk) putEmptyAlias(keyword, Direction.FORWARD, year, mediaType);
                    callback.onResult("");
                });
            });
        });
    }

    private static void startReverse(String keyword, String target, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        WikidataTitle.resolveReverse(target, priority, (wikidata, wikidataOk) -> {
            if (isValidReverseAlias(keyword, wikidata)) {
                cache(keyword, Direction.REVERSE, year, mediaType, wikidata, callback);
                return;
            }
            resolveTmdb(target, true, year, mediaType, priority, (tmdb, tmdbOk) -> {
                if (isValidReverseAlias(keyword, tmdb)) {
                    cache(keyword, Direction.REVERSE, year, mediaType, tmdb, callback);
                    return;
                }
                resolveDouban(target, true, year, priority, (douban, doubanOk) -> {
                    if (isValidReverseAlias(keyword, douban)) {
                        cache(keyword, Direction.REVERSE, year, mediaType, douban, callback);
                        return;
                    }
                    // 与正向一致：仅各源 HTTP 成功且确认无可用中文别名时才写空结果负缓存
                    if (wikidataOk && tmdbOk && doubanOk) putEmptyAlias(keyword, Direction.REVERSE, year, mediaType);
                    callback.onResult("");
                });
            });
        });
    }

    private static void putEmptyAlias(String keyword, Direction direction, int year, String mediaType) {
        try {
            MetadataCache.putAlias(keyword, direction.cacheDirection, year, mediaType, "");
        } catch (Exception e) {
            Log.w(TAG, "写入译名空结果缓存失败: " + keyword, e);
        }
    }

    private static void cache(String keyword, Direction direction, int year, String mediaType, String alias, Callback callback) {
        String value = alias == null ? "" : alias.trim();
        try {
            MetadataCache.putAlias(keyword, direction.cacheDirection, year, mediaType, value);
        } catch (Exception e) {
            Log.w(TAG, "写入译名缓存失败: " + keyword, e);
        }
        callback.onResult(value);
    }

    private static void resolveDouban(String keyword, boolean reverse, int year, RequestScheduler.Priority priority, AliasSource source) {
        DoubanApi.suggest(keyword, "alias:" + keyword, priority, (items, ok) -> {
            if (!ok) {
                source.onResult("", false);
                return;
            }
            try {
                source.onResult(reverse ? pickDoubanChineseAlias(keyword, items, year) : pickDoubanAlias(keyword, items, year), true);
            } catch (Exception e) {
                Log.w(TAG, "解析豆瓣译名失败: " + keyword, e);
                source.onResult("", false);
            }
        });
    }

    /** 只接受与查询标题高度一致且年份不冲突的豆瓣条目，取其 sub_title 作为英文原名；suggest 的 type 恒为 movie，不能用于区分剧集。 */
    private static String pickDoubanAlias(String keyword, List<DoubanApi.SuggestItem> items, int queryYear) {
        String normalized = TitleMatcher.normalize(keyword);
        String bestAlias = "";
        double bestScore = DOUBAN_ALIAS_THRESHOLD;
        for (DoubanApi.SuggestItem item : items) {
            String alias = item.subTitle;
            if (alias.isEmpty() || !MetadataUtil.hasAliasScript(alias)) continue;
            int itemYear = TitleMatcher.parseYear(item.year);
            if (yearConflict(queryYear, itemYear)) continue;
            double score = TitleMatcher.similarity(normalized, TitleMatcher.normalize(item.title));
            if (score < bestScore) continue;
            bestScore = score;
            bestAlias = alias;
        }
        return bestAlias;
    }

    /** 反向取豆瓣条目中文标题：需与查询外文名的原名或标题高度一致，并过滤纯外文与年份不符条目；suggest 的 type 不参与过滤。 */
    private static String pickDoubanChineseAlias(String keyword, List<DoubanApi.SuggestItem> items, int queryYear) {
        String normalized = TitleMatcher.normalize(keyword);
        String bestAlias = "";
        double bestScore = DOUBAN_ALIAS_THRESHOLD;
        for (DoubanApi.SuggestItem item : items) {
            String title = item.title;
            if (!isPureChineseAlias(title)) continue;
            int itemYear = TitleMatcher.parseYear(item.year);
            if (yearConflict(queryYear, itemYear)) continue;
            String subTitle = item.subTitle;
            double score = Math.max(
                    TitleMatcher.similarity(normalized, TitleMatcher.normalize(subTitle)),
                    TitleMatcher.similarity(normalized, TitleMatcher.normalize(title))
            );
            if (score < bestScore) continue;
            bestScore = score;
            bestAlias = title;
        }
        return bestAlias;
    }

    private static void resolveTmdb(String keyword, boolean reverse, int year, String mediaType, RequestScheduler.Priority priority, AliasSource source) {
        String apiKey = MediaMetadataSetting.getTmdbKey();
        if (apiKey.isEmpty()) {
            source.onResult("", false);
            return;
        }
        TmdbApi.search("multi", keyword, apiKey, "alias:" + keyword, priority, (items, ok) -> {
            if (!ok) {
                source.onResult("", false);
                return;
            }
            try {
                source.onResult(reverse ? pickTmdbChineseAlias(keyword, year, mediaType, items) : pickTmdbAlias(keyword, year, mediaType, items), true);
            } catch (Exception e) {
                Log.w(TAG, "解析 TMDB 译名失败: " + keyword, e);
                source.onResult("", false);
            }
        });
    }

    /** 正向取 TMDB 原名：类型/年份过滤后还要求标题相似度达标，避免同名不同作品误取别名。 */
    private static String pickTmdbAlias(String keyword, int queryYear, String queryMediaType, List<TmdbApi.SearchItem> items) {
        String normalized = TitleMatcher.normalize(keyword);
        String bestAlias = "";
        double bestScore = 0.8;
        for (TmdbApi.SearchItem item : items) {
            if (!matchesMediaType(queryMediaType, item.mediaType)) continue;
            if (yearConflict(queryYear, item.year)) continue;
            String alias = item.originalTitle;
            if (alias.isEmpty() || !MetadataUtil.hasAliasScript(alias)) continue;
            double score = Math.max(
                    TitleMatcher.similarity(normalized, TitleMatcher.normalize(item.title)),
                    TitleMatcher.similarity(normalized, TitleMatcher.normalize(alias)));
            if (score < bestScore) continue;
            bestScore = score;
            bestAlias = alias;
        }
        return bestAlias;
    }

    /** 反向取 TMDB zh-CN 结果里的中文片名：类型与年份过滤后仍需原名/标题与原关键词高度一致。 */
    private static String pickTmdbChineseAlias(String keyword, int queryYear, String queryMediaType, List<TmdbApi.SearchItem> items) {
        String normalized = TitleMatcher.normalize(keyword);
        if (normalized.isEmpty()) return "";
        for (TmdbApi.SearchItem item : items) {
            if (!matchesMediaType(queryMediaType, item.mediaType)) continue;
            if (yearConflict(queryYear, item.year)) continue;
            String title = item.title;
            if (!isPureChineseAlias(title)) continue;
            String original = item.originalTitle;
            String comparable = original.isEmpty() ? title : original;
            double score = TitleMatcher.similarity(normalized, TitleMatcher.normalize(comparable));
            if (score >= DOUBAN_ALIAS_THRESHOLD) return title;
        }
        return "";
    }

    private static String normalizeMediaType(String mediaType) {
        return mediaType == null ? "" : mediaType.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean matchesMediaType(String queryMediaType, String candidateMediaType) {
        String query = normalizeMediaType(queryMediaType);
        String candidate = normalizeMediaType(candidateMediaType);
        return query.isEmpty() || candidate.isEmpty() || query.equals(candidate);
    }

    private static boolean yearConflict(int queryYear, int candidateYear) {
        return queryYear > 0 && candidateYear > 0 && Math.abs(queryYear - candidateYear) > 1;
    }


    /** 反向结果校验：必须含汉字且不含其他文字，归一化后不能与主关键词相同。 */
    private static boolean isValidReverseAlias(String keyword, String alias) {
        String value = alias == null ? "" : alias.trim();
        if (value.isEmpty() || !isPureChineseAlias(value)) return false;
        String normalized = TitleMatcher.normalize(value);
        return !normalized.isEmpty() && !normalized.equals(TitleMatcher.normalize(keyword));
    }

    /** 纯中文别名：至少含一个汉字，除汉字外只允许数字、标点与空白，排除外文原名。 */
    static boolean isPureChineseAlias(String text) {
        if (text == null) return false;
        if (!TitleMatcher.containsCjk(text)) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) continue;
            if (Character.isLetter(c)) return false;
        }
        return true;
    }

}
