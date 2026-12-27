package com.fongmi.android.tv.metadata;

import android.util.Log;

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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 影视资料补全任务编排器：统一管理请求模式、Provider 顺序与能力缺口、失败来源记录、
 * 缓存读写、single-flight、看门狗、取消与主线程回调，Service 与聚合不再各写一套流程。
 */
final class MetadataEnrichmentOrchestrator {

    /** 请求模式。 */
    enum Mode {
        /** 自动补全与预取：命中缓存即返回，未命中按主源顺序回退。 */
        AUTO,
        /** 手动刷新：丢弃在跑的旧任务，优先重拉当前主源详情并重新聚合，不换源。 */
        REFRESH,
        /** 指定源重试：只刷新该来源的搜索/映射/未命中与详情，失败可回落其它来源。 */
        RETRY_FROM_PROVIDER
    }

    private static final String TAG = "MetadataEnrichmentOrchestrator";
    private static final int CANDIDATE_LIMIT = 30;

    private final Object lock = new Object();
    private final Map<String, LoadOperation> operations = new HashMap<>();
    /** 各条目每个来源最近一次结果状态，失败来源面板与任务失败记录共用这一份持久状态。 */
    private final MetadataSourceDiagnostics diagnostics = new MetadataSourceDiagnostics();
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "metadata-load");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "metadata-orchestrator-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    private final MetadataProvider tmdb = new TmdbProvider();
    private final MetadataProvider omdb = new OmdbProvider();
    private final MetadataProvider bangumi = new BangumiProvider();
    private final MetadataProvider aniList = new AniListProvider();
    private final MetadataProvider tvMaze = new TvMazeProvider();
    private final MetadataProvider wikidata = new WikidataProvider();
    private final MetadataProvider douban = new DoubanProvider();

    void load(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag, RequestScheduler.Priority priority) {
        start(vod, callback, tag, priority, Mode.AUTO, null);
    }

    void refresh(Vod vod, MediaMetadataService.Callback callback) {
        start(vod, callback, null, RequestScheduler.Priority.MANUAL, Mode.REFRESH, null);
    }

    /** 指定来源重试：只刷新该来源的搜索、映射、未命中与详情，失败保留旧资料并回报失败。 */
    void retryFrom(Vod vod, String providerId, MediaMetadataService.Callback callback) {
        VodQuery query = VodQuery.from(vod);
        // 指定源重试开始前清掉条目映射，避免旧绑定继续命中；保留手动条目锁定，成功后由详情写回新映射
        if (query.isValid() && MediaMetadataSetting.isEnrichEnabled() && !query.itemKey.isEmpty()) MetadataCache.deleteItemMap(query.itemKey);
        start(vod, callback, null, RequestScheduler.Priority.MANUAL, Mode.RETRY_FROM_PROVIDER, providerId);
    }

    /** 手动选定候选条目：写入锁定与映射后拉取详情，之后自动匹配与刷新都不会覆盖。 */
    void select(Vod vod, MediaCandidate candidate, MediaMetadataService.Callback callback) {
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
        // 用户手动选定的候选显式标记为可信，后续准入校验据此放行
        mapping.manual = true;
        // 查询自带季号时以查询为准，保证写入与读取的详情缓存键一致
        mapping.season = query.season > 0 ? query.season : candidate.getSeason();
        MetadataCache.putManualBinding(query, mapping, MediaMetadataSetting.getCacheTtlMillis());
        discardOperation(query.key);
        start(vod, callback, null, RequestScheduler.Priority.MANUAL, Mode.AUTO, null);
    }

    /** 汇总全部启用数据源的候选条目，供手动选择面板使用。 */
    void candidates(Vod vod, @Nullable String keyword, MediaMetadataService.CandidatesCallback callback) {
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
        // 同一次面板请求共享一次别名解析，避免每个来源各自重复走解析链
        AliasResolver aliasResolver = new AliasResolver(query.searchKeyword(), query.year, query.mediaType);
        for (MetadataProvider provider : providers) requestCandidates(provider, query, aliasResolver, accepted, seen, failedSources, stateLock, pending, version, callback);
    }

    void cancel(Object tag) {
        if (tag == null) return;
        synchronized (lock) {
            if (tag instanceof String) {
                LoadOperation operation = operations.get(tag);
                if (operation != null) operation.cancelAll();
            }
            for (LoadOperation operation : operations.values()) operation.cancel(tag);
        }
    }

    void clearCache() {
        diagnostics.clearAll();
        MetadataCache.clear();
    }

    /** 供指定源重试面板展示的来源、状态与上次失败标记。 */
    List<MetadataProviderInfo> providerInfos(Vod vod) {
        VodQuery query = VodQuery.from(vod);
        Set<String> failed = query.isValid() ? diagnostics.failedProviders(query.key) : Collections.emptySet();
        List<MetadataProviderInfo> infos = new ArrayList<>();
        for (MetadataProvider provider : allProviders()) {
            infos.add(new MetadataProviderInfo(provider.id(), provider.sourceName(), stateOf(provider), provider.capabilities(), failed.contains(provider.id())));
        }
        return infos;
    }

    private MetadataProviderInfo.State stateOf(MetadataProvider provider) {
        if (provider.requiresKey() && !provider.hasKey()) return MetadataProviderInfo.State.MISSING_KEY;
        if (!provider.isAvailable()) return MetadataProviderInfo.State.DISABLED;
        return MetadataProviderInfo.State.AVAILABLE;
    }

    private void start(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag, RequestScheduler.Priority priority, Mode mode, @Nullable String retryProviderId) {
        if (callback == null) return;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid() || !MediaMetadataSetting.isEnrichEnabled()) {
            postEmpty(callback);
            return;
        }
        Listener listener = new Listener(callback, tag);
        LoadOperation operation;
        LoadOperation discarded = null;
        boolean created = false;
        MediaMetadata snapshot = null;
        synchronized (lock) {
            operation = operations.get(query.key);
            // 刷新与指定源重试不复用正在进行的旧任务：先丢弃再重建，旧任务的晚到结果不再写缓存或回调
            if (mode != Mode.AUTO && operation != null) {
                discarded = discardLocked(query.key);
                operation = null;
            }
            if (operation == null) {
                operation = new LoadOperation(query, mode, priority, retryProviderId);
                operations.put(query.key, operation);
                created = true;
            }
            operation.listeners.add(listener);
            // 加入在跑任务时先回放当前最新结果，避免后到的监听器等待异步增强或剧照回退而被饿死
            if (!created && operation.emitted) {
                snapshot = operation.latest.get();
                if (snapshot == null && operation.cachedEmitted) snapshot = operation.cachedMetadata;
            }
        }
        // 取消调度器请求必须离开编排器 lock，避免与调度器回调形成锁等待
        if (discarded != null) cancelSearchRequests(discarded);
        if (snapshot != null) deliverOne(listener, snapshot);
        if (created) {
            // 新一轮任务开始即刷新该条目的诊断状态，面板上的「上次失败」始终反映最近一次尝试
            diagnostics.clear(query.key);
            LoadOperation target = operation;
            executor.execute(() -> runLoad(target, priority, mode, retryProviderId));
        }
    }

    private void runLoad(LoadOperation operation, RequestScheduler.Priority priority, Mode mode, @Nullable String retryProviderId) {
        try {
            if (isAborted(operation)) return;
            if (!MediaMetadataSetting.isEnrichEnabled()) {
                finishMain(operation);
                return;
            }
            List<MetadataProvider> providers;
            MetadataProvider retryProvider = null;
            if (mode == Mode.RETRY_FROM_PROVIDER) {
                retryProvider = providerById(retryProviderId);
                if (retryProvider == null || !retryProvider.isAvailable()) {
                    // 目标来源当前不可用（被关闭或未配置 Key），按常规流程回落并回报失败
                    recordUnavailableFailure(operation, retryProviderId, retryProvider);
                    providers = MetadataEnrichmentPolicy.primaryOrder(operation.query, allProviders(), null);
                } else {
                    providers = MetadataEnrichmentPolicy.retryOrder(operation.query, retryProvider, allProviders());
                }
            } else {
                // 指定源重试成功后写入的主源偏好只影响顺序，不锁死来源
                String preferred = MetadataCache.getPreferredProvider(operation.query.key);
                providers = MetadataEnrichmentPolicy.primaryOrder(operation.query, allProviders(), preferred);
            }
            if (providers.isEmpty()) {
                finishMain(operation);
                return;
            }
            if (mode == Mode.RETRY_FROM_PROVIDER) {
                // 只清指定来源的搜索/映射/未命中缓存，其它来源的缓存与已展示资料都不受影响
                if (retryProvider != null) MetadataCache.clearProviderQuery(retryProvider.id(), operation.query.key);
                resolveProvider(operation, providers, 0, priority, retryProvider);
                return;
            }
            LockHit lockHit = MetadataCache.findLockHit(operation.query, providers);
            if (lockHit != null) {
                runLocked(operation, lockHit, providers, priority, mode == Mode.REFRESH);
                return;
            }
            CacheHit hit = findCachedDetail(operation.query, providers);
            if (hit != null) {
                emitCached(operation, hit.metadata);
                if (hit.fresh && mode != Mode.REFRESH) {
                    finishMain(operation);
                    return;
                }
                int index = providers.indexOf(hit.provider);
                fetchDetail(new DetailRequest(operation, hit.provider, hit.mapping, providers, index, priority, mode == Mode.REFRESH, true, false, null, MetadataSearchEngine.roundFromMapping(hit.mapping, operation.query)));
                return;
            }
            if (mode == Mode.REFRESH) prepareRefresh(operation);
            resolveProvider(operation, providers, 0, priority, null);
        } catch (Exception e) {
            Log.w(TAG, "启动资料加载任务异常: " + operation.query.key, e);
            finishMain(operation);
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

    private void runLocked(LoadOperation operation, LockHit lockHit, List<MetadataProvider> providers, RequestScheduler.Priority priority, boolean forceRefresh) {
        int season = effectiveSeason(operation.query, lockHit.candidate);
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(MetadataCache.detailKey(lockHit.provider.id(), lockHit.candidate.externalId, season));
        MediaMetadata cached = MetadataCache.parseDetail(detailEntry);
        boolean hadCached = false;
        if (cached != null) {
            emitCached(operation, cached);
            hadCached = true;
            if (!forceRefresh && detailEntry.isFresh(System.currentTimeMillis())) {
                finishMain(operation);
                return;
            }
        }
        int index = providers.indexOf(lockHit.provider);
        fetchDetail(new DetailRequest(operation, lockHit.provider, lockHit.candidate, providers, index, priority, forceRefresh, hadCached, true, null, MetadataSearchEngine.mainSearchRound(operation.query)));
    }

    private List<MetadataProvider> allProviders() {
        return List.of(douban, tmdb, omdb, bangumi, aniList, tvMaze, wikidata);
    }

    @Nullable
    private MetadataProvider providerById(@Nullable String providerId) {
        if (providerId == null || providerId.isEmpty()) return null;
        for (MetadataProvider provider : allProviders()) if (provider.id().equals(providerId)) return provider;
        return null;
    }

    String sourceName(@Nullable String providerId) {
        MetadataProvider provider = providerById(providerId);
        if (provider != null) return provider.sourceName();
        return providerId == null ? "" : providerId;
    }

    private void discardOperation(String key) {
        LoadOperation discarded;
        synchronized (lock) {
            discarded = discardLocked(key);
        }
        if (discarded != null) cancelSearchRequests(discarded);
    }

    /** 丢弃在跑的旧任务：标记取消，之后它的聚合、翻译、增强与剧照回退结果都不再写缓存或回调。 */
    private LoadOperation discardLocked(String key) {
        LoadOperation existing = operations.remove(key);
        if (existing == null) return null;
        existing.cancelled = true;
        existing.completed = true;
        return existing;
    }

    /** 取消该条目在各来源的搜索请求（含 Wikidata 实体查询），不取消别名缓存与详情请求，调用方不得持有 lock。 */
    private void cancelSearchRequests(LoadOperation discarded) {
        if (discarded == null) return;
        List<String> keys = new ArrayList<>(2);
        if (discarded.query != null && discarded.query.key != null && !discarded.query.key.isEmpty()) keys.add(discarded.query.key);
        // 季级详情与聚合/剧照搜索使用带季号的 detailQuery.key，需一并取消
        if (discarded.detailQuery != null && discarded.detailQuery.key != null && !discarded.detailQuery.key.isEmpty() && !keys.contains(discarded.detailQuery.key)) keys.add(discarded.detailQuery.key);
        if (keys.isEmpty()) return;
        RequestScheduler scheduler = RequestScheduler.get();
        for (MetadataProvider provider : allProviders()) {
            for (String key : keys) scheduler.cancelPrefix(provider.id(), MetadataCache.searchPrefix(key));
        }
        for (String key : keys) scheduler.cancelPrefix(WikidataProvider.ID, MetadataCache.searchEntitiesPrefix(key));
    }

    private void resolveProvider(LoadOperation operation, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority, @Nullable MetadataProvider freshProvider) {
        if (isAborted(operation)) return;
        if (index >= providers.size()) {
            finishMain(operation);
            return;
        }
        MetadataProvider provider = providers.get(index);
        // 指定源重试的目标来源跳过自身缓存直接重搜，其它来源仍按缓存规则走
        boolean fresh = provider == freshProvider;
        if (!fresh) {
            // 当前来源正是有效条目映射来源时跳过搜索缓存与网络搜索，详情失败仍走原回退顺序
            MetadataCandidate binding = MetadataCache.getItemMapBinding(operation.query);
            if (binding != null && provider.id().equals(binding.provider)) {
                fetchDetail(new DetailRequest(operation, provider, binding, providers, index, priority, false, false, false, freshProvider, MetadataSearchEngine.roundFromMapping(binding, operation.query)));
                return;
            }
            MetadataCandidate mapping = MetadataCache.getFreshMapping(operation.query, provider.id());
            if (mapping != null) {
                fetchDetail(new DetailRequest(operation, provider, mapping, providers, index, priority, false, false, false, freshProvider, MetadataSearchEngine.roundFromMapping(mapping, operation.query)));
                return;
            }
        }
        try {
            MetadataSearchEngine.search(new SearchRequest(operation, operation.aliasResolver, provider, operation.query, priority, SearchMode.CHAIN, !fresh, true, outcome -> {
                if (isAborted(operation)) return;
                MetadataCandidate candidate = outcome.picked;
                if (candidate == null) {
                    // 指定源重试无结果同样算该来源失败，其余情况按「该来源没有此条目」跳过
                    if (outcome.failed || fresh) recordSearchFailure(operation, provider, outcome.failed ? "搜索请求失败" : "指定源无匹配");
                    else diagnostics.recordNoResult(operation.query.key, provider.id(), "无匹配候选");
                    resolveProvider(operation, providers, index + 1, priority, freshProvider);
                    return;
                }
                SearchRound round = outcome.round == null ? MetadataSearchEngine.mainSearchRound(operation.query) : outcome.round;
                candidate.searchDirection = round.direction;
                candidate.searchKeyword = round.keyword;
                long ttl = MediaMetadataSetting.getCacheTtlMillis();
                MetadataCache.putMapping(provider.id(), operation.query.key, candidate, ttl);
                fetchDetail(new DetailRequest(operation, provider, candidate, providers, index, priority, fresh, false, false, freshProvider, round));
            }));
        } catch (Exception e) {
            Log.w(TAG, "调用来源搜索异常: " + provider.id() + " " + operation.query.key, e);
            recordSearchFailure(operation, provider, "搜索调用异常");
            resolveProvider(operation, providers, index + 1, priority, freshProvider);
        }
    }

    private void fetchDetail(DetailRequest request) {
        LoadOperation operation = request.operation;
        MetadataProvider provider = request.provider;
        MetadataCandidate mapping = request.mapping;
        List<MetadataProvider> providers = request.providers;
        int index = request.index;
        RequestScheduler.Priority priority = request.priority;
        boolean forceNetwork = request.forceNetwork;
        boolean hadCached = request.hadCached;
        boolean locked = request.locked;
        MetadataProvider freshProvider = request.freshProvider;
        if (isAborted(operation)) return;
        SearchRound ctx = request.round == null ? MetadataSearchEngine.roundFromMapping(mapping, operation.query) : request.round;
        // 读缓存与发请求用同一个有效季号，才不会因映射季号为 0 而读不到带季号的详情缓存
        int season = effectiveSeason(operation.query, mapping);
        String detailKey = MetadataCache.detailKey(provider.id(), mapping.externalId, season);
        MetadataCache.CacheEntry detailEntry = MetadataCache.get(detailKey);
        MediaMetadata cached = MetadataCache.parseDetail(detailEntry);
        // 指定源重试的目标来源跳过自身缓存：先用旧详情覆盖会破坏「保留当前已展示资料」，失败还要能回落
        boolean fresh = provider == freshProvider;
        boolean cachedNow = false;
        if (cached != null && !fresh) {
            if (!isCachedEmitted(operation)) emitCached(operation, cached);
            cachedNow = true;
            hadCached = true;
            if (!forceNetwork && detailEntry.isFresh(System.currentTimeMillis())) {
                finishMain(operation);
                return;
            }
        }
        if (!locked && !fresh && !forceNetwork && MetadataCache.hasFreshMiss(provider.id(), operation.query.key, ctx.direction, ctx.keyword)) {
            if (cachedNow) finishMain(operation);
            else resolveProvider(operation, providers, index + 1, priority, freshProvider);
            return;
        }
        boolean hadCachedFinal = hadCached;
        VodQuery detailQuery = operation.query.withSeason(season);
        AtomicReference<MediaMetadata> latestRef = operation.latest;
        MetadataDetailSession.start(provider, detailQuery, mapping.externalId, priority, new MetadataDetailSession.Listener() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata, boolean failed) {
                if (isAborted(operation)) return;
                if (metadata == null) {
                    if (failed) recordDetailFailure(operation, provider, "详情请求失败");
                    else if (fresh) recordDetailFailure(operation, provider, "指定源详情无结果");
                    if (locked) {
                        finishMain(operation);
                        return;
                    }
                    MetadataCache.putMiss(provider.id(), operation.query.key, ctx.direction, ctx.keyword);
                    if (hadCachedFinal) finishMain(operation);
                    else resolveProvider(operation, providers, index + 1, priority, freshProvider);
                    return;
                }
                rememberImdb(detailQuery, metadata);
                if (!metadata.getImdbId().isEmpty() && (mapping.imdbId == null || mapping.imdbId.isEmpty())) {
                    mapping.imdbId = metadata.getImdbId();
                }
                long ttl = MediaMetadataSetting.getCacheTtlMillis();
                if (mapping.searchDirection == null || mapping.searchDirection.isEmpty()) {
                    mapping.searchDirection = ctx.direction;
                    mapping.searchKeyword = ctx.keyword;
                }
                mapping.season = season;
                MetadataCache.putResolvedMapping(provider.id(), operation.query, mapping, ttl);
                clearFailure(operation, provider);
                latestRef.set(metadata);
                recordPrimaryContext(operation, detailQuery, provider, providers);
                applyRetrySuccess(operation, provider, ttl);
                if (provider.hasAsyncEnhancement()) beginEnhancementWait(operation);
                // 主源结果先展示，再由聚合补位服务在后台补齐缺失字段并回调刷新
                boolean supplementing = MediaMetadataAggregator.willSupplement(detailQuery, provider, metadata, providers, allProviders());
                if (supplementing) notifySupplementing(operation);
                deliverNetwork(operation, metadata);
                try {
                    MediaMetadataAggregator.aggregate(detailQuery, provider, metadata, providers, allProviders(), priority, (searchProvider, searchQuery, searchPriority, searchCallback) -> MetadataSearchEngine.searchForAggregate(operation, searchProvider, searchQuery, searchPriority, searchCallback), result -> onAggregated(operation, detailQuery, metadata, latestRef, ttl, supplementing, result));
                } catch (Exception e) {
                    Log.w(TAG, "启动聚合补位异常: " + provider.id() + " " + operation.query.key, e);
                    finishMain(operation);
                }
            }

            @Override
            public void onEnhanced(MediaMetadata enhanced) {
                if (enhanced == null || isAborted(operation)) return;
                rememberImdb(detailQuery, enhanced);
                MediaMetadata merged = mergeLatest(latestRef, enhanced);
                if (merged == null) return;
                long ttl = MediaMetadataSetting.getCacheTtlMillis();
                MetadataCache.putDetail(merged, ttl);
                deliverEnhancement(operation, merged);
            }

            @Override
            public void onEnhancementFinished() {
                finishEnhancement(operation);
            }
        });
    }

    /** 聚合结束：合并字段、翻译并按需触发剧照回退，结果只在任务未被取消时写回缓存。 */
    private void onAggregated(LoadOperation operation, VodQuery detailQuery, MediaMetadata primary, AtomicReference<MediaMetadata> latestRef, long ttl, boolean supplementing, MediaMetadataAggregator.Result result) {
        if (isAborted(operation)) return;
        recordFailures(operation, result.failedProviderIds);
        // 聚合已向这些来源请求过详情并合并了其分集，标记短期剧照未命中，避免剧照回退重复请求
        if ("tv".equals(detailQuery.mediaType)) {
            for (String id : result.attemptedProviderIds) MetadataCache.putStillsMiss(id, operation.query.key);
        }
        setKeyGap(operation, result.keyGap);
        MediaMetadata combined = MediaMetadataAggregator.applyEnhancement(result.metadata, latestRef.get());
        latestRef.set(combined);
        rememberImdb(detailQuery, combined);
        boolean changed = combined != primary;
        if (!MetadataTranslator.willTranslate(combined)) {
            MetadataCache.putDetail(combined, ttl);
            if (changed) deliverNetwork(operation, combined);
            if (supplementing) notifySupplementFinished(operation);
            finishMain(operation);
            return;
        }
        // 聚合后再翻译，译文写入缓存并仅在内容变化时再次回调
        if (supplementing) notifySupplementFinished(operation);
        MetadataTranslator.translate(combined, operation.priority, translated -> onTranslated(operation, detailQuery, combined, latestRef, ttl, changed, translated));
    }

    private void onTranslated(LoadOperation operation, VodQuery detailQuery, MediaMetadata combined, AtomicReference<MediaMetadata> latestRef, long ttl, boolean changed, MediaMetadata translated) {
        if (isAborted(operation)) return;
        MediaMetadata finalMeta = MediaMetadataAggregator.applyEnhancement(translated, latestRef.get());
        latestRef.set(finalMeta);
        rememberImdb(detailQuery, finalMeta);
        MetadataCache.putDetail(finalMeta, ttl);
        if (changed || translated != combined || finalMeta != combined) deliverNetwork(operation, finalMeta);
        finishMain(operation);
    }

    /** 把异步增强结果并入最新详情，晚到的增强不会覆盖已翻译字段与其它源补位字段。 */
    private MediaMetadata mergeLatest(AtomicReference<MediaMetadata> latest, MediaMetadata enhanced) {
        while (true) {
            MediaMetadata before = latest.get();
            MediaMetadata merged = MediaMetadataAggregator.applyEnhancement(before, enhanced);
            if (merged == before) return null;
            if (latest.compareAndSet(before, merged)) return merged;
        }
    }

    private void recordPrimaryContext(LoadOperation operation, VodQuery detailQuery, MetadataProvider provider, List<MetadataProvider> providers) {
        synchronized (lock) {
            operation.detailQuery = detailQuery;
            operation.primary = provider;
            operation.providers = providers;
        }
    }

    /** 指定源重试成功：写入随详情 TTL 过期的主源偏好；若此前锁定的是别的来源则解除锁定。 */
    private void applyRetrySuccess(LoadOperation operation, MetadataProvider provider, long ttl) {
        synchronized (lock) {
            if (operation.retryProviderId != null && operation.retryProviderId.equals(provider.id())) operation.retryTargetSucceeded = true;
        }
        if (operation.mode != Mode.RETRY_FROM_PROVIDER) return;
        MetadataCache.putPreferredProvider(operation.query.key, provider.id(), ttl);
        MetadataCandidate lock = MetadataCache.getLock(operation.query.key);
        if (lock != null && lock.provider != null && !lock.provider.equals(provider.id())) MetadataCache.clearLock(operation.query.key);
    }

    private void beginEnhancementWait(LoadOperation operation) {
        synchronized (lock) {
            if (operation.completed || operation.cancelled || operation.enhancementPending) return;
            operation.enhancementPending = true;
            operation.pendingAsync++;
        }
        // 看门狗：来源漏回调时也要收尾，避免任务一直留在运行表里
        operation.enhancementWatchdog = watchdog.schedule(() -> finishEnhancement(operation), MetadataEnrichmentPolicy.ENHANCEMENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void finishEnhancement(LoadOperation operation) {
        synchronized (lock) {
            if (!operation.enhancementPending) return;
            operation.enhancementPending = false;
        }
        ScheduledFuture<?> future = operation.enhancementWatchdog;
        if (future != null) future.cancel(false);
        // 资料字段（含异步增强）就绪即通知 UI 收起骨架，剧照回退继续在后台收尾
        notifyCompleteIfReady(operation);
        if (!isAborted(operation)) startStillsIfNeeded(operation);
        endAsync(operation);
    }

    /** 分集剧照缺口回退：向声明 EPISODE_STILLS 的来源补齐，结果写缓存并回调，不阻塞首屏。 */
    private void startStillsIfNeeded(LoadOperation operation) {
        VodQuery query;
        MetadataProvider primary;
        List<MetadataProvider> providers;
        RequestScheduler.Priority priority;
        synchronized (lock) {
            if (operation.completed || operation.cancelled || operation.stillsStarted || operation.enhancementPending) return;
            query = operation.detailQuery;
            primary = operation.primary;
            providers = operation.providers;
            priority = operation.priority;
        }
        MediaMetadata current = operation.latest.get();
        if (query == null || current == null) return;
        if (!MetadataEnrichmentPolicy.needsEpisodeStills(query, current)) return;
        List<MetadataProvider> sources = MetadataEnrichmentPolicy.stillsOrder(primary, providers, allProviders());
        if (sources.isEmpty()) return;
        synchronized (lock) {
            if (operation.completed || operation.cancelled || operation.stillsStarted || operation.enhancementPending) return;
            operation.stillsStarted = true;
            operation.pendingAsync++;
        }
        operation.stillsWatchdog = watchdog.schedule(() -> endStills(operation), MetadataEnrichmentPolicy.STILLS_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        runStillsFallback(operation, query, sources, 0, priority);
    }

    private void runStillsFallback(LoadOperation operation, VodQuery query, List<MetadataProvider> sources, int index, RequestScheduler.Priority priority) {
        if (isAborted(operation) || operation.stillsFinished.get()) {
            endStills(operation);
            return;
        }
        if (index >= sources.size()) {
            endStills(operation);
            return;
        }
        MetadataProvider provider = sources.get(index);
        if (MetadataCache.hasFreshStillsMiss(provider.id(), query.key)) {
            runStillsFallback(operation, query, sources, index + 1, priority);
            return;
        }
        MetadataCandidate mapping = cachedMapping(provider, query);
        if (mapping != null) {
            fetchStillsDetail(operation, query, provider, mapping, sources, index, priority);
            return;
        }
        try {
            MetadataSearchEngine.search(new SearchRequest(operation, operation.aliasResolver, provider, query, priority, SearchMode.STRICT, true, true, outcome -> {
                if (isAborted(operation) || operation.stillsFinished.get()) {
                    endStills(operation);
                    return;
                }
                MetadataCandidate candidate = outcome == null ? null : outcome.picked;
                if (candidate == null) {
                    // 只写剧照未命中，不影响该来源在主流程里的匹配缓存
                    MetadataCache.putStillsMiss(provider.id(), query.key);
                    if (outcome != null && outcome.failed) recordFailure(operation, provider, false, MetadataSourceDiagnostics.State.SEARCH_FAILED, "剧照回退搜索失败");
                    runStillsFallback(operation, query, sources, index + 1, priority);
                    return;
                }
                fetchStillsDetail(operation, query, provider, candidate, sources, index, priority);
            }));
        } catch (Exception e) {
            Log.w(TAG, "剧照回退搜索异常: " + provider.id() + " " + query.key, e);
            MetadataCache.putStillsMiss(provider.id(), query.key);
            runStillsFallback(operation, query, sources, index + 1, priority);
        }
    }

    @Nullable
    private MetadataCandidate cachedMapping(MetadataProvider provider, VodQuery query) {
        MetadataCandidate mapping = MetadataCache.getFreshMapping(query, provider.id());
        if (mapping != null) return mapping;
        long now = System.currentTimeMillis();
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), query.key, MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword()));
        MetadataCandidate searchCandidate = MetadataCache.parseCandidate(searchEntry);
        return searchCandidate != null && searchEntry.isFresh(now) && MetadataCandidateEvaluator.isCandidateAdmissible(query, searchCandidate) ? searchCandidate : null;
    }

    private void fetchStillsDetail(LoadOperation operation, VodQuery query, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> sources, int index, RequestScheduler.Priority priority) {
        if (isAborted(operation) || operation.stillsFinished.get()) {
            endStills(operation);
            return;
        }
        VodQuery detailQuery = query.withSeason(mapping.season > 0 ? mapping.season : query.season);
        AtomicReference<MediaMetadata> detailRef = new AtomicReference<>();
        AtomicBoolean advanceOnce = new AtomicBoolean(false);
        Runnable advance = () -> {
            if (!advanceOnce.compareAndSet(false, true)) return;
            if (isAborted(operation) || operation.stillsFinished.get()) {
                endStills(operation);
                return;
            }
            try {
                MediaMetadata detail = detailRef.get();
                if (detail == null) {
                    MetadataCache.putStillsMiss(provider.id(), query.key);
                    recordFailure(operation, provider, false, MetadataSourceDiagnostics.State.DETAIL_FAILED, "剧照回退详情失败");
                    runStillsFallback(operation, query, sources, index + 1, priority);
                    return;
                }
                if (!detail.getImdbId().isEmpty()) ImdbDictionary.remember(detailQuery.title, detailQuery.year, detail.getImdbId());
                MediaMetadata merged = mergeLatestStills(operation.latest, detail, provider);
                if (merged == null) {
                    // 该来源没有可补的分集剧照，记短期未命中避免反复请求
                    MetadataCache.putStillsMiss(provider.id(), query.key);
                    runStillsFallback(operation, query, sources, index + 1, priority);
                    return;
                }
                MetadataCache.putDetail(merged, MediaMetadataSetting.getCacheTtlMillis());
                deliverEnhancement(operation, merged);
                runStillsFallback(operation, query, sources, index + 1, priority);
            } catch (Exception e) {
                Log.w(TAG, "处理剧照回退详情异常: " + provider.id() + " " + query.key, e);
                runStillsFallback(operation, query, sources, index + 1, priority);
            }
        };
        MetadataDetailSession.start(provider, detailQuery, mapping.externalId, priority, new MetadataDetailSession.Listener() {
            @Override
            public void onResult(@Nullable MediaMetadata detail, boolean failed) {
                if (failed || detail == null) {
                    advance.run();
                    return;
                }
                detailRef.set(detail);
                if (!provider.hasAsyncEnhancement()) advance.run();
            }

            @Override
            public void onEnhanced(MediaMetadata enhanced) {
                if (enhanced == null) return;
                MediaMetadata base = detailRef.get();
                detailRef.set(base == null ? enhanced : MediaMetadataAggregator.applyEnhancement(base, enhanced));
            }

            @Override
            public void onEnhancementFinished() {
                advance.run();
            }
        });
    }

    /** 剧照回退结果按 CAS 并入最新详情，避免与晚到的增强结果互相覆盖。 */
    private MediaMetadata mergeLatestStills(AtomicReference<MediaMetadata> latest, MediaMetadata detail, MetadataProvider provider) {
        while (true) {
            MediaMetadata before = latest.get();
            MediaMetadata merged = before == null ? detail : MediaMetadataAggregator.merge(before, detail, provider);
            if (merged == before) return null;
            if (latest.compareAndSet(before, merged)) return merged;
        }
    }

    private void endStills(LoadOperation operation) {
        if (!operation.stillsFinished.compareAndSet(false, true)) return;
        ScheduledFuture<?> future = operation.stillsWatchdog;
        if (future != null) future.cancel(false);
        endAsync(operation);
    }

    /** 主链结束：还有异步增强或剧照回退在跑时延后收尾，避免与新请求竞争写缓存。 */
    private void finishMain(LoadOperation operation) {
        synchronized (lock) {
            if (operation.completed || operation.cancelled || operation.mainDone) return;
            operation.mainDone = true;
        }
        try {
            startStillsIfNeeded(operation);
        } catch (Exception e) {
            Log.w(TAG, "启动分集剧照回退异常: " + operation.query.key, e);
        }
        notifyCompleteIfReady(operation);
        boolean complete;
        synchronized (lock) {
            complete = !operation.completed && operation.pendingAsync == 0;
        }
        if (complete) complete(operation);
    }

    /** 主资料与异步增强结束时通知一次 UI，不等待后台剧照回退完成。 */
    private void notifyCompleteIfReady(LoadOperation operation) {
        List<Listener> listeners;
        synchronized (lock) {
            if (operation.completeNotified || operation.completed || operation.cancelled) return;
            if (!operation.mainDone || operation.enhancementPending || !operation.emitted) return;
            operation.completeNotified = true;
            listeners = new ArrayList<>(operation.listeners);
        }
        for (Listener listener : listeners) deliverComplete(listener);
    }

    private void endAsync(LoadOperation operation) {
        boolean complete;
        synchronized (lock) {
            operation.pendingAsync = Math.max(0, operation.pendingAsync - 1);
            complete = !operation.completed && operation.mainDone && operation.pendingAsync == 0;
        }
        if (complete) complete(operation);
    }

    private void complete(LoadOperation operation) {
        List<Listener> allListeners;
        List<Listener> nullListeners = null;
        List<String> failedIds;
        boolean reportFailed;
        boolean notifyComplete = false;
        synchronized (lock) {
            if (operation.completed) return;
            operation.completed = true;
            if (operations.get(operation.query.key) == operation) operations.remove(operation.query.key);
            allListeners = new ArrayList<>(operation.listeners);
            // 指定源重试失败且没有任何回落结果时不回调 null，UI 保留已展示的旧资料，只收失败通知
            if (!operation.emitted && operation.mode != Mode.RETRY_FROM_PROVIDER) nullListeners = allListeners;
            failedIds = new ArrayList<>(operation.failedProviders);
            boolean retryMode = operation.mode == Mode.RETRY_FROM_PROVIDER;
            boolean targetMissing = retryMode && !operation.retryTargetSucceeded;
            reportFailed = !operation.emitted || targetMissing || (operation.keyGap && !failedIds.isEmpty());
            if (!operation.completeNotified) {
                operation.completeNotified = true;
                notifyComplete = true;
            }
        }
        if (nullListeners != null) for (Listener listener : nullListeners) deliverOne(listener, null);
        if (reportFailed) notifyFailed(operation, sourceNames(failedIds));
        if (notifyComplete) for (Listener listener : allListeners) deliverComplete(listener);
    }

    private List<String> sourceNames(List<String> providerIds) {
        List<String> names = new ArrayList<>(providerIds.size());
        for (String id : providerIds) {
            String name = sourceName(id);
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        }
        return names;
    }

    private void setKeyGap(LoadOperation operation, boolean gap) {
        synchronized (lock) {
            operation.keyGap = gap;
        }
    }

    private void recordSearchFailure(LoadOperation operation, MetadataProvider provider, String reason) {
        if (provider == null) return;
        recordFailure(operation, provider.id(), true, MetadataSourceDiagnostics.State.SEARCH_FAILED, reason);
    }

    private void recordDetailFailure(LoadOperation operation, MetadataProvider provider, String reason) {
        if (provider == null) return;
        recordFailure(operation, provider.id(), true, MetadataSourceDiagnostics.State.DETAIL_FAILED, reason);
    }

    private void recordUnavailableFailure(LoadOperation operation, @Nullable String providerId, @Nullable MetadataProvider provider) {
        if (providerId == null || providerId.isEmpty()) return;
        MetadataSourceDiagnostics.State state = MetadataSourceDiagnostics.State.DISABLED;
        String reason = "来源已关闭";
        if (provider == null) {
            state = MetadataSourceDiagnostics.State.SEARCH_FAILED;
            reason = "来源不存在";
        } else if (provider.requiresKey() && !provider.hasKey()) {
            state = MetadataSourceDiagnostics.State.MISSING_KEY;
            reason = "未配置 Key";
        }
        recordFailure(operation, providerId, true, state, reason);
    }

    private void recordFailures(LoadOperation operation, List<String> providerIds) {
        if (providerIds == null) return;
        for (String id : providerIds) recordFailure(operation, id, true, MetadataSourceDiagnostics.State.SEARCH_FAILED, "聚合补位失败");
    }

    private void recordFailure(LoadOperation operation, MetadataProvider provider, boolean notify, MetadataSourceDiagnostics.State state, String reason) {
        if (provider == null) return;
        recordFailure(operation, provider.id(), notify, state, reason);
    }

    private void recordFailure(LoadOperation operation, @Nullable String providerId, boolean notify, MetadataSourceDiagnostics.State state, String reason) {
        if (providerId == null || providerId.isEmpty()) return;
        diagnostics.recordFailure(operation.query.key, providerId, state, reason);
        if (!notify) return;
        synchronized (lock) {
            operation.failedProviders.add(providerId);
        }
    }

    private void clearFailure(LoadOperation operation, MetadataProvider provider) {
        if (provider == null) return;
        diagnostics.recordSuccess(operation.query.key, provider.id(), "详情成功");
        synchronized (lock) {
            operation.failedProviders.remove(provider.id());
        }
    }

    private void rememberImdb(VodQuery query, @Nullable MediaMetadata metadata) {
        if (query == null || metadata == null) return;
        String imdbId = metadata.getImdbId();
        if (imdbId == null || imdbId.isEmpty()) return;
        ImdbDictionary.remember(query.title, query.year, imdbId);
    }

    private boolean isAborted(LoadOperation operation) {
        return operation.cancelled || operation.completed;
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

    /** 增强资料与剧照回退可能晚于主链到达，这里只按监听器取消状态投递，不回写操作状态。 */
    private void deliverEnhancement(LoadOperation operation, MediaMetadata metadata) {
        List<Listener> listeners;
        synchronized (lock) {
            if (operation.completed || operation.cancelled) return;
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

    private void notifyFailed(LoadOperation operation, List<String> sources) {
        List<Listener> listeners;
        synchronized (lock) {
            listeners = new ArrayList<>(operation.listeners);
        }
        for (Listener listener : listeners) deliverFailed(listener, sources);
    }

    private void deliverOne(Listener listener, @Nullable MediaMetadata metadata) {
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

    private void deliverSupplementing(Listener listener) {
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

    private void deliverSupplementFinished(Listener listener) {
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

    private void deliverFailed(Listener listener, List<String> sources) {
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

    private void deliverComplete(Listener listener) {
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

    private void requestCandidates(MetadataProvider provider, VodQuery query, AliasResolver aliasResolver, List<MediaCandidate> accepted, Set<String> seen, List<String> failedSources, Object stateLock, AtomicInteger pending, AtomicInteger version, MediaMetadataService.CandidatesCallback callback) {
        try {
            MetadataSearchEngine.search(new SearchRequest(null, aliasResolver, provider, query, RequestScheduler.Priority.MANUAL, SearchMode.PANEL, false, false, outcome -> {
                synchronized (stateLock) {
                    if (outcome.failed) recordFailedSourceLocked(failedSources, provider);
                    appendCandidatesLocked(accepted, seen, provider, outcome.candidates);
                }
                onProviderCandidates(accepted, failedSources, stateLock, pending, version, callback);
            }));
        } catch (Exception e) {
            Log.w(TAG, "面板候选搜索异常: " + provider.id() + " " + query.key, e);
            synchronized (stateLock) {
                recordFailedSourceLocked(failedSources, provider);
            }
            onProviderCandidates(accepted, failedSources, stateLock, pending, version, callback);
        }
    }

    /** 增量结果只追加首次出现的候选：已显示的 item 不再重排或被后返回来源替换。 */
    private void appendCandidatesLocked(List<MediaCandidate> accepted, Set<String> seen, MetadataProvider provider, List<MetadataCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return;
        String sourceName = provider.sourceName();
        for (MetadataCandidate candidate : candidates) {
            if (accepted.size() >= CANDIDATE_LIMIT) break;
            if (candidate == null) continue;
            List<String> keys = MetadataSearchEngine.dedupeKeys(candidate);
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
    private void onProviderCandidates(List<MediaCandidate> accepted, List<String> failedSources, Object stateLock, AtomicInteger pending, AtomicInteger version, MediaMetadataService.CandidatesCallback callback) {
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

    /** 只读缓存：依次检查条目锁定、按键锁定、条目映射与原映射详情，不发起网络请求。 */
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
        List<MetadataProvider> providers = MetadataEnrichmentPolicy.primaryOrder(query, allProviders(), MetadataCache.getPreferredProvider(query.key));
        CacheHit itemHit = findItemMapHit(query, providers);
        if (itemHit != null) return itemHit.metadata;
        CacheHit hit = findMappingDetail(query, providers);
        return hit == null ? null : hit.metadata;
    }

    /** 详情查找：先尝试可用的条目级映射，再按主源顺序查各来源的 queryKey 映射。 */
    private CacheHit findCachedDetail(VodQuery query, List<MetadataProvider> providers) {
        CacheHit itemHit = findItemMapHit(query, providers);
        if (itemHit != null) return itemHit;
        return findMappingDetail(query, providers);
    }

    private CacheHit findMappingDetail(VodQuery query, List<MetadataProvider> providers) {
        long now = System.currentTimeMillis();
        for (MetadataProvider provider : providers) {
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
    private CacheHit findItemMapHit(VodQuery query, List<MetadataProvider> providers) {
        MetadataCandidate binding = MetadataCache.getItemMapBinding(query);
        if (binding == null) return null;
        MetadataProvider provider = null;
        for (MetadataProvider item : providers) {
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

}
