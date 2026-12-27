package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.MediaMetadataSetting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** 影视资料补全公开入口。 */
public final class MediaMetadataService {

    public interface Callback {
        void onResult(@Nullable MediaMetadata metadata);

        /** 主源详情返回后即将向其它源补齐缺失字段时回调。 */
        default void onSupplementing() {
        }

        /** 多源补齐阶段结束（可能带来也可能未带来新结果）。 */
        default void onSupplementFinished() {
        }
    }

    public interface CandidatesCallback {
        /** 每个数据源返回后都会回调一次累计结果，供 UI 增量渲染。 */
        void onResult(List<MediaCandidate> candidates);

        /** 每次源返回后回调当前请求失败的来源名，便于区分「没搜到」与「请求失败」。 */
        default void onFailedSources(List<String> sources) {
        }

        /** 全部数据源都已返回（含失败）后回调一次。 */
        default void onComplete() {
        }
    }

    private static final MediaMetadataService INSTANCE = new MediaMetadataService();
    private static final int CANDIDATE_LIMIT = 30;

    private final Object lock = new Object();
    private final Map<String, LoadOperation> operations = new HashMap<>();
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "metadata-load");
        thread.setDaemon(true);
        return thread;
    });
    private final MetadataProvider tmdb = new TmdbProvider();
    private final MetadataProvider bangumi = new BangumiProvider();
    private final MetadataProvider aniList = new AniListProvider();
    private final MetadataProvider tvMaze = new TvMazeProvider();
    private final MetadataProvider wikidata = new WikidataProvider();
    private final MetadataProvider douban = new DoubanProvider();

    private MediaMetadataService() {
    }

    public static MediaMetadataService get() {
        return INSTANCE;
    }

    public void load(Vod vod, Callback callback) {
        loadInternal(vod, callback, null, RequestScheduler.Priority.CURRENT, false);
    }

    /** 可选重载：为回调绑定 tag，便于页面销毁时通过 cancel(tag) 释放。 */
    public void load(Vod vod, Callback callback, Object tag) {
        loadInternal(vod, callback, tag, RequestScheduler.Priority.CURRENT, false);
    }

    /** 手动刷新：优先于预取，清掉缓存的搜索结果后重新匹配；已手动锁定的条目只重拉详情。 */
    public void refresh(Vod vod, Callback callback) {
        loadInternal(vod, callback, null, RequestScheduler.Priority.MANUAL, true);
    }

    /** 汇总全部启用数据源的候选条目，供手动选择面板使用。 */
    public void candidates(Vod vod, CandidatesCallback callback) {
        candidates(vod, null, callback);
    }

    /** 用自定义关键词搜索候选条目；关键词为空时按条目自身标题搜索。 */
    public void candidates(Vod vod, String keyword, CandidatesCallback callback) {
        if (callback == null) return;
        VodQuery query = keyword == null || keyword.trim().isEmpty() ? VodQuery.from(vod) : VodQuery.fromKeyword(vod, keyword);
        if (!query.isValid()) {
            App.post(() -> {
                callback.onResult(Collections.emptyList());
                callback.onComplete();
            });
            return;
        }
        List<MetadataProvider> providers = new ArrayList<>();
        for (MetadataProvider provider : allProviders()) if (provider.isAvailable()) providers.add(provider);
        if (providers.isEmpty()) {
            App.post(() -> {
                callback.onResult(Collections.emptyList());
                callback.onComplete();
            });
            return;
        }
        Object stateLock = new Object();
        List<MediaCandidate> accepted = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> failedSources = new ArrayList<>();
        AtomicInteger pending = new AtomicInteger(providers.size());
        // 自增版本号：增量回调的异步投递可能滞后，旧结果不得覆盖更新的结果
        AtomicInteger version = new AtomicInteger();
        for (MetadataProvider provider : providers) requestCandidates(provider, query, accepted, seen, failedSources, stateLock, pending, version, callback);
    }

    /** 手动选定候选条目：写入锁定与映射后拉取详情，之后自动匹配与刷新都不会覆盖。 */
    public void select(Vod vod, MediaCandidate candidate, Callback callback) {
        if (callback == null) return;
        if (candidate == null) {
            postResult(callback, null);
            return;
        }
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid()) {
            postResult(callback, null);
            return;
        }
        MetadataCandidate mapping = candidate.toMapping();
        // 查询自带季号时以查询为准，保证写入与读取的详情缓存键一致
        mapping.season = query.season > 0 ? query.season : candidate.getSeason();
        MetadataCache.putLock(query.key, mapping);
        MetadataCache.putMapping(mapping.provider, query.key, mapping, MediaMetadataSetting.getCacheTtlMillis());
        discardOperation(query.key);
        loadInternal(vod, callback, null, RequestScheduler.Priority.MANUAL, false);
    }

    /** 预取：最低优先级。 */
    public void prefetch(Vod vod, Callback callback) {
        loadInternal(vod, callback, null, RequestScheduler.Priority.PREFETCH, false);
    }

    public void cancel(Object tag) {
        if (tag == null) return;
        synchronized (lock) {
            if (tag instanceof String) {
                LoadOperation operation = operations.get(tag);
                if (operation != null) operation.cancelAll();
            }
            for (LoadOperation operation : operations.values()) operation.cancel(tag);
        }
    }

    public void clearCache() {
        MetadataCache.clear();
    }

    private void loadInternal(Vod vod, Callback callback, Object tag, RequestScheduler.Priority priority, boolean forceRefresh) {
        if (callback == null) return;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid() || !MediaMetadataSetting.isEnrichEnabled()) {
            postResult(callback, null);
            return;
        }
        LoadOperation operation;
        Listener listener = new Listener(callback, tag);
        boolean created = false;
        MediaMetadata cached = null;
        synchronized (lock) {
            operation = operations.get(query.key);
            // 手动刷新不复用正在进行的旧操作：先丢弃再重建，避免静默返回旧结果
            if (forceRefresh && operation != null) {
                discardOperation(query.key);
                operation = null;
            }
            if (operation == null || operation.completed) {
                operation = new LoadOperation(query);
                operations.put(query.key, operation);
                created = true;
            }
            operation.listeners.add(listener);
            if (!created && operation.cachedEmitted) cached = operation.cachedMetadata;
        }
        if (cached != null) deliverOne(listener, cached);
        if (created) {
            LoadOperation target = operation;
            executor.execute(() -> runLoad(target, priority, forceRefresh));
        }
    }

    private void runLoad(LoadOperation operation, RequestScheduler.Priority priority, boolean forceRefresh) {
        try {
            if (!MediaMetadataSetting.isEnrichEnabled()) {
                finish(operation);
                return;
            }
            List<MetadataProvider> providers = orderedProviders(operation.query);
            if (providers.isEmpty()) {
                finish(operation);
                return;
            }
            LockHit lockHit = findLockHit(operation.query, providers);
            if (lockHit != null) {
                runLocked(operation, lockHit, providers, priority, forceRefresh);
                return;
            }
            // 刷新语义：优先重拉当前主源的详情并重新聚合补位，不换源；找不到当前主源时才清缓存重新搜索
            CacheHit hit = findCachedDetail(operation.query, providers);
            if (hit != null) {
                emitCached(operation, hit.metadata);
                if (hit.fresh && !forceRefresh) {
                    finish(operation);
                    return;
                }
                int index = providers.indexOf(hit.provider);
                fetchDetail(operation, hit.provider, hit.mapping, providers, index, priority, forceRefresh, true, false);
                return;
            }
            if (forceRefresh) prepareRefresh(operation);
            resolveProvider(operation, providers, 0, priority);
        } catch (Throwable ignored) {
            finish(operation);
        }
    }

    /** 刷新找不到当前主源时清掉该条目的搜索、映射与未命中缓存，便于重新匹配；详情与手动锁定不受影响。 */
    private void prepareRefresh(LoadOperation operation) {
        List<String> ids = new ArrayList<>();
        for (MetadataProvider provider : allProviders()) ids.add(provider.id());
        MetadataCache.clearQuery(operation.query.key, ids);
    }

    /** 详情缓存键与详情请求共用的有效季号：映射自带季号优先，缺失时沿用查询季号。 */
    private int effectiveSeason(VodQuery query, MetadataCandidate mapping) {
        if (mapping != null && mapping.season > 0) return mapping.season;
        return query == null ? 0 : query.season;
    }

    private LockHit findLockHit(VodQuery query, List<MetadataProvider> providers) {
        MetadataCandidate candidate = MetadataCache.getLock(query.key);
        if (candidate == null || candidate.provider == null || candidate.externalId == null) return null;
        for (MetadataProvider provider : providers) {
            if (!provider.id().equals(candidate.provider)) continue;
            LockHit hit = new LockHit();
            hit.provider = provider;
            hit.candidate = candidate;
            return hit;
        }
        return null;
    }

    private void runLocked(LoadOperation operation, LockHit lockHit, List<MetadataProvider> providers, RequestScheduler.Priority priority, boolean forceRefresh) {
        int season = effectiveSeason(operation.query, lockHit.candidate);
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(lockHit.provider.id(), lockHit.candidate.externalId, season));
        MediaMetadata cached = MetadataCache.parseDetail(detailEntry);
        boolean hadCached = false;
        if (cached != null) {
            emitCached(operation, cached);
            hadCached = true;
            if (!forceRefresh && detailEntry.isFresh(System.currentTimeMillis())) {
                finish(operation);
                return;
            }
        }
        int index = providers.indexOf(lockHit.provider);
        fetchDetail(operation, lockHit.provider, lockHit.candidate, providers, index, priority, forceRefresh, hadCached, true);
    }

    /** 按类型确定主源顺序，命中即停；TMDB 仅在配置 Key 时参与。 */
    private List<MetadataProvider> orderedProviders(VodQuery query) {
        List<MetadataProvider> providers = new ArrayList<>();
        if (query.anime) {
            addProvider(providers, bangumi);
            addProvider(providers, aniList);
            addProvider(providers, tmdb);
            addProvider(providers, douban);
            addProvider(providers, wikidata);
        } else if ("tv".equals(query.mediaType)) {
            addProvider(providers, tmdb);
            addProvider(providers, tvMaze);
            addProvider(providers, douban);
            // 非动画剧集同样接入 Bangumi 的三次元条目，兜底韩剧、日剧与国产剧
            addProvider(providers, bangumi);
            addProvider(providers, wikidata);
        } else {
            addProvider(providers, tmdb);
            addProvider(providers, douban);
            addProvider(providers, wikidata);
        }
        return providers;
    }

    private void addProvider(List<MetadataProvider> providers, MetadataProvider provider) {
        if (provider.isAvailable() && !providers.contains(provider)) providers.add(provider);
    }

    private List<MetadataProvider> allProviders() {
        return List.of(douban, tmdb, bangumi, aniList, tvMaze, wikidata);
    }

    private void discardOperation(String key) {
        synchronized (lock) {
            LoadOperation existing = operations.remove(key);
            if (existing != null) existing.completed = true;
        }
    }

    private void requestCandidates(MetadataProvider provider, VodQuery query, List<MediaCandidate> accepted, Set<String> seen, List<String> failedSources, Object stateLock, AtomicInteger pending, AtomicInteger version, CandidatesCallback callback) {
        try {
            provider.searchCandidates(query, RequestScheduler.Priority.MANUAL, (candidates, failed) -> {
                synchronized (stateLock) {
                    if (failed) recordFailedSourceLocked(failedSources, provider);
                    appendCandidatesLocked(accepted, seen, provider, candidates);
                }
                onProviderCandidates(accepted, failedSources, stateLock, pending, version, callback);
            });
        } catch (Throwable ignored) {
            synchronized (stateLock) {
                recordFailedSourceLocked(failedSources, provider);
            }
            onProviderCandidates(accepted, failedSources, stateLock, pending, version, callback);
        }
    }

    /** 增量结果只追加首次出现的候选：已显示的 item 不再重排或被后返回来源替换。 */
    private void appendCandidatesLocked(List<MediaCandidate> accepted, Set<String> seen, MetadataProvider provider, List<MetadataCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return;
        String sourceName = sourceNameOf(provider.id());
        for (MetadataCandidate candidate : candidates) {
            if (accepted.size() >= CANDIDATE_LIMIT) break;
            if (candidate == null) continue;
            List<String> keys = dedupeKeys(candidate);
            if (keys.isEmpty()) continue;
            boolean duplicate = false;
            for (String key : keys) {
                if (seen.contains(key)) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) continue;
            seen.addAll(keys);
            accepted.add(new MediaCandidate(candidate, sourceName));
        }
    }

    private void recordFailedSourceLocked(List<String> failedSources, MetadataProvider provider) {
        if (provider == null) return;
        String name = provider.sourceName();
        if (name == null || name.trim().isEmpty()) name = provider.id();
        if (!failedSources.contains(name)) failedSources.add(name);
    }

    /** 每个源返回后立即增量回调，全部源返回后再补一次 onComplete；版本号丢弃过时的 App.post。 */
    private void onProviderCandidates(List<MediaCandidate> accepted, List<String> failedSources, Object stateLock, AtomicInteger pending, AtomicInteger version, CandidatesCallback callback) {
        List<MediaCandidate> merged;
        List<String> failed;
        int stamp;
        // 快照与版本号在同一把锁内生成，保证拿到最大版本号的回调包含最完整的结果与失败清单
        synchronized (stateLock) {
            merged = new ArrayList<>(accepted);
            failed = new ArrayList<>(failedSources);
            stamp = version.incrementAndGet();
        }
        App.post(() -> {
            if (version.get() != stamp) return;
            callback.onResult(merged);
            callback.onFailedSources(failed);
        });
        if (pending.decrementAndGet() == 0) App.post(callback::onComplete);
    }

    /** 去重键同时录入标题与英文原名的归一化结果，使中英文同一条目不重复。 */
    private List<String> dedupeKeys(MetadataCandidate candidate) {
        List<String> keys = new ArrayList<>(2);
        String title = TitleMatcher.normalize(candidate.title);
        if (!title.isEmpty()) keys.add(title + "|" + candidate.year + "|" + candidate.mediaType);
        String original = TitleMatcher.normalize(candidate.originalTitle);
        if (!original.isEmpty() && !original.equals(title)) keys.add(original + "|" + candidate.year + "|" + candidate.mediaType);
        return keys;
    }

    private String sourceNameOf(String provider) {
        for (MetadataProvider item : allProviders()) if (item.id().equals(provider)) return item.sourceName();
        return provider == null ? "" : provider;
    }

    private CacheHit findCachedDetail(VodQuery query, List<MetadataProvider> providers) {
        long now = System.currentTimeMillis();
        for (MetadataProvider provider : providers) {
            MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), query.key));
            MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
            if (mapping == null) continue;
            MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(provider.id(), mapping.externalId, effectiveSeason(query, mapping)));
            MediaMetadata metadata = MetadataCache.parseDetail(detailEntry);
            if (metadata == null) continue;
            CacheHit hit = new CacheHit();
            hit.provider = provider;
            hit.mapping = mapping;
            hit.metadata = metadata;
            hit.fresh = detailEntry.isFresh(now);
            return hit;
        }
        return null;
    }

    private void resolveProvider(LoadOperation operation, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority) {
        if (isCompleted(operation)) return;
        if (index >= providers.size()) {
            finish(operation);
            return;
        }
        MetadataProvider provider = providers.get(index);
        if (MetadataCache.hasFreshMiss(provider.id(), operation.query.key)) {
            resolveProvider(operation, providers, index + 1, priority);
            return;
        }
        long now = System.currentTimeMillis();
        MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), operation.query.key));
        MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
        if (mapping != null && mappingEntry.isFresh(now)) {
            fetchDetail(operation, provider, mapping, providers, index, priority, false, false, false);
            return;
        }
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), operation.query.key));
        MetadataCandidate searchCandidate = MetadataCache.parseCandidate(searchEntry);
        if (searchCandidate != null && searchEntry.isFresh(now)) {
            MetadataCache.putMapping(provider.id(), operation.query.key, searchCandidate, MediaMetadataSetting.getCacheTtlMillis());
            fetchDetail(operation, provider, searchCandidate, providers, index, priority, false, false, false);
            return;
        }
        provider.searchCandidates(operation.query, priority, (candidates, failed) -> {
            if (isCompleted(operation)) return;
            MetadataCandidate candidate = pickCandidate(candidates);
            if (candidate == null) {
                MetadataCache.putMiss(provider.id(), operation.query.key);
                resolveProvider(operation, providers, index + 1, priority);
                return;
            }
            long ttl = MediaMetadataSetting.getCacheTtlMillis();
            MetadataCache.putSearch(provider.id(), operation.query.key, candidate);
            MetadataCache.putMapping(provider.id(), operation.query.key, candidate, ttl);
            fetchDetail(operation, provider, candidate, providers, index, priority, false, false, false);
        });
    }

    /** 从候选列表里取分数最高且不低于阈值的条目。 */
    private MetadataCandidate pickCandidate(List<MetadataCandidate> candidates) {
        if (candidates == null) return null;
        MetadataCandidate best = null;
        for (MetadataCandidate candidate : candidates) {
            if (candidate == null || candidate.externalId == null || candidate.externalId.isEmpty()) continue;
            if (candidate.score < TitleMatcher.MATCH_THRESHOLD) continue;
            if (best == null || candidate.score > best.score) best = candidate;
        }
        return best;
    }

    private void fetchDetail(LoadOperation operation, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority, boolean forceNetwork, boolean hadCached, boolean locked) {
        if (isCompleted(operation)) return;
        // 读缓存与发请求用同一个有效季号，才不会因映射季号为 0 而读不到带季号的详情缓存
        int season = effectiveSeason(operation.query, mapping);
        String detailKey = MetadataCache.detailKey(provider.id(), mapping.externalId, season);
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(detailKey);
        MediaMetadata cached = MetadataCache.parseDetail(detailEntry);
        boolean cachedNow = false;
        if (cached != null) {
            if (!isCachedEmitted(operation)) emitCached(operation, cached);
            cachedNow = true;
            hadCached = true;
            if (!forceNetwork && detailEntry.isFresh(System.currentTimeMillis())) {
                finish(operation);
                return;
            }
        }
        if (!locked && !forceNetwork && MetadataCache.hasFreshMiss(provider.id(), operation.query.key)) {
            if (cachedNow) finish(operation);
            else resolveProvider(operation, providers, index + 1, priority);
            return;
        }
        boolean hadCachedFinal = hadCached;
        VodQuery detailQuery = operation.query.withSeason(season);
        provider.detail(detailQuery, mapping.externalId, priority, (metadata, failed) -> {
            if (isCompleted(operation)) return;
            if (metadata == null) {
                if (locked) {
                    finish(operation);
                    return;
                }
                MetadataCache.putMiss(provider.id(), operation.query.key);
                if (hadCachedFinal) finish(operation);
                else resolveProvider(operation, providers, index + 1, priority);
                return;
            }
            long ttl = MediaMetadataSetting.getCacheTtlMillis();
            MetadataCache.putMapping(provider.id(), operation.query.key, mapping, ttl);
            // 主源结果先展示，再由聚合补位服务在后台补齐缺失字段并回调刷新
            boolean supplementing = MediaMetadataAggregator.willSupplement(detailQuery, provider, metadata, providers, allProviders());
            if (supplementing) notifySupplementing(operation);
            deliverNetwork(operation, metadata);
            MediaMetadataAggregator.aggregate(detailQuery, provider, metadata, providers, allProviders(), priority, merged -> {
                if (isCompleted(operation)) return;
                boolean changed = merged != metadata;
                if (!MetadataTranslator.willTranslate(merged)) {
                    MetadataCache.putDetail(merged, ttl);
                    if (changed) deliverNetwork(operation, merged);
                    if (supplementing) notifySupplementFinished(operation);
                    finish(operation);
                    return;
                }
                // 聚合后再翻译，译文写入缓存并仅在内容变化时再次回调
                if (supplementing) notifySupplementFinished(operation);
                MetadataTranslator.translate(merged, priority, translated -> {
                    if (isCompleted(operation)) return;
                    MetadataCache.putDetail(translated, ttl);
                    if (changed || translated != merged) deliverNetwork(operation, translated);
                    finish(operation);
                });
            });
        });
    }

    private boolean isCompleted(LoadOperation operation) {
        synchronized (lock) {
            return operation.completed;
        }
    }

    private boolean isCachedEmitted(LoadOperation operation) {
        synchronized (lock) {
            return operation.cachedEmitted;
        }
    }

    private void emitCached(LoadOperation operation, MediaMetadata metadata) {
        List<Listener> listeners;
        synchronized (lock) {
            if (operation.completed) return;
            operation.cachedEmitted = true;
            operation.cachedMetadata = metadata;
            operation.emitted = true;
            listeners = new ArrayList<>(operation.listeners);
        }
        for (Listener listener : listeners) deliverOne(listener, metadata);
    }

    private void deliverNetwork(LoadOperation operation, MediaMetadata metadata) {
        List<Listener> listeners;
        synchronized (lock) {
            if (operation.completed) return;
            operation.emitted = true;
            listeners = new ArrayList<>(operation.listeners);
        }
        for (Listener listener : listeners) deliverOne(listener, metadata);
    }

    private void notifySupplementing(LoadOperation operation) {
        List<Listener> listeners;
        synchronized (lock) {
            if (operation.completed) return;
            listeners = new ArrayList<>(operation.listeners);
        }
        for (Listener listener : listeners) deliverSupplementing(listener);
    }

    private void notifySupplementFinished(LoadOperation operation) {
        List<Listener> listeners;
        synchronized (lock) {
            if (operation.completed) return;
            listeners = new ArrayList<>(operation.listeners);
        }
        for (Listener listener : listeners) deliverSupplementFinished(listener);
    }

    private void finish(LoadOperation operation) {
        List<Listener> listeners = null;
        boolean emitted;
        synchronized (lock) {
            if (operation.completed) return;
            operation.completed = true;
            if (operations.get(operation.query.key) == operation) operations.remove(operation.query.key);
            emitted = operation.emitted;
            if (!emitted) listeners = new ArrayList<>(operation.listeners);
        }
        if (listeners != null) for (Listener listener : listeners) deliverOne(listener, null);
    }

    private void deliverOne(Listener listener, @Nullable MediaMetadata metadata) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onResult(metadata);
            } catch (Throwable ignored) {
            }
        });
    }

    private void deliverSupplementing(Listener listener) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onSupplementing();
            } catch (Throwable ignored) {
            }
        });
    }

    private void deliverSupplementFinished(Listener listener) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onSupplementFinished();
            } catch (Throwable ignored) {
            }
        });
    }

    private void postResult(Callback callback, @Nullable MediaMetadata metadata) {
        App.post(() -> {
            try {
                callback.onResult(metadata);
            } catch (Throwable ignored) {
            }
        });
    }

    private static final class Listener {

        final Callback callback;
        final Object tag;
        volatile boolean cancelled;

        Listener(Callback callback, Object tag) {
            this.callback = callback;
            this.tag = tag;
        }
    }

    private static final class LoadOperation {

        final VodQuery query;
        final List<Listener> listeners = new ArrayList<>();
        boolean cachedEmitted;
        MediaMetadata cachedMetadata;
        boolean emitted;
        boolean completed;

        LoadOperation(VodQuery query) {
            this.query = query;
        }

        void cancel(Object tag) {
            for (Listener listener : listeners) {
                if (listener.tag == tag || listener.callback == tag) listener.cancelled = true;
            }
        }

        void cancelAll() {
            for (Listener listener : listeners) listener.cancelled = true;
        }
    }

    private static final class CacheHit {

        MetadataProvider provider;
        MetadataCandidate mapping;
        MediaMetadata metadata;
        boolean fresh;
    }

    private static final class LockHit {

        MetadataProvider provider;
        MetadataCandidate candidate;
    }
}
