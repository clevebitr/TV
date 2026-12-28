package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 影视资料补全入口：管理来源注册、操作生命周期（令牌/取消/回调投递）、候选面板与刮削状态快照；
 * 单次任务的阶段顺序与请求执行统一由 {@link MetadataScrapeChain} 负责。
 */
final class MetadataEnrichmentOrchestrator {

    /** 请求模式。 */
    enum Mode {
        /** 自动补全与预取：命中缓存即返回，未命中按主源顺序回退。 */
        AUTO,
        /** 手动刷新：优先重拉当前主源详情并重新聚合。 */
        REFRESH,
        /** 刮削面板：将指定来源自动匹配并锁定为主来源后拉取详情与聚合。 */
        SET_PRIMARY,
        /** 刮削面板：指定来源按步骤重试，按当前角色写回或并入。 */
        RETRY_PROVIDER,
        /** 刮削面板：保留当前主来源与详情，按最新条目配置重新聚合候补。 */
        REAGGREGATE
    }

    /** 条目当前缓存解析结果：来源、映射、详情与是否新鲜。 */
    static final class CurrentState {

        final MetadataProvider provider;
        final MetadataCandidate mapping;
        final MediaMetadata metadata;
        final boolean fresh;
        final String primaryProviderId;

        CurrentState(MetadataProvider provider, MetadataCandidate mapping, MediaMetadata metadata, boolean fresh, String primaryProviderId) {
            this.provider = provider;
            this.mapping = mapping;
            this.metadata = metadata;
            this.fresh = fresh;
            this.primaryProviderId = primaryProviderId == null ? "" : primaryProviderId;
        }
    }

    private static final String TAG = "MetadataEnrichmentOrchestrator";

    private final Object lock = new Object();
    private final Map<String, MetadataOperation> operations = new HashMap<>();
    private final List<MetadataCandidatePanel> panels = new ArrayList<>();
    private final AtomicLong operationIds = new AtomicLong();
    private final AtomicLong panelSessions = new AtomicLong();
    /** 各条目每个来源最近一次结果状态，供面板与任务失败记录共用。 */
    private final MetadataSourceDiagnostics diagnostics = new MetadataSourceDiagnostics();

    private final MetadataProvider douban = new DoubanProvider();
    private final MetadataProvider tmdb = new TmdbProvider();
    private final MetadataProvider omdb = new OmdbProvider();
    private final MetadataProvider bangumi = new BangumiProvider();
    private final MetadataProvider aniList = new AniListProvider();
    private final MetadataProvider tvMaze = new TvMazeProvider();
    private final MetadataProvider wikidata = new WikidataProvider();
    private final List<MetadataProvider> providers = List.of(douban, tmdb, omdb, bangumi, aniList, tvMaze, wikidata);

    // ---------------------------------------------------------------- 公开入口

    void load(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag, RequestScheduler.Priority priority) {
        start(vod, callback, tag, priority, Mode.AUTO, null, null);
    }

    void refresh(Vod vod, MediaMetadataService.Callback callback) {
        start(vod, callback, null, RequestScheduler.Priority.MANUAL, Mode.REFRESH, null, null);
    }

    void retryProvider(Vod vod, String providerId, ScrapeStep step, MediaMetadataService.Callback callback) {
        retryProvider(vod, providerId, step, callback, null);
    }

    void retryProvider(Vod vod, String providerId, ScrapeStep step, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.RETRY_PROVIDER, providerId, step == null ? ScrapeStep.ALL : step);
    }

    void setPrimarySource(Vod vod, String providerId, MediaMetadataService.Callback callback) {
        setPrimarySource(vod, providerId, callback, null);
    }

    void setPrimarySource(Vod vod, String providerId, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        if (providerId == null || providerId.trim().isEmpty()) {
            postEmpty(callback);
            return;
        }
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.SET_PRIMARY, providerId.trim(), null);
    }

    void reaggregate(Vod vod, MediaMetadataService.Callback callback) {
        reaggregate(vod, callback, null);
    }

    void reaggregate(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.REAGGREGATE, null, null);
    }

    /** 手动选定候选条目：写入锁定与映射后拉取详情，之后自动匹配与刷新都不会覆盖。 */
    void select(Vod vod, MediaCandidate candidate, MediaMetadataService.Callback callback) {
        select(vod, candidate, callback, null);
    }

    void select(Vod vod, MediaCandidate candidate, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        if (candidate == null) {
            postEmpty(callback);
            return;
        }
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid()) {
            postEmpty(callback);
            return;
        }
        MetadataCandidate mapping = candidate.toMapping();
        mapping.manual = true;
        // 查询自带季号时以查询为准，保证写入与读取的详情缓存键一致
        mapping.season = query.season > 0 ? query.season : candidate.getSeason();
        MetadataCache.putManualBinding(query, mapping, MediaMetadataSetting.getCacheTtlMillis());
        discardOperation(query.key);
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.AUTO, null, null);
    }

    /** 刮削面板：异步读取条目配置、来源状态、当前资料与字段来源，结果在主线程回调。 */
    void scrapeState(Vod vod, MediaMetadataService.ScrapeStateCallback callback) {
        if (callback == null) return;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid()) {
            App.post(() -> {
                try {
                    callback.onResult(null);
                } catch (Exception e) {
                    Log.w(TAG, "刮削状态空回调异常", e);
                }
            });
            return;
        }
        Task.execute(() -> {
            ScrapeState state = null;
            try {
                state = buildScrapeState(query);
            } catch (Exception e) {
                Log.w(TAG, "读取刮削状态异常: " + query.key, e);
            }
            ScrapeState snapshot = state;
            App.post(() -> {
                try {
                    callback.onResult(snapshot);
                } catch (Exception e) {
                    Log.w(TAG, "刮削状态回调异常", e);
                }
            });
        });
    }

    /** 保存条目级刮削配置并回传当前缓存资料，不主动发网络请求。 */
    void saveScrapeConfig(Vod vod, ScrapeConfig config, MediaMetadataService.Callback callback) {
        if (callback == null) return;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid()) {
            postEmpty(callback);
            return;
        }
        ScrapeConfig snapshot = config == null ? null : config.copy();
        Task.execute(() -> {
            try {
                if (snapshot == null) MetadataCache.deleteItemConfig(query);
                else MetadataCache.putItemConfig(query, snapshot);
            } catch (Exception e) {
                Log.w(TAG, "保存条目刮削配置异常: " + query.key, e);
            }
            MediaMetadata metadata = null;
            try {
                metadata = resolveCurrent(query).metadata;
            } catch (Exception e) {
                Log.w(TAG, "读取条目当前资料异常: " + query.key, e);
            }
            MediaMetadata result = metadata;
            App.post(() -> {
                try {
                    callback.onResult(result);
                    callback.onComplete();
                } catch (Exception e) {
                    Log.w(TAG, "保存配置回调异常", e);
                }
            });
        });
    }

    /** 清除条目锁定/配置/映射/搜索未命中与相关详情缓存，再按 AUTO 重新自动刮削。 */
    void resetEntry(Vod vod, MediaMetadataService.Callback callback) {
        resetEntry(vod, callback, null);
    }

    void resetEntry(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid() || !MediaMetadataSetting.isEnrichEnabled()) {
            postEmpty(callback);
            return;
        }
        discardOperation(query.key);
        Task.execute(() -> {
            try {
                clearEntryCaches(query);
            } catch (Exception e) {
                Log.w(TAG, "清理条目缓存异常: " + query.key, e);
            }
            diagnostics.clear(query.key);
            start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.AUTO, null, null);
        });
    }

    /** 汇总全部启用数据源的候选条目，供手动选择面板使用。 */
    void candidates(Vod vod, @Nullable String keyword, MediaMetadataService.CandidatesCallback callback) {
        candidates(vod, keyword, callback, null);
    }

    void candidates(Vod vod, @Nullable String keyword, MediaMetadataService.CandidatesCallback callback, @Nullable Object tag) {
        if (callback == null) return;
        VodQuery query = keyword == null || keyword.trim().isEmpty() ? VodQuery.from(vod) : VodQuery.fromKeyword(vod, keyword);
        if (!query.isValid()) {
            App.post(() -> {
                try {
                    callback.onResult(Collections.emptyList());
                    callback.onComplete();
                } catch (Exception e) {
                    Log.w(TAG, "候选面板空回调异常", e);
                }
            });
            return;
        }
        List<MetadataProvider> available = new ArrayList<>();
        for (MetadataProvider provider : providers) if (provider.isAvailable()) available.add(provider);
        if (available.isEmpty()) {
            App.post(() -> {
                try {
                    callback.onResult(Collections.emptyList());
                    callback.onComplete();
                } catch (Exception e) {
                    Log.w(TAG, "候选面板空回调异常", e);
                }
            });
            return;
        }
        MetadataCandidatePanel panel = new MetadataCandidatePanel(this, query, available, callback, panelSessions.incrementAndGet(), tag);
        List<MetadataCandidatePanel> previous = new ArrayList<>();
        synchronized (lock) {
            for (MetadataCandidatePanel old : panels) {
                if (old.queryKey().equals(query.key)) previous.add(old);
            }
            panels.removeAll(previous);
            panels.add(panel);
        }
        for (MetadataCandidatePanel old : previous) old.cancel();
        panel.start();
    }

    void cancel(@Nullable Object tag) {
        if (tag == null) return;
        List<MetadataOperation> currentOps;
        List<MetadataCandidatePanel> currentPanels;
        synchronized (lock) {
            currentOps = new ArrayList<>(operations.values());
            currentPanels = new ArrayList<>(panels);
        }
        List<MetadataOperation> discarded = new ArrayList<>();
        for (MetadataOperation operation : currentOps) {
            if (tag instanceof String && operation.query.key.equals(tag)) {
                discarded.add(operation);
                continue;
            }
            if (operation.cancelListener(tag)) discarded.add(operation);
        }
        for (MetadataOperation operation : discarded) {
            synchronized (lock) {
                if (operations.get(operation.query.key) == operation) operations.remove(operation.query.key);
            }
            abortOperation(operation);
        }
        for (MetadataCandidatePanel panel : currentPanels) {
            if (panel.matchesTag(tag)) panel.cancel();
        }
    }

    void clearCache() {
        diagnostics.clearAll();
        MetadataCache.clear();
    }

    // ---------------------------------------------------------------- 操作注册与回调投递

    private void start(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag, RequestScheduler.Priority priority, Mode mode, @Nullable String retryProviderId, @Nullable ScrapeStep retryStep) {
        if (callback == null) return;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid() || !MediaMetadataSetting.isEnrichEnabled()) {
            postEmpty(callback);
            return;
        }
        MetadataOperation.Listener listener = new MetadataOperation.Listener(callback, tag);
        MetadataOperation operation;
        MetadataOperation discarded = null;
        boolean created = false;
        MediaMetadata replay = null;
        synchronized (lock) {
            MetadataOperation existing = operations.get(query.key);
            if (existing != null && (existing.isAborted() || mode != Mode.AUTO)) {
                discarded = operations.remove(query.key);
                existing = null;
            }
            if (existing == null) {
                operation = new MetadataOperation(operationIds.incrementAndGet(), query, mode, priority, retryProviderId, retryStep);
                operations.put(query.key, operation);
                created = true;
            } else {
                operation = existing;
            }
            synchronized (operation.stateLock) {
                operation.listeners.add(listener);
                // 加入在跑任务时先回放当前最新结果，避免后到的监听器等待异步阶段而饿死
                if (!created && operation.emitted) replay = operation.draft != null ? operation.draft : operation.cachedMetadata;
            }
        }
        if (discarded != null) abortOperation(discarded);
        if (replay != null) deliverOne(listener, replay);
        if (created) {
            if (mode == Mode.AUTO || mode == Mode.REFRESH) diagnostics.clear(query.key);
            Task.execute(() -> new MetadataScrapeChain(this, operation).run());
        }
    }

    private void abortOperation(MetadataOperation operation) {
        operation.cancelAll();
        cancelSearchRequests(operation);
    }

    /** 取消该条目在各来源的搜索请求（含 Wikidata 实体查询），不取消别名缓存与详情请求。 */
    private void cancelSearchRequests(MetadataOperation operation) {
        if (operation == null) return;
        List<String> keys = new ArrayList<>(2);
        if (operation.query.key != null && !operation.query.key.isEmpty()) keys.add(operation.query.key);
        VodQuery detailQuery;
        synchronized (operation.stateLock) {
            detailQuery = operation.detailQuery;
        }
        if (detailQuery != null && detailQuery.key != null && !detailQuery.key.isEmpty() && !keys.contains(detailQuery.key)) keys.add(detailQuery.key);
        if (keys.isEmpty()) return;
        RequestScheduler scheduler = RequestScheduler.get();
        for (MetadataProvider provider : providers) {
            for (String key : keys) scheduler.cancelPrefix(provider.id(), MetadataCache.searchPrefix(key));
        }
        for (String key : keys) scheduler.cancelPrefix(WikidataProvider.ID, MetadataCache.searchEntitiesPrefix(key));
    }

    private void discardOperation(String key) {
        MetadataOperation discarded;
        synchronized (lock) {
            discarded = operations.remove(key);
        }
        if (discarded != null) abortOperation(discarded);
    }

    void removeOperation(MetadataOperation operation) {
        synchronized (lock) {
            if (operations.get(operation.query.key) == operation) operations.remove(operation.query.key);
        }
    }

    void removePanel(MetadataCandidatePanel panel) {
        synchronized (lock) {
            panels.remove(panel);
        }
    }

    void deliverResult(MetadataOperation operation, @Nullable MediaMetadata metadata) {
        if (metadata == null) return;
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) deliverOne(listener, metadata);
    }

    void deliverNull(MetadataOperation operation) {
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) deliverOne(listener, null);
    }

    void deliverSupplementing(MetadataOperation operation) {
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) deliverSupplementing(listener);
    }

    void deliverSupplementFinished(MetadataOperation operation) {
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) deliverSupplementFinished(listener);
    }

    /** 按来源 id 列表回传失败来源的显示名，回调语义与旧实现保持一致。 */
    void deliverFailed(MetadataOperation operation, List<String> providerIds) {
        List<String> names = sourceNames(providerIds);
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) deliverFailed(listener, names);
    }

    void deliverComplete(MetadataOperation operation) {
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) deliverComplete(listener);
    }

    private List<String> sourceNames(List<String> providerIds) {
        List<String> names = new ArrayList<>();
        for (String id : providerIds) {
            String name = sourceName(id);
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        }
        return names;
    }

    private void deliverOne(MetadataOperation.Listener listener, @Nullable MediaMetadata metadata) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onResult(metadata);
            } catch (Exception e) {
                Log.w(TAG, "资料结果回调异常", e);
            }
        });
    }

    private void deliverSupplementing(MetadataOperation.Listener listener) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onSupplementing();
            } catch (Exception e) {
                Log.w(TAG, "补位中回调异常", e);
            }
        });
    }

    private void deliverSupplementFinished(MetadataOperation.Listener listener) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onSupplementFinished();
            } catch (Exception e) {
                Log.w(TAG, "补位结束回调异常", e);
            }
        });
    }

    private void deliverFailed(MetadataOperation.Listener listener, List<String> sources) {
        if (listener == null || listener.cancelled) return;
        List<String> snapshot = new ArrayList<>(sources);
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onFailed(snapshot);
            } catch (Exception e) {
                Log.w(TAG, "补全失败回调异常", e);
            }
        });
    }

    private void deliverComplete(MetadataOperation.Listener listener) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onComplete();
            } catch (Exception e) {
                Log.w(TAG, "完成回调异常", e);
            }
        });
    }

    /** 提前结束的空结果也要通知 onComplete，避免调用方一直占位或永久持有请求状态。 */
    private void postEmpty(MediaMetadataService.Callback callback) {
        App.post(() -> {
            try {
                callback.onResult(null);
                callback.onComplete();
            } catch (Exception e) {
                Log.w(TAG, "回传空结果异常", e);
            }
        });
    }

    // ---------------------------------------------------------------- 来源与策略访问

    List<MetadataProvider> allProviders() {
        return providers;
    }

    MetadataSourceDiagnostics diagnostics() {
        return diagnostics;
    }

    List<MetadataProvider> primaryOrder(VodQuery query) {
        return MetadataEnrichmentPolicy.primaryOrder(query, providers, MetadataCache.getPreferredProvider(query.key));
    }

    @Nullable
    MetadataProvider providerById(@Nullable String providerId) {
        if (providerId == null || providerId.isEmpty()) return null;
        for (MetadataProvider provider : providers) if (provider.id().equals(providerId)) return provider;
        return null;
    }

    String sourceName(@Nullable String providerId) {
        MetadataProvider provider = providerById(providerId);
        if (provider != null) return provider.sourceName();
        return providerId == null ? "" : providerId;
    }

    private MetadataProviderState stateOf(MetadataProvider provider) {
        if (provider.requiresKey() && !provider.hasKey()) return MetadataProviderState.MISSING_KEY;
        if (!provider.isAvailable()) return MetadataProviderState.DISABLED;
        return MetadataProviderState.AVAILABLE;
    }

    // ---------------------------------------------------------------- 缓存解析与状态快照

    /** 只读缓存：依次检查条目锁定、条目映射与原映射详情，不发起网络请求。 */
    @Nullable
    MediaMetadata peekCached(Vod vod) {
        if (vod == null || !MediaMetadataSetting.isEnrichEnabled()) return null;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid()) return null;
        MetadataCandidate lock = MetadataCache.getLockCandidate(query);
        if (lock != null && lock.provider != null && lock.externalId != null) {
            MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(lock.provider, lock.externalId, effectiveSeason(query, lock)));
            MediaMetadata cached = MetadataCache.parseDetail(entry);
            if (cached != null) return cached;
        }
        List<MetadataProvider> ordered = primaryOrder(query);
        CacheHit itemHit = findItemMapHit(query, ordered);
        if (itemHit != null) return itemHit.metadata;
        CacheHit hit = findMappingDetail(query, ordered);
        return hit == null ? null : hit.metadata;
    }

    private CacheHit findMappingDetail(VodQuery query, List<MetadataProvider> ordered) {
        long now = System.currentTimeMillis();
        for (MetadataProvider provider : ordered) {
            MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), query.key));
            MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
            if (mapping == null || !MetadataCandidateEvaluator.isCandidateAdmissible(query, mapping)) continue;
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

    @Nullable
    private CacheHit findItemMapHit(VodQuery query, List<MetadataProvider> ordered) {
        MetadataCandidate binding = MetadataCache.getItemMapBinding(query);
        if (binding == null) return null;
        MetadataProvider provider = null;
        for (MetadataProvider item : ordered) {
            if (item.id().equals(binding.provider)) {
                provider = item;
                break;
            }
        }
        if (provider == null) return null;
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(provider.id(), binding.externalId, effectiveSeason(query, binding)));
        MediaMetadata metadata = MetadataCache.parseDetail(detailEntry);
        if (metadata == null) return null;
        CacheHit hit = new CacheHit();
        hit.provider = provider;
        hit.mapping = binding;
        hit.metadata = metadata;
        hit.fresh = detailEntry.isFresh(System.currentTimeMillis());
        return hit;
    }

    /** 解析当前条目缓存：锁定详情 → 条目映射 → queryKey 映射，并给出当前主来源。 */
    CurrentState resolveCurrent(VodQuery query) {
        MetadataCandidate lock = MetadataCache.getLockCandidate(query);
        String lockId = lock != null && lock.provider != null && !lock.provider.trim().isEmpty() ? lock.provider : "";
        if (lock != null && !lockId.isEmpty() && lock.externalId != null && !lock.externalId.isEmpty()) {
            MetadataProvider lockProvider = providerById(lockId);
            if (lockProvider != null) {
                MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(lockProvider.id(), lock.externalId, effectiveSeason(query, lock)));
                MediaMetadata cached = MetadataCache.parseDetail(entry);
                if (cached != null) return new CurrentState(lockProvider, lock, cached, entry.isFresh(System.currentTimeMillis()), lockId);
            }
        }
        List<MetadataProvider> ordered = primaryOrder(query);
        CacheHit itemHit = findItemMapHit(query, ordered);
        if (itemHit != null) return new CurrentState(itemHit.provider, itemHit.mapping, itemHit.metadata, itemHit.fresh, lockId.isEmpty() ? itemHit.provider.id() : lockId);
        CacheHit hit = findMappingDetail(query, ordered);
        if (hit != null) return new CurrentState(hit.provider, hit.mapping, hit.metadata, hit.fresh, lockId.isEmpty() ? hit.provider.id() : lockId);
        String primaryId = lockId;
        if (primaryId.isEmpty()) {
            String preferred = MetadataCache.getPreferredProvider(query.key);
            if (preferred != null && !preferred.isEmpty() && providerById(preferred) != null) primaryId = preferred;
            else if (!ordered.isEmpty()) primaryId = ordered.get(0).id();
        }
        MetadataProvider provider = primaryId.isEmpty() ? null : providerById(primaryId);
        return new CurrentState(provider, lock, null, false, primaryId);
    }

    @Nullable
    MetadataCandidate resolveProviderMapping(VodQuery query, MetadataProvider provider, @Nullable CurrentState current) {
        if (provider == null) return null;
        MetadataCandidate lock = MetadataCache.getLockCandidate(query);
        if (matchesProvider(lock, provider.id()) && !isBlank(lock.externalId)) return lock;
        MetadataCandidate itemMap = MetadataCache.getItemMapBinding(query);
        if (matchesProvider(itemMap, provider.id()) && !isBlank(itemMap.externalId)) return itemMap;
        MetadataCandidate fresh = MetadataCache.getFreshMapping(query, provider.id());
        if (fresh != null) return fresh;
        MetadataCandidate stored = MetadataCache.getMappingCandidate(query, provider.id());
        if (stored != null && MetadataCandidateEvaluator.isCandidateAdmissible(query, stored)) return stored;
        if (current != null && current.mapping != null && matchesProvider(current.mapping, provider.id())) return current.mapping;
        return null;
    }

    private static boolean matchesProvider(@Nullable MetadataCandidate candidate, String providerId) {
        return candidate != null && providerId != null && providerId.equals(candidate.provider);
    }

    private static int effectiveSeason(VodQuery query, @Nullable MetadataCandidate mapping) {
        if (mapping != null && mapping.season > 0) return mapping.season;
        return query == null ? 0 : query.season;
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

    /** 汇总 Provider 可用性、条目配置角色/顺序、最近诊断、能力与字段贡献，供刮削面板展示。 */
    private ScrapeState buildScrapeState(VodQuery query) {
        ScrapeConfig config = MetadataCache.getItemConfig(query);
        CurrentState current = resolveCurrent(query);
        MediaMetadata metadata = current.metadata;
        String primaryId = current.primaryProviderId;
        if (primaryId.isEmpty() && metadata != null) primaryId = metadata.getProvider();
        MetadataProvider primaryProvider = providerById(primaryId);
        List<MetadataProvider> ordered = primaryOrder(query);
        List<MetadataProvider> secondaries;
        if (config != null) {
            secondaries = MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, ordered, providers, MetadataEnrichmentPolicy.supplementPriorities(query, metadata), config);
        } else if (primaryProvider != null) {
            secondaries = MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, ordered, providers, MetadataEnrichmentPolicy.supplementPriorities(query, metadata), null);
        } else {
            secondaries = Collections.emptyList();
        }
        Map<String, Integer> orderIndex = new HashMap<>();
        for (int i = 0; i < secondaries.size(); i++) orderIndex.put(secondaries.get(i).id(), i);
        Map<String, String> fieldSources = metadata == null ? Collections.emptyMap() : metadata.getFieldSources();
        Map<String, List<String>> fieldsByProvider = new HashMap<>();
        for (String key : MediaMetadata.TRACKED_FIELDS) {
            String providerId = fieldSources.get(key);
            if (isBlank(providerId)) continue;
            String trimmed = providerId.trim();
            List<String> list = fieldsByProvider.get(trimmed);
            if (list == null) {
                list = new ArrayList<>();
                fieldsByProvider.put(trimmed, list);
            }
            list.add(key);
        }
        Map<String, MetadataSourceDiagnostics.Status> snapshot = diagnostics.snapshot(query.key);
        List<ScrapeSourceInfo> sources = new ArrayList<>();
        for (MetadataProvider provider : providers) {
            String id = provider.id();
            MetadataProviderState state = stateOf(provider);
            boolean primary = id.equals(primaryId);
            Integer index = orderIndex.get(id);
            ScrapeSourceInfo.Role role;
            if (primary) role = ScrapeSourceInfo.Role.PRIMARY;
            else if (state != MetadataProviderState.AVAILABLE) role = ScrapeSourceInfo.Role.DISABLED;
            else if (index != null) role = ScrapeSourceInfo.Role.SECONDARY;
            else role = ScrapeSourceInfo.Role.INACTIVE;
            int secondaryOrder = role == ScrapeSourceInfo.Role.SECONDARY && index != null ? index : -1;
            boolean enabled = state == MetadataProviderState.AVAILABLE && (primary || role == ScrapeSourceInfo.Role.SECONDARY);
            MetadataSourceDiagnostics.Status diagnostic = snapshot.get(id);
            ScrapeSourceInfo.Status status;
            if (diagnostic != null) {
                status = toScrapeStatus(diagnostic.getState());
            } else if (state == MetadataProviderState.MISSING_KEY) {
                status = ScrapeSourceInfo.Status.MISSING_KEY;
            } else if (state == MetadataProviderState.DISABLED) {
                status = ScrapeSourceInfo.Status.DISABLED;
            } else {
                status = ScrapeSourceInfo.Status.UNKNOWN;
            }
            boolean lastFailed = diagnostic != null && diagnostic.isFailure();
            List<String> fields = fieldsByProvider.get(id);
            sources.add(new ScrapeSourceInfo(id, provider.sourceName(), state, role, secondaryOrder, enabled, provider.capabilities(), lastFailed, status, fields));
        }
        return new ScrapeState(primaryId, primaryId.isEmpty() ? "" : sourceName(primaryId), config != null && config.isOverrideExisting(), sources, metadata);
    }

    private static ScrapeSourceInfo.Status toScrapeStatus(MetadataSourceDiagnostics.State state) {
        if (state == null) return ScrapeSourceInfo.Status.UNKNOWN;
        switch (state) {
            case OK:
                return ScrapeSourceInfo.Status.OK;
            case NO_RESULT:
                return ScrapeSourceInfo.Status.NO_RESULT;
            case SEARCH_FAILED:
                return ScrapeSourceInfo.Status.SEARCH_FAILED;
            case DETAIL_FAILED:
                return ScrapeSourceInfo.Status.DETAIL_FAILED;
            case DISABLED:
                return ScrapeSourceInfo.Status.DISABLED;
            case MISSING_KEY:
                return ScrapeSourceInfo.Status.MISSING_KEY;
            default:
                return ScrapeSourceInfo.Status.UNKNOWN;
        }
    }

    /** 清除条目锁定、配置、映射、搜索未命中与这些映射/锁定指向的详情缓存。 */
    private void clearEntryCaches(VodQuery query) {
        List<String> ids = new ArrayList<>(providers.size());
        for (MetadataProvider provider : providers) ids.add(provider.id());
        Set<String> detailKeys = new HashSet<>();
        addDetailKeysFor(detailKeys, query, MetadataCache.getLockCandidate(query));
        addDetailKeysFor(detailKeys, query, MetadataCache.getLock(query.key));
        if (!isBlank(query.itemKey)) {
            addDetailKeysFor(detailKeys, query, MetadataCache.getItemLock(query.itemKey));
            addDetailKeysFor(detailKeys, query, MetadataCache.getItemMap(query.itemKey));
        }
        for (String id : ids) addDetailKeysFor(detailKeys, query, MetadataCache.getMappingCandidate(query, id));
        MediaMetadata currentMetadata = resolveCurrent(query).metadata;
        if (currentMetadata != null && !isBlank(currentMetadata.getProvider()) && !isBlank(currentMetadata.getExternalId())) {
            MetadataCandidate direct = new MetadataCandidate();
            direct.provider = currentMetadata.getProvider();
            direct.externalId = currentMetadata.getExternalId();
            direct.season = currentMetadata.getSeason();
            addDetailKeysFor(detailKeys, query, direct);
        }
        MetadataCache.deleteItemConfig(query);
        MetadataCache.deletePreferred(query.key);
        MetadataCache.clearLock(query.key);
        if (!isBlank(query.itemKey)) {
            MetadataCache.deleteItemLock(query.itemKey);
            MetadataCache.deleteItemMap(query.itemKey);
        }
        MetadataCache.clearQuery(query.key, ids);
        for (String key : detailKeys) MetadataCache.delete(key);
    }

    private static void addDetailKeysFor(Set<String> keys, VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null || isBlank(candidate.provider) || isBlank(candidate.externalId)) return;
        String providerId = candidate.provider.trim();
        String externalId = candidate.externalId.trim();
        int season = candidate.season > 0 ? candidate.season : (query == null ? 0 : query.season);
        keys.add(MetadataCache.detailKey(providerId, externalId, season));
        if (query != null && query.season > 0) keys.add(MetadataCache.detailKey(providerId, externalId, query.season));
        if (candidate.season > 0) keys.add(MetadataCache.detailKey(providerId, externalId, candidate.season));
    }
}
