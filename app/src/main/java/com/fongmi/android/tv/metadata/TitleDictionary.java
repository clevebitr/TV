package com.fongmi.android.tv.metadata;

import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Task;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
    /** 单个来源步骤超时：慢/失败来源尽快让位给后续 fallback，不再让整链干等。 */
    private static final long SOURCE_STEP_TIMEOUT_MS = 2500L;
    /** 译名链整体超时：覆盖各步骤与限流等待，超时直接回退原关键词且不写空负缓存。 */
    private static final long RESOLVE_TIMEOUT_MS = 6000L;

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
            notifyResult(callback, keyword, "");
            return;
        }
        resolve(keyword, TitleMatcher.containsCjk(keyword) ? Direction.FORWARD : Direction.REVERSE, year, mediaType, priority, callback);
    }

    private static void resolve(String title, Direction direction, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
        String keyword = title == null ? "" : title.trim();
        boolean forward = direction == Direction.FORWARD;
        if (keyword.isEmpty() || TitleMatcher.normalize(keyword).isEmpty() || (forward ? !TitleMatcher.containsCjk(keyword) : TitleMatcher.containsCjk(keyword))) {
            notifyResult(callback, keyword, "");
            return;
        }
        Resolution resolution = new Resolution(keyword, direction, Math.max(0, year), normalizeMediaType(mediaType), priority, callback);
        ScheduledFuture<?> timer = Task.scheduler().schedule(() -> {
            if (resolution.finishEmpty(false)) {
                AppLog.w(TAG, "译名解析整体超时: keyword=" + keyword + " direction=" + direction);
            }
        }, RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        resolution.setOverallTimer(timer);
        // 缓存查询与整条解析链都在后台线程执行，调用线程（含主线程）不做任何 I/O
        Task.execute(() -> {
            try {
                start(resolution);
            } catch (Exception e) {
                AppLog.w(TAG, "译名解析任务异常: " + keyword + " " + direction, e);
                resolution.finishEmpty(false);
            }
        });
    }

    private static void start(Resolution resolution) {
        if (resolution.isFinished()) return;
        String cached = MetadataCache.getAlias(resolution.keyword, resolution.direction.cacheDirection, resolution.year, resolution.mediaType);
        if (cached != null) {
            resolution.finishCached(cached);
            return;
        }
        // 查询时去掉「第X季」等季号后缀，豆瓣与 Wikidata 才能命中整剧条目
        String search = TitleMatcher.searchTitle(resolution.keyword);
        String target = search.isEmpty() ? resolution.keyword : search;
        if (resolution.direction == Direction.FORWARD) startForward(resolution, target);
        else startReverse(resolution, target);
    }

    private static void startForward(Resolution res, String target) {
        runStep(res, "douban", source -> resolveDouban(target, false, res.year, res.priority, source), new StepHandler() {
            @Override
            public void onResult(String alias, boolean ok) {
                if (!alias.isEmpty()) {
                    res.finishAlias(alias);
                    return;
                }
                forwardWikidata(res, target, ok);
            }

            @Override
            public void onTimeout() {
                forwardWikidata(res, target, false);
            }
        });
    }

    private static void forwardWikidata(Resolution res, String target, boolean doubanOk) {
        if (res.isFinished()) return;
        runStep(res, "wikidata", source -> WikidataTitle.resolve(target, res.priority, (alias, ok) -> source.onResult(alias, ok)), new StepHandler() {
            @Override
            public void onResult(String alias, boolean ok) {
                if (!alias.isEmpty()) {
                    res.finishAlias(alias);
                    return;
                }
                forwardTmdb(res, target, doubanOk && ok);
            }

            @Override
            public void onTimeout() {
                forwardTmdb(res, target, false);
            }
        });
    }

    private static void forwardTmdb(Resolution res, String target, boolean priorOk) {
        if (res.isFinished()) return;
        runStep(res, "tmdb", source -> resolveTmdb(target, false, res.year, res.mediaType, res.priority, source), new StepHandler() {
            @Override
            public void onResult(String alias, boolean ok) {
                if (!alias.isEmpty()) {
                    res.finishAlias(alias);
                    return;
                }
                // 只有确实走完解析链且各源 HTTP 成功、确实无译名时才写空结果负缓存；
                // 请求失败、步骤超时或未配置 TMDB Key 都不写，避免把网络问题按失败结果缓存 6 小时
                res.finishEmpty(priorOk && ok);
            }

            @Override
            public void onTimeout() {
                res.finishEmpty(false);
            }
        });
    }

    private static void startReverse(Resolution res, String target) {
        reverseWikidata(res, target);
    }

    private static void reverseWikidata(Resolution res, String target) {
        runStep(res, "wikidata", source -> WikidataTitle.resolveReverse(target, res.priority, (alias, ok) -> source.onResult(alias, ok)), new StepHandler() {
            @Override
            public void onResult(String alias, boolean ok) {
                if (isValidReverseAlias(res.keyword, alias)) {
                    res.finishAlias(alias);
                    return;
                }
                reverseTmdb(res, target, ok);
            }

            @Override
            public void onTimeout() {
                reverseTmdb(res, target, false);
            }
        });
    }

    private static void reverseTmdb(Resolution res, String target, boolean wikidataOk) {
        if (res.isFinished()) return;
        runStep(res, "tmdb", source -> resolveTmdb(target, true, res.year, res.mediaType, res.priority, source), new StepHandler() {
            @Override
            public void onResult(String alias, boolean ok) {
                if (isValidReverseAlias(res.keyword, alias)) {
                    res.finishAlias(alias);
                    return;
                }
                reverseDouban(res, target, wikidataOk && ok);
            }

            @Override
            public void onTimeout() {
                reverseDouban(res, target, false);
            }
        });
    }

    private static void reverseDouban(Resolution res, String target, boolean priorOk) {
        if (res.isFinished()) return;
        runStep(res, "douban", source -> resolveDouban(target, true, res.year, res.priority, source), new StepHandler() {
            @Override
            public void onResult(String alias, boolean ok) {
                if (isValidReverseAlias(res.keyword, alias)) {
                    res.finishAlias(alias);
                    return;
                }
                // 与正向一致：仅各源 HTTP 成功且确认无可用中文别名时才写空结果负缓存
                res.finishEmpty(priorOk && ok);
            }

            @Override
            public void onTimeout() {
                res.finishEmpty(false);
            }
        });
    }

    private static void runStep(Resolution res, String sourceName, StepTask task, StepHandler handler) {
        if (res.isFinished()) return;
        Step step = new Step(res, sourceName);
        ScheduledFuture<?> timer = Task.scheduler().schedule(() -> {
            if (!step.claim()) return;
            if (res.isFinished()) return;
            AppLog.w(TAG, "译名来源超时: source=" + sourceName + " keyword=" + res.keyword);
            try {
                handler.onTimeout();
            } catch (Exception e) {
                AppLog.w(TAG, "译名超时回退异常: source=" + sourceName + " keyword=" + res.keyword, e);
                res.finishEmpty(false);
            }
        }, SOURCE_STEP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        step.timer = timer;
        if (step.isHandled()) timer.cancel(false);
        if (res.isFinished()) {
            step.claim();
            step.cancelTimer();
            return;
        }
        try {
            task.start((alias, ok) -> deliverStepResult(step, handler, alias, ok));
        } catch (Exception e) {
            AppLog.w(TAG, "译名来源调用异常: source=" + sourceName + " keyword=" + res.keyword, e);
            deliverStepResult(step, handler, "", false);
        }
    }

    private static void deliverStepResult(Step step, StepHandler handler, String alias, boolean ok) {
        String value = alias == null ? "" : alias.trim();
        boolean first = step.claim();
        step.cancelTimer();
        if (!first) {
            // 步骤已超时后迟到的非空别名只回写正缓存供下次使用，不再推进链路或回调已完成请求
            if (!value.isEmpty()) step.res.cachePositive(value);
            return;
        }
        if (step.res.isFinished()) {
            if (!value.isEmpty()) step.res.cachePositive(value);
            return;
        }
        if (!ok && value.isEmpty()) {
            AppLog.w(TAG, "译名来源失败: source=" + step.source + " keyword=" + step.res.keyword);
        }
        handler.onResult(value, ok);
    }

    private static void putEmptyAlias(String keyword, Direction direction, int year, String mediaType) {
        cacheAliasValue(keyword, direction, year, mediaType, "");
    }

    private static void cacheAliasValue(String keyword, Direction direction, int year, String mediaType, String alias) {
        String value = alias == null ? "" : alias.trim();
        try {
            MetadataCache.putAlias(keyword, direction.cacheDirection, year, mediaType, value);
        } catch (Exception e) {
            AppLog.w(TAG, "写入译名缓存失败: " + keyword, e);
        }
    }

    private interface StepTask {
        void start(AliasSource source);
    }

    private interface StepHandler {
        void onResult(String alias, boolean ok);

        void onTimeout();
    }

    private static final class Step {

        final Resolution res;
        final String source;
        final AtomicBoolean handled = new AtomicBoolean();
        volatile ScheduledFuture<?> timer;

        Step(Resolution res, String source) {
            this.res = res;
            this.source = source;
        }

        boolean claim() {
            return handled.compareAndSet(false, true);
        }

        boolean isHandled() {
            return handled.get();
        }

        void cancelTimer() {
            ScheduledFuture<?> future = timer;
            if (future != null) future.cancel(false);
        }
    }

    private static final class Resolution {

        final String keyword;
        final Direction direction;
        final int year;
        final String mediaType;
        final RequestScheduler.Priority priority;
        final Callback callback;
        final AtomicBoolean finished = new AtomicBoolean();
        final Object cacheLock = new Object();
        boolean positiveAliasCached;
        volatile ScheduledFuture<?> overallTimer;

        Resolution(String keyword, Direction direction, int year, String mediaType, RequestScheduler.Priority priority, Callback callback) {
            this.keyword = keyword;
            this.direction = direction;
            this.year = year;
            this.mediaType = mediaType;
            this.priority = priority;
            this.callback = callback;
        }

        boolean isFinished() {
            return finished.get();
        }

        void setOverallTimer(ScheduledFuture<?> timer) {
            this.overallTimer = timer;
            if (finished.get()) timer.cancel(false);
        }

        /** 完成空结果：整体超时或任一步骤失败时不写负缓存；已有迟到正缓存时也不写空覆盖。 */
        boolean finishEmpty(boolean allowNegativeCache) {
            if (!finished.compareAndSet(false, true)) return false;
            cancelOverallTimer();
            if (allowNegativeCache) {
                synchronized (cacheLock) {
                    if (!positiveAliasCached) putEmptyAlias(keyword, direction, year, mediaType);
                }
            }
            notifyResult(callback, keyword, "");
            return true;
        }

        boolean finishAlias(String alias) {
            String value = alias == null ? "" : alias.trim();
            if (value.isEmpty()) return finishEmpty(false);
            if (!finished.compareAndSet(false, true)) {
                cachePositive(value);
                return false;
            }
            cancelOverallTimer();
            cachePositive(value);
            notifyResult(callback, keyword, value);
            return true;
        }

        void finishCached(String value) {
            if (!finished.compareAndSet(false, true)) return;
            cancelOverallTimer();
            notifyResult(callback, keyword, value);
        }

        void cachePositive(String alias) {
            String value = alias == null ? "" : alias.trim();
            if (value.isEmpty() || !isAcceptableAlias(value)) return;
            synchronized (cacheLock) {
                positiveAliasCached = true;
                cacheAliasValue(keyword, direction, year, mediaType, value);
            }
        }

        private boolean isAcceptableAlias(String alias) {
            if (direction == Direction.REVERSE) return isValidReverseAlias(keyword, alias);
            return !alias.isEmpty();
        }

        private void cancelOverallTimer() {
            ScheduledFuture<?> timer = overallTimer;
            if (timer != null) timer.cancel(false);
        }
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
                AppLog.w(TAG, "解析豆瓣译名失败: " + keyword, e);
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
                AppLog.w(TAG, "解析 TMDB 译名失败: " + keyword, e);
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

    private static void notifyResult(Callback callback, String keyword, String alias) {
        if (callback == null) return;
        try {
            callback.onResult(alias == null ? "" : alias);
        } catch (Exception e) {
            AppLog.w(TAG, "译名回调执行异常: " + keyword, e);
        }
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
