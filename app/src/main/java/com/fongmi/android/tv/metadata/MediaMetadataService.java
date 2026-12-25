package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.MediaMetadataSetting;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 影视资料补全公开入口。 */
public final class MediaMetadataService {

    public interface Callback {
        void onResult(@Nullable MediaMetadata metadata);
    }

    private static final MediaMetadataService INSTANCE = new MediaMetadataService();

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

    /** 手动刷新：优先于预取，并强制后台刷新一次。 */
    public void refresh(Vod vod, Callback callback) {
        loadInternal(vod, callback, null, RequestScheduler.Priority.MANUAL, true);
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
            CacheHit hit = findCachedDetail(operation.query, providers);
            if (hit != null) {
                emitCached(operation, hit.metadata);
                if (hit.fresh && !forceRefresh) {
                    finish(operation);
                    return;
                }
                int index = providers.indexOf(hit.provider);
                fetchDetail(operation, hit.provider, hit.mapping, providers, index, priority, forceRefresh, true);
                return;
            }
            resolveProvider(operation, providers, 0, priority);
        } catch (Throwable ignored) {
            finish(operation);
        }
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

    private CacheHit findCachedDetail(VodQuery query, List<MetadataProvider> providers) {
        long now = System.currentTimeMillis();
        for (MetadataProvider provider : providers) {
            MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), query.key));
            MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
            if (mapping == null) continue;
            MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(provider.id(), mapping.externalId));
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
            fetchDetail(operation, provider, mapping, providers, index, priority, false, false);
            return;
        }
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), operation.query.key));
        MetadataCandidate searchCandidate = MetadataCache.parseCandidate(searchEntry);
        if (searchCandidate != null && searchEntry.isFresh(now)) {
            MetadataCache.putMapping(provider.id(), operation.query.key, searchCandidate, MediaMetadataSetting.getCacheTtlMillis());
            fetchDetail(operation, provider, searchCandidate, providers, index, priority, false, false);
            return;
        }
        provider.search(operation.query, priority, (candidate, failed) -> {
            if (isCompleted(operation)) return;
            if (candidate == null) {
                MetadataCache.putMiss(provider.id(), operation.query.key);
                resolveProvider(operation, providers, index + 1, priority);
                return;
            }
            long ttl = MediaMetadataSetting.getCacheTtlMillis();
            MetadataCache.putSearch(provider.id(), operation.query.key, candidate);
            MetadataCache.putMapping(provider.id(), operation.query.key, candidate, ttl);
            fetchDetail(operation, provider, candidate, providers, index, priority, false, false);
        });
    }

    private void fetchDetail(LoadOperation operation, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority, boolean forceNetwork, boolean hadCached) {
        if (isCompleted(operation)) return;
        String detailKey = MetadataCache.detailKey(provider.id(), mapping.externalId);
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
        if (!forceNetwork && MetadataCache.hasFreshMiss(provider.id(), operation.query.key)) {
            if (cachedNow) finish(operation);
            else resolveProvider(operation, providers, index + 1, priority);
            return;
        }
        boolean hadCachedFinal = hadCached;
        provider.detail(operation.query, mapping.externalId, priority, (metadata, failed) -> {
            if (isCompleted(operation)) return;
            if (metadata == null) {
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
}
