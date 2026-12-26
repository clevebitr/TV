package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.MediaMetadataSetting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** 影视资料补全公开入口。 */
public final class MediaMetadataService {

    public interface Callback {
        void onResult(@Nullable MediaMetadata metadata);
    }

    public interface CandidatesCallback {
        /** 每个数据源返回后都会回调一次累计结果，供 UI 增量渲染。 */
        void onResult(List<MediaCandidate> candidates);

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
        List<MetadataCandidate> results = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger pending = new AtomicInteger(providers.size());
        for (MetadataProvider provider : providers) requestCandidates(provider, query, results, pending, callback);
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
            if (forceRefresh) prepareRefresh(operation, providers);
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
            resolveProvider(operation, providers, 0, priority);
        } catch (Throwable ignored) {
            finish(operation);
        }
    }

    /** 刷新前清掉该条目的搜索与映射缓存，并排除上一次命中的候选，避免重新匹配回同一条。 */
    private void prepareRefresh(LoadOperation operation, List<MetadataProvider> providers) {
        MetadataCandidate previous = findCurrentMapping(operation.query, providers);
        if (previous != null) {
            operation.excludeProvider = previous.provider;
            operation.excludeExternalId = previous.externalId;
        }
        List<String> ids = new ArrayList<>();
        for (MetadataProvider provider : allProviders()) ids.add(provider.id());
        MetadataCache.clearQuery(operation.query.key, ids);
    }

    private MetadataCandidate findCurrentMapping(VodQuery query, List<MetadataProvider> providers) {
        for (MetadataProvider provider : providers) {
            MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), query.key));
            MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
            if (mapping == null) continue;
            MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(provider.id(), mapping.externalId, mapping.season));
            if (MetadataCache.parseDetail(detailEntry) == null) continue;
            return mapping;
        }
        return null;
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
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(lockHit.provider.id(), lockHit.candidate.externalId, lockHit.candidate.season));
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

    private void requestCandidates(MetadataProvider provider, VodQuery query, List<MetadataCandidate> results, AtomicInteger pending, CandidatesCallback callback) {
        try {
            provider.searchCandidates(query, RequestScheduler.Priority.MANUAL, (candidates, failed) -> {
                if (candidates != null && !candidates.isEmpty()) results.addAll(candidates);
                onProviderCandidates(results, pending, callback);
            });
        } catch (Throwable ignored) {
            onProviderCandidates(results, pending, callback);
        }
    }

    /** 每个源返回后立即增量回调，全部源返回后再补一次 onComplete。 */
    private void onProviderCandidates(List<MetadataCandidate> results, AtomicInteger pending, CandidatesCallback callback) {
        List<MediaCandidate> merged = mergeCandidates(results);
        App.post(() -> callback.onResult(merged));
        if (pending.decrementAndGet() == 0) App.post(callback::onComplete);
    }

    /** 同一作品按标题与年份去重，中文源排在前面，其次看匹配分。 */
    private List<MediaCandidate> mergeCandidates(List<MetadataCandidate> results) {
        List<MetadataCandidate> sorted = new ArrayList<>(results);
        sorted.sort(Comparator.comparingInt((MetadataCandidate candidate) -> sourceRank(candidate.provider)).thenComparingDouble(candidate -> -candidate.score));
        Map<String, MediaCandidate> unique = new LinkedHashMap<>();
        for (MetadataCandidate candidate : sorted) {
            if (candidate == null) continue;
            String key = TitleMatcher.normalize(candidate.title) + "|" + candidate.year + "|" + candidate.mediaType;
            if (unique.containsKey(key)) continue;
            unique.put(key, new MediaCandidate(candidate, sourceNameOf(candidate.provider)));
            if (unique.size() >= CANDIDATE_LIMIT) break;
        }
        return new ArrayList<>(unique.values());
    }

    private int sourceRank(String provider) {
        if (DoubanProvider.ID.equals(provider)) return 0;
        if (TmdbProvider.ID.equals(provider)) return 1;
        if (BangumiProvider.ID.equals(provider)) return 2;
        if (AniListProvider.ID.equals(provider)) return 3;
        if (TvMazeProvider.ID.equals(provider)) return 4;
        return 5;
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
            MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(provider.id(), mapping.externalId, mapping.season));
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
        if (mapping != null && mappingEntry.isFresh(now) && !isExcluded(mapping, operation)) {
            fetchDetail(operation, provider, mapping, providers, index, priority, false, false, false);
            return;
        }
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), operation.query.key));
        MetadataCandidate searchCandidate = MetadataCache.parseCandidate(searchEntry);
        if (searchCandidate != null && searchEntry.isFresh(now) && !isExcluded(searchCandidate, operation)) {
            MetadataCache.putMapping(provider.id(), operation.query.key, searchCandidate, MediaMetadataSetting.getCacheTtlMillis());
            fetchDetail(operation, provider, searchCandidate, providers, index, priority, false, false, false);
            return;
        }
        provider.searchCandidates(operation.query, priority, (candidates, failed) -> {
            if (isCompleted(operation)) return;
            MetadataCandidate candidate = pickCandidate(candidates, operation);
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

    /** 从候选列表里取分数最高且不低于阈值、且不在刷新排除名单中的条目。 */
    private MetadataCandidate pickCandidate(List<MetadataCandidate> candidates, LoadOperation operation) {
        if (candidates == null) return null;
        MetadataCandidate best = null;
        for (MetadataCandidate candidate : candidates) {
            if (candidate == null || candidate.externalId == null || candidate.externalId.isEmpty()) continue;
            if (candidate.score < TitleMatcher.MATCH_THRESHOLD) continue;
            if (isExcluded(candidate, operation)) continue;
            if (best == null || candidate.score > best.score) best = candidate;
        }
        return best;
    }

    private boolean isExcluded(MetadataCandidate candidate, LoadOperation operation) {
        if (candidate == null || operation.excludeProvider == null || operation.excludeExternalId == null) return false;
        return operation.excludeProvider.equals(candidate.provider) && operation.excludeExternalId.equals(candidate.externalId);
    }

    private void fetchDetail(LoadOperation operation, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority, boolean forceNetwork, boolean hadCached, boolean locked) {
        if (isCompleted(operation)) return;
        String detailKey = MetadataCache.detailKey(provider.id(), mapping.externalId, mapping.season);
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
        VodQuery detailQuery = operation.query.withSeason(mapping.season);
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
            if (!MetadataTranslator.willTranslate(metadata)) {
                MetadataCache.putDetail(metadata, ttl);
                deliverNetwork(operation, metadata);
                finish(operation);
                return;
            }
            // 先展示原文，翻译完成后再次回调并写入缓存，避免翻译耗时阻塞详情展示。
            deliverNetwork(operation, metadata);
            MetadataTranslator.translate(metadata, priority, translated -> {
                if (isCompleted(operation)) return;
                MetadataCache.putDetail(translated, ttl);
                if (translated != metadata) deliverNetwork(operation, translated);
                finish(operation);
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

    private void finish(LoadOperation operation) {
        List<Listener> listeners = null;
        synchronized (lock) {
            if (operation.completed) return;
            operation.completed = true;
            if (operations.get(operation.query.key) == operation) operations.remove(operation.query.key);
            if (!operation.emitted) listeners = new ArrayList<>(operation.listeners);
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
        String excludeProvider;
        String excludeExternalId;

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
