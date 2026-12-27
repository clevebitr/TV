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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
    private static final int FAILED_QUERY_LIMIT = 64;

    private final Object lock = new Object();
    private final Object failLock = new Object();
    private final Map<String, LoadOperation> operations = new HashMap<>();
    /** 最近一次补全/重试中失败过的来源，供来源选择面板标注「上次失败」，按条目键有界保存。 */
    private final Map<String, Set<String>> failedByQuery = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Set<String>> eldest) {
            return size() > FAILED_QUERY_LIMIT;
        }
    };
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
        // 用户手动选定的候选视为可信，写入满分置信度供后续准入校验（stills/findCachedDetail 等）通过
        mapping.score = Math.max(mapping.score, 100.0);
        mapping.titleSimilarity = 1.0;
        mapping.indexHit = true;
        // 查询自带季号时以查询为准，保证写入与读取的详情缓存键一致
        mapping.season = query.season > 0 ? query.season : candidate.getSeason();
        MetadataCache.putLock(query.key, mapping);
        long ttl = MediaMetadataSetting.getCacheTtlMillis();
        if (!query.itemKey.isEmpty()) {
            MetadataCache.putItemLock(query.itemKey, mapping);
            MetadataCache.putItemMap(query.itemKey, mapping, ttl);
        }
        MetadataCache.putMapping(mapping.provider, query.key, mapping, ttl);
        MetadataCache.delete(MetadataCache.preferredKey(query.key));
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
        synchronized (failLock) {
            failedByQuery.clear();
        }
        MetadataCache.clear();
    }

    /** 供指定源重试面板展示的来源、状态与上次失败标记。 */
    List<MetadataProviderInfo> providerInfos(Vod vod) {
        VodQuery query = VodQuery.from(vod);
        Set<String> failed = query.isValid() ? failedProviders(query.key) : Collections.emptySet();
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
        boolean created = false;
        MediaMetadata snapshot = null;
        synchronized (lock) {
            operation = operations.get(query.key);
            // 刷新与指定源重试不复用正在进行的旧任务：先丢弃再重建，旧任务的晚到结果不再写缓存或回调
            if (mode != Mode.AUTO && operation != null) {
                discardLocked(query.key);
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
        if (snapshot != null) deliverOne(listener, snapshot);
        if (created) {
            // 新一轮任务开始即刷新该条目的失败来源记录，面板上的「上次失败」始终反映最近一次尝试
            clearQueryFailures(query.key);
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
                    recordFailure(operation, retryProviderId);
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
            LockHit lockHit = findLockHit(operation.query, providers);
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
                fetchDetail(operation, hit.provider, hit.mapping, providers, index, priority, mode == Mode.REFRESH, true, false, null, roundFromMapping(hit.mapping, operation.query));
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

    private LockHit findLockHit(VodQuery query, List<MetadataProvider> providers) {
        // 条目级手动锁定优先于按 queryKey 的锁定，跨 queryKey 沿用同一条目；来源不可用时再回退
        LockHit hit = lockHitFor(MetadataCache.getItemLock(query.itemKey), providers);
        if (hit != null) return hit;
        return lockHitFor(MetadataCache.getLock(query.key), providers);
    }

    @Nullable
    private LockHit lockHitFor(@Nullable MetadataCandidate candidate, List<MetadataProvider> providers) {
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
                finishMain(operation);
                return;
            }
        }
        int index = providers.indexOf(lockHit.provider);
        fetchDetail(operation, lockHit.provider, lockHit.candidate, providers, index, priority, forceRefresh, hadCached, true, null, mainSearchRound(operation.query));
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
        synchronized (lock) {
            discardLocked(key);
        }
    }

    /** 丢弃在跑的旧任务：标记取消，之后它的聚合、翻译、增强与剧照回退结果都不再写缓存或回调。 */
    private void discardLocked(String key) {
        LoadOperation existing = operations.remove(key);
        if (existing != null) {
            existing.cancelled = true;
            existing.completed = true;
        }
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
            MetadataCandidate binding = itemMapBinding(operation.query);
            if (binding != null && provider.id().equals(binding.provider)) {
                fetchDetail(operation, provider, binding, providers, index, priority, false, false, false, freshProvider, roundFromMapping(binding, operation.query));
                return;
            }
            long now = System.currentTimeMillis();
            MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), operation.query.key));
            MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
            if (mapping != null && mappingEntry.isFresh(now) && isCandidateAdmissible(operation.query, mapping)) {
                fetchDetail(operation, provider, mapping, providers, index, priority, false, false, false, freshProvider, roundFromMapping(mapping, operation.query));
                return;
            }
        }
        try {
            searchBilingual(operation, operation.aliasResolver, provider, operation.query, priority, SearchMode.CHAIN, !fresh, true, outcome -> {
                if (isAborted(operation)) return;
                MetadataCandidate candidate = outcome.picked;
                if (candidate == null) {
                    // 指定源重试无结果同样算该来源失败，其余情况按「该来源没有此条目」跳过
                    if (outcome.failed || fresh) recordFailure(operation, provider);
                    resolveProvider(operation, providers, index + 1, priority, freshProvider);
                    return;
                }
                SearchRound round = outcome.round == null ? mainSearchRound(operation.query) : outcome.round;
                candidate.searchDirection = round.direction;
                candidate.searchKeyword = round.keyword;
                long ttl = MediaMetadataSetting.getCacheTtlMillis();
                MetadataCache.putMapping(provider.id(), operation.query.key, candidate, ttl);
                fetchDetail(operation, provider, candidate, providers, index, priority, fresh, false, false, freshProvider, round);
            });
        } catch (Exception e) {
            Log.w(TAG, "调用来源搜索异常: " + provider.id() + " " + operation.query.key, e);
            recordFailure(operation, provider);
            resolveProvider(operation, providers, index + 1, priority, freshProvider);
        }
    }

    /** 编排器统一双语搜索包装：主语言先搜，不足才按别名回退一次，候选按去重键合并且同分保留主语言命中。 */
    private void searchBilingual(@Nullable LoadOperation operation, @Nullable AliasResolver aliasResolver, MetadataProvider provider, VodQuery query, RequestScheduler.Priority priority, SearchMode mode, boolean readCache, boolean writeCache, SearchCallback callback) {
        if (operation != null && isAborted(operation)) return;
        SearchRound mainRound = mainSearchRound(query);
        // OMDb 已经由 ImdbDictionary 用别名查编号，这里不再叠加第二轮回退
        if (OmdbProvider.ID.equals(provider.id())) {
            if (readCache) {
                MetadataCandidate cached = freshSearchCandidate(provider, query, mainRound);
                if (cached != null) {
                    SearchOutcome outcome = new SearchOutcome();
                    outcome.candidates = List.of(cached);
                    outcome.picked = cached;
                    outcome.round = mainRound;
                    callback.onResult(outcome);
                    return;
                }
                if (MetadataCache.hasFreshMiss(provider.id(), query.key, mainRound.direction, mainRound.keyword)) {
                    SearchOutcome outcome = new SearchOutcome();
                    outcome.candidates = Collections.emptyList();
                    outcome.round = mainRound;
                    callback.onResult(outcome);
                    return;
                }
            }
            try {
                provider.searchCandidates(query, priority, (candidates, failed) -> {
                    if (operation != null && isAborted(operation)) return;
                    onSingleRoundSearched(provider, query, mode, writeCache, mainRound, copyCandidates(candidates), failed, callback);
                });
            } catch (Exception e) {
                Log.w(TAG, "单轮来源搜索异常: " + provider.id() + " " + query.key, e);
                if (operation != null && isAborted(operation)) return;
                onSingleRoundSearched(provider, query, mode, writeCache, mainRound, Collections.emptyList(), true, callback);
            }
            return;
        }
        if (readCache) {
            MetadataCandidate cached = freshSearchCandidate(provider, query, mainRound);
            if (cached != null) {
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = List.of(cached);
                outcome.picked = cached;
                outcome.round = mainRound;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
            if (MetadataCache.hasFreshMiss(provider.id(), query.key, mainRound.direction, mainRound.keyword)) {
                // 主语言未命中只跳过主语言网络请求，仍继续别名回退，避免误伤别名结果
                continueAlias(operation, aliasResolver, provider, query, priority, mode, readCache, writeCache, mainRound, Collections.emptyList(), false, callback);
                return;
            }
        }
        AtomicBoolean mainHandled = new AtomicBoolean(false);
        try {
            provider.searchCandidates(query, priority, (candidates, failed) -> {
                if (!mainHandled.compareAndSet(false, true)) return;
                if (operation != null && isAborted(operation)) return;
                onMainSearched(operation, aliasResolver, provider, query, priority, mode, readCache, writeCache, mainRound, copyCandidates(candidates), failed, callback);
            });
        } catch (Exception e) {
            Log.w(TAG, "主语言搜索异常: " + provider.id() + " " + query.key, e);
            if (!mainHandled.compareAndSet(false, true)) return;
            if (operation != null && isAborted(operation)) return;
            onMainSearched(operation, aliasResolver, provider, query, priority, mode, readCache, writeCache, mainRound, Collections.emptyList(), true, callback);
        }
    }

    /** 单轮搜索（如已自行处理别名的 OMDb）的结果归一与缓存写入。 */
    private void onSingleRoundSearched(MetadataProvider provider, VodQuery query, SearchMode mode, boolean writeCache, SearchRound round, List<MetadataCandidate> candidates, boolean failed, SearchCallback callback) {
        if (mode == SearchMode.CHAIN) {
            MetadataCandidate picked = failed ? null : pickCandidate(query, candidates);
            if (picked != null) {
                if (writeCache) putSearchCandidate(provider, query, round, picked);
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = candidates;
                outcome.picked = picked;
                outcome.round = round;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
        } else if (!failed && hasCandidateAtThreshold(query, candidates)) {
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = candidates;
            outcome.round = round;
            outcome.failed = false;
            callback.onResult(outcome);
            return;
        }
        if (writeCache && !failed) MetadataCache.putMiss(provider.id(), query.key, round.direction, round.keyword);
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = candidates;
        outcome.round = round;
        outcome.failed = failed;
        callback.onResult(outcome);
    }

    private void onMainSearched(@Nullable LoadOperation operation, @Nullable AliasResolver aliasResolver, MetadataProvider provider, VodQuery query, RequestScheduler.Priority priority, SearchMode mode, boolean readCache, boolean writeCache, SearchRound mainRound, List<MetadataCandidate> mainCandidates, boolean mainFailed, SearchCallback callback) {
        if (operation != null && isAborted(operation)) return;
        if (mode == SearchMode.CHAIN) {
            MetadataCandidate picked = mainFailed ? null : pickCandidate(query, mainCandidates);
            if (picked != null) {
                if (writeCache) putSearchCandidate(provider, query, mainRound, picked);
                SearchOutcome outcome = new SearchOutcome();
                outcome.candidates = mainCandidates;
                outcome.picked = picked;
                outcome.round = mainRound;
                outcome.failed = false;
                callback.onResult(outcome);
                return;
            }
        } else if (!mainFailed && hasCandidateAtThreshold(query, mainCandidates)) {
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = mainCandidates;
            outcome.round = mainRound;
            outcome.failed = false;
            callback.onResult(outcome);
            return;
        }
        // 仅当主语言本轮 HTTP 成功确认无可用候选时才写未命中，失败不写以免挡住别名或后续重试
        if (writeCache && !mainFailed) MetadataCache.putMiss(provider.id(), query.key, mainRound.direction, mainRound.keyword);
        continueAlias(operation, aliasResolver, provider, query, priority, mode, readCache, writeCache, mainRound, mainCandidates, mainFailed, callback);
    }

    private void continueAlias(@Nullable LoadOperation operation, @Nullable AliasResolver aliasResolver, MetadataProvider provider, VodQuery query, RequestScheduler.Priority priority, SearchMode mode, boolean readCache, boolean writeCache, SearchRound mainRound, List<MetadataCandidate> mainCandidates, boolean mainFailed, SearchCallback callback) {
        if (operation != null && isAborted(operation)) return;
        AliasResolver resolver = aliasResolver == null ? new AliasResolver(mainRound.keyword, query.year, query.mediaType) : aliasResolver;
        try {
            resolver.resolve(priority, alias -> {
                if (operation != null && isAborted(operation)) return;
                String value = alias == null ? "" : alias.trim();
                if (value.isEmpty()) {
                    finishAliasOutcome(mainRound, mainCandidates, mainFailed, callback);
                    return;
                }
                VodQuery aliasQuery = query.withAlias(value);
                SearchRound aliasRound = new SearchRound(MetadataCache.SEARCH_DIRECTION_ALIAS, aliasQuery.searchKeyword());
                if (readCache) {
                    MetadataCandidate cached = freshSearchCandidate(provider, query, aliasRound);
                    if (cached != null) {
                        SearchOutcome outcome = new SearchOutcome();
                        outcome.candidates = List.of(cached);
                        outcome.picked = cached;
                        outcome.round = aliasRound;
                        outcome.failed = false;
                        callback.onResult(outcome);
                        return;
                    }
                    if (MetadataCache.hasFreshMiss(provider.id(), query.key, aliasRound.direction, aliasRound.keyword)) {
                        // 别名未命中缓存代表此前已确认无结果，按别名轮成功处理而不算失败
                        finishAliasOutcome(aliasRound, mainCandidates, false, callback);
                        return;
                    }
                }
                AtomicBoolean aliasHandled = new AtomicBoolean(false);
                try {
                    provider.searchCandidates(aliasQuery, priority, (candidates, failed) -> {
                        if (!aliasHandled.compareAndSet(false, true)) return;
                        if (operation != null && isAborted(operation)) return;
                        onAliasSearched(provider, query, aliasQuery, writeCache, aliasRound, mainCandidates, mainFailed, copyCandidates(candidates), failed, callback);
                    });
                } catch (Exception e) {
                    Log.w(TAG, "别名搜索异常: " + provider.id() + " " + aliasQuery.key, e);
                    if (!aliasHandled.compareAndSet(false, true)) return;
                    if (operation != null && isAborted(operation)) return;
                    onAliasSearched(provider, query, aliasQuery, writeCache, aliasRound, mainCandidates, mainFailed, Collections.emptyList(), true, callback);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "别名回退流程异常: " + provider.id() + " " + query.key, e);
            finishAliasOutcome(mainRound, mainCandidates, mainFailed, callback);
        }
    }

    private void onAliasSearched(MetadataProvider provider, VodQuery query, VodQuery aliasQuery, boolean writeCache, SearchRound aliasRound, List<MetadataCandidate> mainCandidates, boolean mainFailed, List<MetadataCandidate> aliasCandidates, boolean aliasFailed, SearchCallback callback) {
        List<MetadataCandidate> merged = mergeCandidates(mainCandidates, aliasCandidates);
        if (aliasFailed) {
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = merged;
            outcome.round = aliasRound;
            outcome.failed = mainFailed && aliasFailed;
            callback.onResult(outcome);
            return;
        }
        MetadataCandidate picked = pickCandidate(aliasQuery, aliasCandidates, true);
        if (picked != null) {
            if (writeCache) putSearchCandidate(provider, query, aliasRound, picked);
            SearchOutcome outcome = new SearchOutcome();
            outcome.candidates = merged;
            outcome.picked = picked;
            outcome.round = aliasRound;
            outcome.failed = false;
            callback.onResult(outcome);
            return;
        }
        if (writeCache) MetadataCache.putMiss(provider.id(), query.key, aliasRound.direction, aliasRound.keyword);
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = merged;
        outcome.round = aliasRound;
        outcome.failed = mainFailed && aliasFailed;
        callback.onResult(outcome);
    }

    private void finishAliasOutcome(SearchRound round, List<MetadataCandidate> mainCandidates, boolean failed, SearchCallback callback) {
        SearchOutcome outcome = new SearchOutcome();
        outcome.candidates = mainCandidates;
        outcome.round = round;
        outcome.failed = failed;
        callback.onResult(outcome);
    }

    private void putSearchCandidate(MetadataProvider provider, VodQuery query, SearchRound round, MetadataCandidate candidate) {
        if (candidate == null || round == null) return;
        candidate.searchDirection = round.direction;
        candidate.searchKeyword = round.keyword;
        MetadataCache.putSearch(provider.id(), query.key, round.direction, round.keyword, candidate);
    }

    @Nullable
    private MetadataCandidate freshSearchCandidate(MetadataProvider provider, VodQuery query, SearchRound round) {
        MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.searchKey(provider.id(), query.key, round.direction, round.keyword));
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return MetadataCache.parseCandidate(entry);
    }

    private List<MetadataCandidate> copyCandidates(@Nullable List<MetadataCandidate> candidates) {
        return candidates == null ? Collections.emptyList() : new ArrayList<>(candidates);
    }

    /** 主链与面板共用的准入规则：IMDb 一致直接采用，否则需综合分与标题可信度同时达标。 */
    private boolean hasCandidateAtThreshold(@Nullable VodQuery query, @Nullable List<MetadataCandidate> candidates) {
        if (candidates == null) return false;
        for (MetadataCandidate candidate : candidates) {
            if (isCandidateAdmissible(query, candidate)) return true;
        }
        return false;
    }

    private boolean isCandidateAdmissible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (candidate == null) return false;
        String externalId = candidate.externalId == null ? "" : candidate.externalId;
        if (externalId.isEmpty()) return false;
        // 手动选择的候选带满分置信度与索引命中标记，视为可信，在任何准入路径都应通过
        if (candidate.indexHit && candidate.titleSimilarity >= 1.0 && candidate.score >= 100.0) return true;
        String queryImdb = query == null ? "" : ImdbDictionary.normalizeId(query.imdbId);
        String candidateImdb = ImdbDictionary.normalizeId(candidate.imdbId);
        if (!queryImdb.isEmpty() && !candidateImdb.isEmpty() && !queryImdb.equals(candidateImdb)) return false;
        if (!queryImdb.isEmpty() && queryImdb.equals(candidateImdb)) return true;
        if (candidate.score < TitleMatcher.MATCH_THRESHOLD) return false;
        return candidate.titleSimilarity >= TitleMatcher.TITLE_SIMILARITY_FLOOR || candidate.indexHit;
    }

    /** 别名轮额外要求年份不冲突且媒体类型一致，任一方缺失视为不冲突。 */
    private boolean isAliasRoundCompatible(@Nullable VodQuery query, @Nullable MetadataCandidate candidate) {
        if (query == null || candidate == null) return true;
        if (query.year > 0 && candidate.year > 0 && Math.abs(query.year - candidate.year) > 1) return false;
        String queryType = query.mediaType == null ? "" : query.mediaType.trim().toLowerCase(java.util.Locale.ROOT);
        String candidateType = candidate.mediaType == null ? "" : candidate.mediaType.trim().toLowerCase(java.util.Locale.ROOT);
        return queryType.isEmpty() || candidateType.isEmpty() || queryType.equals(candidateType);
    }

    /** 合并两轮候选：按去重键判重，仅分数严格更高才替换，同分保留先加入的主语言命中。 */
    private List<MetadataCandidate> mergeCandidates(@Nullable List<MetadataCandidate> main, @Nullable List<MetadataCandidate> alias) {
        List<MetadataCandidate> merged = new ArrayList<>();
        List<Set<String>> keySets = new ArrayList<>();
        if (main != null) for (MetadataCandidate candidate : main) addMergedCandidate(merged, keySets, candidate);
        if (alias != null) for (MetadataCandidate candidate : alias) addMergedCandidate(merged, keySets, candidate);
        return merged;
    }

    private void addMergedCandidate(List<MetadataCandidate> merged, List<Set<String>> keySets, @Nullable MetadataCandidate candidate) {
        if (candidate == null) return;
        List<String> keys = dedupeKeys(candidate);
        int match = -1;
        for (int i = 0; i < merged.size(); i++) {
            for (String key : keys) {
                if (keySets.get(i).contains(key)) {
                    match = i;
                    break;
                }
            }
            if (match >= 0) break;
        }
        if (match < 0) {
            merged.add(candidate);
            keySets.add(new HashSet<>(keys));
            return;
        }
        if (candidate.score > merged.get(match).score) merged.set(match, candidate);
        keySets.get(match).addAll(keys);
    }

    private SearchRound mainSearchRound(VodQuery query) {
        return new SearchRound(MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword());
    }

    private SearchRound roundFromMapping(@Nullable MetadataCandidate mapping, VodQuery query) {
        String direction = mapping == null || mapping.searchDirection == null ? "" : mapping.searchDirection;
        String keyword = mapping == null || mapping.searchKeyword == null ? "" : mapping.searchKeyword;
        if (!direction.isEmpty() && !keyword.isEmpty()) return new SearchRound(direction, keyword);
        return mainSearchRound(query);
    }

    /** 从候选列表里取分数最高且通过准入的条目；别名轮额外校验年份与媒体类型。 */
    private MetadataCandidate pickCandidate(VodQuery query, List<MetadataCandidate> candidates) {
        return pickCandidate(query, candidates, false);
    }

    private MetadataCandidate pickCandidate(VodQuery query, List<MetadataCandidate> candidates, boolean aliasRound) {
        if (candidates == null) return null;
        MetadataCandidate best = null;
        double bestScore = 0;
        String queryImdb = query == null ? "" : ImdbDictionary.normalizeId(query.imdbId);
        for (MetadataCandidate candidate : candidates) {
            if (!isCandidateAdmissible(query, candidate)) continue;
            if (aliasRound && !isAliasRoundCompatible(query, candidate)) continue;
            String candidateImdb = ImdbDictionary.normalizeId(candidate.imdbId);
            boolean imdbMatch = !queryImdb.isEmpty() && queryImdb.equals(candidateImdb);
            double score = candidate.score + (imdbMatch ? 12.0 : 0);
            if (best == null || score > bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private void fetchDetail(LoadOperation operation, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority, boolean forceNetwork, boolean hadCached, boolean locked, @Nullable MetadataProvider freshProvider, @Nullable SearchRound round) {
        if (isAborted(operation)) return;
        SearchRound ctx = round == null ? roundFromMapping(mapping, operation.query) : round;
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
        provider.detail(detailQuery, mapping.externalId, priority, new MetadataProvider.DetailCallback() {
            @Override
            public void onResult(@Nullable MediaMetadata metadata, boolean failed) {
                if (isAborted(operation)) return;
                if (metadata == null) {
                    if (failed || fresh) recordFailure(operation, provider);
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
                MetadataCache.putMapping(provider.id(), operation.query.key, mapping, ttl);
                if (!operation.query.itemKey.isEmpty()) MetadataCache.putItemMap(operation.query.itemKey, mapping, ttl);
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
                    MediaMetadataAggregator.aggregate(detailQuery, provider, metadata, providers, allProviders(), priority, result -> onAggregated(operation, detailQuery, metadata, latestRef, ttl, supplementing, result));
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
        if (MetadataCache.hasFreshMiss(provider.id(), query.key, MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword())) {
            runStillsFallback(operation, query, sources, index + 1, priority);
            return;
        }
        try {
            provider.searchCandidates(query, priority, (candidates, failed) -> {
                if (isAborted(operation) || operation.stillsFinished.get()) {
                    endStills(operation);
                    return;
                }
                MetadataCandidate candidate = failed ? null : MetadataEnrichmentPolicy.pickStrictCandidate(query, candidates);
                if (candidate == null) {
                    // 只写剧照未命中，不影响该来源在主流程里的匹配缓存
                    MetadataCache.putStillsMiss(provider.id(), query.key);
                    if (failed) recordFailure(operation, provider, false);
                    runStillsFallback(operation, query, sources, index + 1, priority);
                    return;
                }
                fetchStillsDetail(operation, query, provider, candidate, sources, index, priority);
            });
        } catch (Exception e) {
            Log.w(TAG, "剧照回退搜索异常: " + provider.id() + " " + query.key, e);
            MetadataCache.putStillsMiss(provider.id(), query.key);
            runStillsFallback(operation, query, sources, index + 1, priority);
        }
    }

    @Nullable
    private MetadataCandidate cachedMapping(MetadataProvider provider, VodQuery query) {
        long now = System.currentTimeMillis();
        MetadataCache.CacheEntry mappingEntry = MetadataCache.get(MetadataCache.mappingKey(provider.id(), query.key));
        MetadataCandidate mapping = MetadataCache.parseCandidate(mappingEntry);
        if (mapping != null && mappingEntry.isFresh(now) && isCandidateAdmissible(query, mapping)) return mapping;
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), query.key, MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword()));
        MetadataCandidate searchCandidate = MetadataCache.parseCandidate(searchEntry);
        return searchCandidate != null && searchEntry.isFresh(now) && isCandidateAdmissible(query, searchCandidate) ? searchCandidate : null;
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
                    recordFailure(operation, provider, false);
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
        try {
            provider.detail(detailQuery, mapping.externalId, priority, new MetadataProvider.DetailCallback() {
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
        } catch (Exception e) {
            Log.w(TAG, "剧照来源详情请求异常: " + provider.id() + " " + query.key, e);
            advance.run();
        }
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

    private void recordFailure(LoadOperation operation, MetadataProvider provider) {
        recordFailure(operation, provider, true);
    }

    private void recordFailure(LoadOperation operation, @Nullable String providerId) {
        recordFailure(operation, providerId, true);
    }

    private void recordFailure(LoadOperation operation, MetadataProvider provider, boolean notify) {
        if (provider == null) return;
        recordFailure(operation, provider.id(), notify);
    }

    private void recordFailures(LoadOperation operation, List<String> providerIds) {
        if (providerIds == null) return;
        for (String id : providerIds) recordFailure(operation, id, true);
    }

    private void recordFailure(LoadOperation operation, @Nullable String providerId, boolean notify) {
        if (providerId == null || providerId.isEmpty()) return;
        synchronized (failLock) {
            Set<String> failed = failedByQuery.get(operation.query.key);
            if (failed == null) {
                failed = new LinkedHashSet<>();
                failedByQuery.put(operation.query.key, failed);
            }
            failed.add(providerId);
        }
        if (!notify) return;
        synchronized (lock) {
            operation.failedProviders.add(providerId);
        }
    }

    private void clearFailure(LoadOperation operation, MetadataProvider provider) {
        if (provider == null) return;
        synchronized (failLock) {
            Set<String> failed = failedByQuery.get(operation.query.key);
            if (failed != null) failed.remove(provider.id());
        }
        synchronized (lock) {
            operation.failedProviders.remove(provider.id());
        }
    }

    private void clearQueryFailures(String queryKey) {
        if (queryKey == null || queryKey.isEmpty()) return;
        synchronized (failLock) {
            failedByQuery.remove(queryKey);
        }
    }

    private Set<String> failedProviders(String queryKey) {
        synchronized (failLock) {
            Set<String> failed = failedByQuery.get(queryKey);
            return failed == null ? Collections.emptySet() : new LinkedHashSet<>(failed);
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

    private void postResult(MediaMetadataService.Callback callback, @Nullable MediaMetadata metadata) {
        App.post(() -> {
            try {
                callback.onResult(metadata);
            } catch (Exception e) {
                Log.w(TAG, "回传资料结果异常", e);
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
            searchBilingual(null, aliasResolver, provider, query, RequestScheduler.Priority.MANUAL, SearchMode.PANEL, false, false, outcome -> {
                synchronized (stateLock) {
                    if (outcome.failed) recordFailedSourceLocked(failedSources, provider);
                    appendCandidatesLocked(accepted, seen, provider, outcome.candidates);
                }
                onProviderCandidates(accepted, failedSources, stateLock, pending, version, callback);
            });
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

    /** 去重键同时录入标题、英文原名、IMDb 编号与来源条目编号，使同一条目跨来源及两轮搜索不重复。 */
    private List<String> dedupeKeys(MetadataCandidate candidate) {
        List<String> keys = new ArrayList<>(4);
        String title = TitleMatcher.normalize(candidate.title);
        if (!title.isEmpty()) keys.add(title + "|" + candidate.year + "|" + candidate.mediaType);
        String original = TitleMatcher.normalize(candidate.originalTitle);
        if (!original.isEmpty() && !original.equals(title)) keys.add(original + "|" + candidate.year + "|" + candidate.mediaType);
        String imdbId = ImdbDictionary.normalizeId(candidate.imdbId);
        if (!imdbId.isEmpty()) keys.add("imdb|" + imdbId);
        String providerId = candidate.provider == null ? "" : candidate.provider;
        String externalId = candidate.externalId == null ? "" : candidate.externalId;
        if (!providerId.isEmpty() && !externalId.isEmpty()) keys.add("id|" + providerId + "|" + externalId);
        return keys;
    }

    /** 只读缓存：依次检查条目锁定、按键锁定、条目映射与原映射详情，不发起网络请求。 */
    @Nullable
    MediaMetadata peekCached(Vod vod) {
        if (vod == null || !MediaMetadataSetting.isEnrichEnabled()) return null;
        VodQuery query = VodQuery.from(vod);
        if (!query.isValid()) return null;
        MetadataCandidate lock = MetadataCache.getItemLock(query.itemKey);
        if (lock == null) lock = MetadataCache.getLock(query.key);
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
            if (mapping == null || !isCandidateAdmissible(query, mapping)) continue;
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

    /** 条目映射可用性：弱查询允许跨类型复用；完整查询类型冲突时忽略，且候选仍须通过准入校验。 */
    @Nullable
    private MetadataCandidate itemMapBinding(VodQuery query) {
        if (query == null || query.itemKey.isEmpty()) return null;
        MetadataCandidate binding = MetadataCache.getItemMap(query.itemKey);
        if (binding == null || binding.provider == null || binding.provider.isEmpty() || binding.externalId == null || binding.externalId.isEmpty()) return null;
        if (query.typeKnown) {
            String queryType = normalizeMediaType(query.mediaType);
            String bindingType = normalizeMediaType(binding.mediaType);
            if (!queryType.isEmpty() && !bindingType.isEmpty() && !queryType.equals(bindingType)) return null;
        }
        return isCandidateAdmissible(query, binding) ? binding : null;
    }

    private static String normalizeMediaType(@Nullable String mediaType) {
        return mediaType == null ? "" : mediaType.trim().toLowerCase(java.util.Locale.ROOT);
    }

    @Nullable
    private CacheHit findItemMapHit(VodQuery query, List<MetadataProvider> providers) {
        MetadataCandidate binding = itemMapBinding(query);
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

    /** 搜索包装模式：主链按阈值与 IMDb 一致性选候选，面板只判主语言是否有可用候选。 */
    private enum SearchMode {
        CHAIN,
        PANEL
    }

    /** 单轮搜索的实际方向与关键词，用于搜索/未命中缓存与详情未命中缓存。 */
    private static final class SearchRound {

        final String direction;
        final String keyword;

        SearchRound(String direction, String keyword) {
            this.direction = direction;
            this.keyword = keyword == null ? "" : keyword;
        }
    }

    /** 双语搜索包装的输出：合并后的候选、主链选中候选与命中的搜索轮次。 */
    private static final class SearchOutcome {

        List<MetadataCandidate> candidates;
        MetadataCandidate picked;
        SearchRound round;
        boolean failed;
    }

    private interface SearchCallback {
        void onResult(SearchOutcome outcome);
    }

    /** 单次加载/面板请求内共享的别名解析 single-flight：成功、空结果或失败结果都只解析一次。 */
    private static final class AliasResolver {

        private final String keyword;
        private final int year;
        private final String mediaType;
        private final List<TitleDictionary.Callback> waiters = new ArrayList<>();
        private String result;
        private boolean started;
        private boolean finished;

        AliasResolver(String keyword, int year, @Nullable String mediaType) {
            this.keyword = keyword == null ? "" : keyword;
            this.year = Math.max(0, year);
            this.mediaType = mediaType == null ? "" : mediaType;
        }

        void resolve(RequestScheduler.Priority priority, TitleDictionary.Callback callback) {
            String value;
            boolean completed;
            boolean starter = false;
            synchronized (this) {
                completed = finished;
                value = result;
                if (!completed) {
                    waiters.add(callback);
                    if (!started) {
                        started = true;
                        starter = true;
                    }
                }
            }
            if (completed) {
                callback.onResult(value);
                return;
            }
            if (!starter) return;
            try {
                TitleDictionary.resolveAlias(keyword, year, mediaType, priority, alias -> finish(alias == null ? "" : alias.trim()));
            } catch (Exception e) {
                Log.w(TAG, "发起译名解析异常: " + keyword, e);
                finish("");
            }
        }

        private void finish(String value) {
            List<TitleDictionary.Callback> pending;
            synchronized (this) {
                if (finished) return;
                finished = true;
                result = value == null ? "" : value;
                pending = new ArrayList<>(waiters);
                waiters.clear();
            }
            for (TitleDictionary.Callback waiter : pending) {
                try {
                    waiter.onResult(result);
                } catch (Exception e) {
                    Log.w(TAG, "译名回调执行异常: " + keyword, e);
                }
            }
        }
    }

    private static final class Listener {

        final MediaMetadataService.Callback callback;
        final Object tag;
        volatile boolean cancelled;

        Listener(MediaMetadataService.Callback callback, Object tag) {
            this.callback = callback;
            this.tag = tag;
        }
    }

    private static final class LoadOperation {

        final VodQuery query;
        final Mode mode;
        final RequestScheduler.Priority priority;
        final String retryProviderId;
        /** 本次加载共享的别名解析：成功、空结果与失败结果都只在本次操作内复用。 */
        final AliasResolver aliasResolver;
        final List<Listener> listeners = new ArrayList<>();
        final AtomicReference<MediaMetadata> latest = new AtomicReference<>();
        final AtomicBoolean stillsFinished = new AtomicBoolean(false);
        final Set<String> failedProviders = new LinkedHashSet<>();
        volatile boolean cancelled;
        volatile boolean completed;
        boolean cachedEmitted;
        MediaMetadata cachedMetadata;
        boolean emitted;
        boolean mainDone;
        boolean enhancementPending;
        boolean completeNotified;
        boolean stillsStarted;
        boolean keyGap;
        boolean retryTargetSucceeded;
        int pendingAsync;
        VodQuery detailQuery;
        MetadataProvider primary;
        List<MetadataProvider> providers;
        ScheduledFuture<?> enhancementWatchdog;
        ScheduledFuture<?> stillsWatchdog;

        LoadOperation(VodQuery query, Mode mode, RequestScheduler.Priority priority, @Nullable String retryProviderId) {
            this.query = query;
            this.mode = mode;
            this.priority = priority;
            this.retryProviderId = retryProviderId;
            this.aliasResolver = new AliasResolver(query.searchKeyword(), query.year, query.mediaType);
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
