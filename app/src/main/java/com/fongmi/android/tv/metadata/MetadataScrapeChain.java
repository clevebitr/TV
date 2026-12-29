package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单次资料任务的显式阶段管线：
 * BINDING（缓存锁定/映射命中）→ SEARCH（按主源顺序串行回退）→ DETAIL（详情）→ ENHANCE（异步增强）
 * → AGGREGATE（候补源顺序补位）→ TRANSLATE（译文）→ STILLS（剧照回退）→ COMMIT（写缓存与回调）。
 * 所有阶段回调都校验操作令牌；缓存写入与结果投递只在 commitDraft / publishMain 单点发生。
 */
final class MetadataScrapeChain {

    private static final String TAG = "MetadataScrapeChain";

    private interface DetailOutcome {

        void onDetail(@Nullable MediaMetadata metadata, boolean failed);

        default void onEnhancement(MediaMetadata enhanced) {
        }

        default void onEnhancementDone() {
        }
    }

    private interface CollectCallback {
        void onResult(@Nullable MediaMetadata metadata, boolean failed);
    }

    private interface RetryDetailCallback {
        void onResult(@Nullable MediaMetadata metadata);
    }

    /** AUTO 主链详情任务上下文：避免在入口与回调之间传递长参数列表。 */
    private static final class AutoDetail {

        final MetadataProvider provider;
        final MetadataCandidate mapping;
        final List<MetadataProvider> providers;
        final int index;
        final boolean forceNetwork;
        final boolean locked;

        AutoDetail(MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, boolean forceNetwork, boolean locked) {
            this.provider = provider;
            this.mapping = mapping;
            this.providers = providers;
            this.index = index;
            this.forceNetwork = forceNetwork;
            this.locked = locked;
        }
    }

    private interface CandidateHandler {
        void onCandidate(MetadataCandidate candidate, SearchRound round);
    }

    /** 聚合阶段上下文：串行尝试候补源，看门狗兜底。 */
    private static final class AggregateContext {

        final VodQuery detailQuery;
        final List<MetadataProvider> secondaries;
        /** 候补阶段确实成功拿到详情的来源，只有它们才写剧照未命中，失败/超时来源保留后续回退机会。 */
        final Set<String> succeeded = Collections.synchronizedSet(new HashSet<>());
        final AtomicBoolean finished = new AtomicBoolean();
        final AtomicReference<ScheduledFuture<?>> watchdog = new AtomicReference<>();

        AggregateContext(VodQuery detailQuery, List<MetadataProvider> secondaries) {
            this.detailQuery = detailQuery;
            this.secondaries = secondaries;
        }
    }

    /** 剧照回退上下文：串行尝试剧照来源，看门狗兜底。 */
    private static final class StillsContext {

        final VodQuery detailQuery;
        final List<MetadataProvider> sources;
        final AtomicBoolean finished = new AtomicBoolean();
        final AtomicReference<ScheduledFuture<?>> watchdog = new AtomicReference<>();

        StillsContext(VodQuery detailQuery, List<MetadataProvider> sources) {
            this.detailQuery = detailQuery;
            this.sources = sources;
        }
    }

    private final MetadataEnrichmentOrchestrator orch;
    private final MetadataCacheLookup lookup;
    private final MetadataOperation op;
    /** 详情缓存落盘锁：草稿变更在 stateLock 内串行，Room 写入在独立写锁内按版本顺序执行，不阻塞状态读写。 */
    private final Object writeLock = new Object();
    private long draftRevision;
    private long flushedRevision;

    MetadataScrapeChain(MetadataEnrichmentOrchestrator orch, MetadataOperation op) {
        this.orch = orch;
        this.lookup = orch.lookup();
        this.op = op;
    }

    void run() {
        try {
            if (aborted()) return;
            if (!MediaMetadataSetting.isEnrichEnabled()) {
                finishWithoutResult();
                return;
            }
            ScrapeConfig config = MetadataCache.getItemConfig(op.query);
            synchronized (op.stateLock) {
                op.itemConfig = config;
            }
            switch (op.mode) {
                case RETRY_PROVIDER:
                    phase(MetadataOperation.Phase.SEARCH);
                    runRetry();
                    return;
                case SET_PRIMARY:
                    phase(MetadataOperation.Phase.SEARCH);
                    runSetPrimary();
                    return;
                case REAGGREGATE:
                    phase(MetadataOperation.Phase.AGGREGATE);
                    runReaggregate();
                    return;
                default:
                    phase(MetadataOperation.Phase.BINDING);
                    runAuto();
            }
        } catch (Exception e) {
            AppLog.w(TAG, "资料任务执行异常: " + op.query.key, e);
            finishWithoutResult();
        }
    }

    // ---------------------------------------------------------------- 基础状态与单点提交

    private boolean aborted() {
        return op.isAborted();
    }

    private void phase(MetadataOperation.Phase value) {
        MetadataOperation.Phase previous = op.phase;
        if (previous == value) return;
        op.phase = value;
        AppLog.d(TAG, "阶段推进: " + op.query.key + " " + previous + " -> " + value);
    }

    /** 详情缓存落盘：按草稿版本顺序写入，较早版本的慢写不会覆盖较新版本。 */
    private void flushDetail(@Nullable MediaMetadata metadata, long revision) {
        if (metadata == null) return;
        synchronized (writeLock) {
            if (revision < flushedRevision) return;
            flushedRevision = revision;
            MetadataCache.putDetail(metadata, ttl());
        }
    }

    private long ttl() {
        return MediaMetadataSetting.getCacheTtlMillis();
    }

    @Nullable
    private ScrapeConfig itemConfig() {
        synchronized (op.stateLock) {
            return op.itemConfig;
        }
    }

    @Nullable
    private MediaMetadata currentDraft() {
        synchronized (op.stateLock) {
            return op.draft;
        }
    }

    private MediaMetadata setDraft(@Nullable MediaMetadata metadata) {
        if (metadata == null) return null;
        synchronized (op.stateLock) {
            if (op.isAborted()) return null;
            op.draft = metadata;
            return metadata;
        }
    }

    /** 单点提交：操作锁内更新草稿与版本号，锁外按版本顺序落盘并按变更情况投递。 */
    private MediaMetadata commitDraft(@Nullable MediaMetadata metadata, boolean deliver) {
        return commitDraft(metadata, deliver, false);
    }

    /**
     * mergeDraft=true 时在操作锁内把当前草稿里的新增字段并入待提交结果，
     * 避免异步增强等晚到更新被较早快照以更高版本号覆盖。
     */
    private MediaMetadata commitDraft(@Nullable MediaMetadata metadata, boolean deliver, boolean mergeDraft) {
        if (metadata == null) return null;
        MediaMetadata snapshot;
        boolean shouldDeliver;
        long revision;
        synchronized (op.stateLock) {
            if (op.isAborted()) return null;
            MediaMetadata next = mergeDraft && op.draft != null && op.draft != metadata
                    ? MediaMetadataAggregator.applyEnhancement(metadata, op.draft)
                    : metadata;
            op.draft = next;
            snapshot = next;
            op.emitted = true;
            shouldDeliver = deliver && op.lastDelivered != next;
            if (deliver) op.lastDelivered = next;
            revision = ++draftRevision;
        }
        flushDetail(snapshot, revision);
        if (shouldDeliver) orch.deliverResult(op, snapshot);
        return snapshot;
    }

    /** 并入异步增强或剧照结果：只在内容变化时写缓存并按需投递。 */
    private void mergeEnhanced(@Nullable MediaMetadata enhanced, String providerId, boolean enhancementOnly, boolean deliver) {
        if (enhanced == null || aborted()) return;
        MediaMetadata snapshot;
        boolean shouldDeliver;
        long revision;
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            MediaMetadata before = op.draft;
            MediaMetadata merged = enhancementOnly
                    ? (before == null ? null : MediaMetadataAggregator.applyEnhancementOnly(before, enhanced, providerId))
                    : (before == null ? MediaMetadataAggregator.tagFieldSources(enhanced, providerId) : MediaMetadataAggregator.applyEnhancement(before, enhanced));
            if (merged == null || merged == before) return;
            op.draft = merged;
            snapshot = merged;
            op.emitted = true;
            shouldDeliver = deliver && op.lastDelivered != merged;
            if (deliver) op.lastDelivered = merged;
            revision = ++draftRevision;
        }
        flushDetail(snapshot, revision);
        if (shouldDeliver) orch.deliverResult(op, snapshot);
    }

    private void emitCached(MediaMetadata metadata) {
        if (metadata == null) return;
        synchronized (op.stateLock) {
            if (op.isAborted() || op.emitted) return;
            op.emitted = true;
            op.draft = metadata;
            op.lastDelivered = metadata;
        }
        orch.deliverResult(op, metadata);
    }

    /** 主来源结果就绪后的统一落盘与投递：操作锁内更新草稿上下文，锁外按版本写缓存并回调。 */
    private void applyPrimaryResult(MetadataProvider provider, VodQuery detailQuery, List<MetadataProvider> providers, MediaMetadata primary) {
        long revision;
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            op.draft = primary;
            op.detailQuery = detailQuery;
            op.primary = provider;
            op.providers = providers;
            op.emitted = true;
            op.lastDelivered = primary;
            revision = ++draftRevision;
        }
        flushDetail(primary, revision);
        orch.deliverResult(op, primary);
    }

    // ---------------------------------------------------------------- 诊断与回调

    private void markSuccess(String providerId, String reason) {
        if (isBlank(providerId)) return;
        orch.diagnostics().recordSuccess(op.query.key, providerId, reason);
        synchronized (op.stateLock) {
            op.failedProviders.remove(providerId);
        }
    }

    private void markNoResult(String providerId, String reason) {
        if (isBlank(providerId)) return;
        orch.diagnostics().recordNoResult(op.query.key, providerId, reason);
    }

    private void markFailure(String providerId, MetadataSourceDiagnostics.State state, String reason, boolean notify) {
        if (isBlank(providerId)) return;
        orch.diagnostics().recordFailure(op.query.key, providerId, state, reason);
        if (!notify) return;
        synchronized (op.stateLock) {
            op.failedProviders.add(providerId);
        }
    }

    private void markFailure(String providerId, MetadataSourceDiagnostics.State state, String reason) {
        markFailure(providerId, state, reason, true);
    }

    /** 把选优阶段算出的置信度写入详情，供缓存、面板与详情页提示使用。 */
    private static MediaMetadata applyConfidence(MediaMetadata metadata, @Nullable MetadataCandidate mapping) {
        if (metadata == null || mapping == null) return metadata;
        MatchConfidence confidence = mapping.manual ? MatchConfidence.HIGH : (mapping.confidence == null ? MatchConfidence.HIGH : mapping.confidence);
        return metadata.getMatchConfidence() == confidence ? metadata : metadata.toBuilder().matchConfidence(confidence).build();
    }

    private void rememberImdb(VodQuery query, @Nullable MediaMetadata metadata) {
        if (query == null || metadata == null) return;
        String imdbId = metadata.getImdbId();
        if (imdbId == null || imdbId.isEmpty()) return;
        ImdbDictionary.remember(query.title, query.year, imdbId);
    }

    private void prepareSupplementing(boolean supplementing) {
        boolean notify = false;
        synchronized (op.stateLock) {
            op.supplementing = supplementing;
            if (supplementing && !op.supplementNotified) {
                op.supplementNotified = true;
                notify = true;
            }
        }
        if (notify) orch.deliverSupplementing(op);
    }

    private void completeMain() {
        boolean notify = false;
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            if (!op.completeNotified) {
                op.completeNotified = true;
                notify = true;
            }
        }
        if (notify) orch.deliverComplete(op);
    }

    /** 任务收尾：按是否已有结果决定回传 null/失败来源，并保证 onComplete 只投递一次。 */
    private void finishOperation() {
        boolean deliverNull;
        boolean notifyFailed;
        boolean notifyComplete = false;
        List<String> failedIds;
        synchronized (op.stateLock) {
            if (op.completed || op.cancelled) return;
            op.completed = true;
            boolean scrapeMode = op.mode == MetadataEnrichmentOrchestrator.Mode.SET_PRIMARY
                    || op.mode == MetadataEnrichmentOrchestrator.Mode.RETRY_PROVIDER
                    || op.mode == MetadataEnrichmentOrchestrator.Mode.REAGGREGATE;
            deliverNull = !op.emitted && !scrapeMode;
            notifyFailed = !op.emitted || (op.keyGap && !op.failedProviders.isEmpty());
            failedIds = new ArrayList<>(op.failedProviders);
            if (!op.completeNotified) {
                op.completeNotified = true;
                notifyComplete = true;
            }
        }
        op.phase = MetadataOperation.Phase.DONE;
        orch.removeOperation(op);
        if (deliverNull) orch.deliverNull(op);
        if (notifyFailed) orch.deliverFailed(op, failedIds);
        if (notifyComplete) orch.deliverComplete(op);
    }

    private void finishWithoutResult() {
        if (op.isAborted()) return;
        finishOperation();
    }

    private void completeFromCache() {
        if (aborted()) return;
        completeMain();
        finishOperation();
    }

    // ---------------------------------------------------------------- AUTO / REFRESH

    private void runAuto() {
        List<MetadataProvider> providers = lookup.primaryOrder(op.query);
        if (providers.isEmpty()) {
            finishWithoutResult();
            return;
        }
        boolean forceRefresh = op.mode == MetadataEnrichmentOrchestrator.Mode.REFRESH;
        LockHit lockHit = MetadataCache.findLockHit(op.query, providers);
        if (lockHit != null) {
            startAutoDetail(new AutoDetail(lockHit.provider, lockHit.candidate, providers, providers.indexOf(lockHit.provider), forceRefresh, true));
            return;
        }
        MetadataCandidate binding = MetadataCache.getItemMapBinding(op.query);
        if (binding != null) {
            MetadataProvider provider = lookup.providerById(binding.provider);
            if (provider != null && provider.isAvailable()) {
                startAutoDetail(new AutoDetail(provider, binding, moveToFront(providers, provider), 0, forceRefresh, false));
                return;
            }
        }
        CacheHit hit = lookup.findMappingDetail(op.query, providers);
        if (hit != null) {
            startAutoDetail(new AutoDetail(hit.provider, hit.mapping, providers, providers.indexOf(hit.provider), forceRefresh, false));
            return;
        }
        if (forceRefresh) prepareRefresh();
        searchProvider(providers, 0);
    }

    /** 刷新找不到当前主源时清掉该条目的搜索、映射与未命中缓存，便于重新匹配；详情与手动锁定不受影响。 */
    private void prepareRefresh() {
        List<String> ids = new ArrayList<>();
        for (MetadataProvider provider : orch.allProviders()) ids.add(provider.id());
        MetadataCache.clearQuery(op.query.key, ids);
    }

    private void startAutoDetail(AutoDetail task) {
        if (aborted()) return;
        phase(MetadataOperation.Phase.DETAIL);
        MetadataProvider provider = task.provider;
        int season = effectiveSeason(op.query, task.mapping);
        MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(provider.id(), task.mapping.externalId, season));
        MediaMetadata cached = MetadataCache.parseDetail(entry);
        if (cached != null) {
            MediaMetadata tuned = applyConfidence(cached, task.mapping);
            if (tuned != cached) {
                cached = tuned;
                MetadataCache.putDetail(cached, ttl());
            }
        }
        boolean freshCached = cached != null && entry.isFresh(System.currentTimeMillis());
        if (cached != null) emitCached(cached);
        if (freshCached && !task.forceNetwork) {
            completeFromCache();
            return;
        }
        SearchRound round = MetadataSearchEngine.roundFromMapping(task.mapping, op.query);
        if (!task.locked && !task.forceNetwork && MetadataCache.hasFreshMiss(provider.id(), op.query.key, round.direction, round.keyword)) {
            if (cached != null) completeFromCache();
            else searchProvider(task.providers, task.index + 1);
            return;
        }
        boolean hadCached = cached != null;
        VodQuery detailQuery = detailQueryFor(op.query, task.mapping, season);
        AtomicBoolean detailReady = new AtomicBoolean();
        runDetail(provider, detailQuery, task.mapping.externalId, provider.hasAsyncEnhancement(), new DetailOutcome() {
            @Override
            public void onDetail(@Nullable MediaMetadata metadata, boolean failed) {
                if (metadata != null && !failed) detailReady.set(true);
                handleAutoDetail(task, metadata, failed, detailQuery, round, hadCached);
            }

            @Override
            public void onEnhancement(MediaMetadata enhanced) {
                mergeEnhanced(enhanced, provider.id(), false, true);
            }

            @Override
            public void onEnhancementDone() {
                if (aborted() || !detailReady.get()) return;
                startSupplement(provider, detailQuery, task.providers, currentDraft());
            }
        });
    }

    private void handleAutoDetail(AutoDetail task, @Nullable MediaMetadata metadata, boolean failed, VodQuery detailQuery, SearchRound round, boolean hadCached) {
        if (aborted()) return;
        MetadataProvider provider = task.provider;
        if (metadata == null) {
            if (failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
            else markNoResult(provider.id(), "详情无结果");
            if (task.locked) {
                finishWithoutResult();
                return;
            }
            MetadataCache.putMiss(provider.id(), op.query.key, round.direction, round.keyword);
            if (hadCached) completeFromCache();
            else searchProvider(task.providers, task.index + 1);
            return;
        }
        if (!task.mapping.manual && !task.locked && detailConflicts(op.query, metadata)) {
            markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情年份与查询不符");
            MetadataCache.putMiss(provider.id(), op.query.key, round.direction, round.keyword);
            if (hadCached) completeFromCache();
            else searchProvider(task.providers, task.index + 1);
            return;
        }
        MediaMetadata primary = applyConfidence(MediaMetadataAggregator.tagFieldSources(metadata, provider.id()), task.mapping);
        rememberImdb(detailQuery, primary);
        MetadataCandidate mapping = task.mapping;
        if (isBlank(mapping.imdbId) && !isBlank(primary.getImdbId())) mapping.imdbId = primary.getImdbId();
        if (isBlank(mapping.searchDirection)) {
            mapping.searchDirection = round.direction;
            mapping.searchKeyword = round.keyword;
        }
        mapping.season = detailQuery.season;
        MetadataCache.putResolvedMapping(provider.id(), op.query, mapping, ttl());
        markSuccess(provider.id(), "详情成功");
        boolean supplementing = MediaMetadataAggregator.willSupplement(detailQuery, provider, primary, task.providers, orch.allProviders(), itemConfig());
        prepareSupplementing(supplementing);
        applyPrimaryResult(provider, detailQuery, task.providers, primary);
        if (provider.hasAsyncEnhancement()) {
            phase(MetadataOperation.Phase.ENHANCE);
            return;
        }
        startSupplement(provider, detailQuery, task.providers, primary);
    }

    /** 按主源顺序串行：有新鲜映射直接拉详情，否则先搜索再拉详情，失败回退下一个来源。 */
    private void searchProvider(List<MetadataProvider> providers, int index) {
        if (aborted()) return;
        if (index >= providers.size()) {
            finishWithoutResult();
            return;
        }
        phase(MetadataOperation.Phase.SEARCH);
        MetadataProvider provider = providers.get(index);
        MetadataCandidate binding = MetadataCache.getItemMapBinding(op.query);
        if (binding != null && provider.id().equals(binding.provider)) {
            startAutoDetail(new AutoDetail(provider, binding, providers, index, false, false));
            return;
        }
        MetadataCandidate mapping = MetadataCache.getFreshMapping(op.query, provider.id());
        if (mapping != null) {
            startAutoDetail(new AutoDetail(provider, mapping, providers, index, false, false));
            return;
        }
        try {
            MetadataSearchEngine.search(new SearchRequest(op, op.aliasResolver, provider, op.query, op.priority, SearchMode.CHAIN, true, true, new SearchCallback() {
                @Override
                public void onResult(SearchOutcome outcome) {
                    if (aborted()) return;
                    MetadataCandidate candidate = outcome == null ? null : outcome.picked;
                    if (candidate == null) {
                        if (outcome != null && outcome.failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "搜索请求失败");
                        else markNoResult(provider.id(), "无匹配候选");
                        searchProvider(providers, index + 1);
                        return;
                    }
                    SearchRound round = outcome.round == null ? MetadataSearchEngine.mainSearchRound(op.query) : outcome.round;
                    candidate.searchDirection = round.direction;
                    candidate.searchKeyword = round.keyword;
                    MetadataCache.putMapping(provider.id(), op.query.key, candidate, ttl());
                    startAutoDetail(new AutoDetail(provider, candidate, providers, index, false, false));
                }
            }));
        } catch (Exception e) {
            AppLog.w(TAG, "调用来源搜索异常: " + provider.id() + " " + op.query.key, e);
            markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "搜索调用异常");
            searchProvider(providers, index + 1);
        }
    }

    // ---------------------------------------------------------------- 聚合 → 翻译 → 提交

    /** 主来源详情就绪后的共享补位入口：按策略决定是否启动候补聚合，否则直接收尾。 */
    private void startSupplement(MetadataProvider primaryProvider, VodQuery detailQuery, List<MetadataProvider> providers, @Nullable MediaMetadata primary) {
        if (aborted()) return;
        if (primary == null) {
            finishWithoutResult();
            return;
        }
        phase(MetadataOperation.Phase.AGGREGATE);
        boolean override = MediaMetadataAggregator.isOverride(itemConfig());
        boolean needed = override || MetadataEnrichmentPolicy.needsSupplement(detailQuery, primary);
        List<MetadataProvider> secondaries = needed
                ? MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, providers, orch.allProviders(), MetadataEnrichmentPolicy.supplementPriorities(detailQuery, primary), itemConfig())
                : new ArrayList<>();
        boolean supplementing = needed && !secondaries.isEmpty();
        prepareSupplementing(supplementing);
        if (!supplementing) {
            finishAggregation(detailQuery, null);
            return;
        }
        AggregateContext ctx = new AggregateContext(detailQuery, secondaries);
        ctx.watchdog.set(Task.scheduler().schedule(() -> finishAggregate(ctx), MetadataEnrichmentPolicy.AGGREGATE_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        runAggregate(ctx, 0);
    }

    private void runAggregate(AggregateContext ctx, int index) {
        if (aborted() || ctx.finished.get()) return;
        MediaMetadata current = currentDraft();
        if (current == null || index >= ctx.secondaries.size()) {
            finishAggregate(ctx);
            return;
        }
        boolean override = MediaMetadataAggregator.isOverride(itemConfig());
        MetadataProvider provider = ctx.secondaries.get(index);
        if (!override) {
            boolean keyGap = MetadataEnrichmentPolicy.needsKeySupplement(op.query, current);
            boolean stillGap = MetadataEnrichmentPolicy.needsEpisodeStills(op.query, current);
            boolean reviewGap = current.getComments().isEmpty();
            if (!keyGap && !stillGap && !reviewGap) {
                finishAggregate(ctx);
                return;
            }
            if (!keyGap) {
                boolean capable = (!reviewGap || provider.capabilities().contains(MetadataCapability.REVIEWS))
                        && (!stillGap || provider.capabilities().contains(MetadataCapability.EPISODE_STILLS));
                if (!capable) {
                    runAggregate(ctx, index + 1);
                    return;
                }
            }
        }
        try {
            MetadataSearchEngine.search(new SearchRequest(op, op.aliasResolver, provider, op.query, op.priority, SearchMode.STRICT, true, true, outcome -> {
                if (aborted() || ctx.finished.get()) return;
                try {
                    if (outcome == null) {
                        runAggregate(ctx, index + 1);
                        return;
                    }
                    if (outcome.failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "聚合搜索失败");
                    MetadataCandidate candidate = outcome.failed ? null : outcome.picked;
                    if (candidate == null) {
                        if (!outcome.failed) markNoResult(provider.id(), "聚合无匹配候选");
                        runAggregate(ctx, index + 1);
                        return;
                    }
                    VodQuery detailQuery = detailQueryFor(op.query, candidate, candidate.season > 0 ? candidate.season : op.query.season);
                    MediaMetadata cachedDetail = lookup.freshCachedDetail(provider, detailQuery, candidate);
                    if (cachedDetail != null) {
                        markSuccess(provider.id(), "聚合详情缓存命中");
                        ctx.succeeded.add(provider.id());
                        mergeAggregate(provider, detailQuery, cachedDetail, override);
                        runAggregate(ctx, index + 1);
                        return;
                    }
                    fetchAggregateDetail(ctx, provider, detailQuery, candidate, index, override);
                } catch (Exception e) {
                    AppLog.w(TAG, "处理候补搜索结果异常: " + provider.id(), e);
                    markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "聚合处理异常");
                    runAggregate(ctx, index + 1);
                }
            }));
        } catch (Exception e) {
            AppLog.w(TAG, "候补来源搜索异常: " + provider.id(), e);
            markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "聚合搜索异常");
            runAggregate(ctx, index + 1);
        }
    }

    private void fetchAggregateDetail(AggregateContext ctx, MetadataProvider provider, VodQuery detailQuery, MetadataCandidate candidate, int index, boolean override) {
        collectDetail(provider, detailQuery, candidate.externalId, false, null, (detail, failed) -> {
            if (aborted() || ctx.finished.get()) return;
            if (detail == null) {
                if (failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "聚合详情失败");
                else markNoResult(provider.id(), "聚合详情无结果");
            } else {
                markSuccess(provider.id(), "聚合详情成功");
                ctx.succeeded.add(provider.id());
                mergeAggregate(provider, detailQuery, detail, override);
            }
            runAggregate(ctx, index + 1);
        });
    }

    private void mergeAggregate(MetadataProvider provider, VodQuery detailQuery, MediaMetadata detail, boolean override) {
        if (aborted()) return;
        rememberImdb(detailQuery, detail);
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            MediaMetadata before = op.draft;
            MediaMetadata merged = before == null ? detail : MediaMetadataAggregator.merge(before, detail, provider, override);
            if (merged != before) op.draft = merged;
        }
    }

    private void finishAggregate(AggregateContext ctx) {
        if (!ctx.finished.compareAndSet(false, true)) return;
        ScheduledFuture<?> future = ctx.watchdog.get();
        if (future != null) future.cancel(false);
        if (aborted()) return;
        Set<String> succeeded;
        synchronized (ctx.succeeded) {
            succeeded = new HashSet<>(ctx.succeeded);
        }
        finishAggregation(ctx.detailQuery, succeeded);
    }

    private void finishAggregation(VodQuery detailQuery, @Nullable Set<String> succeeded) {
        if (aborted()) return;
        MediaMetadata current = currentDraft();
        if (current == null) {
            finishWithoutResult();
            return;
        }
        boolean keyGap = MetadataEnrichmentPolicy.needsKeySupplement(op.query, current);
        boolean notifySupplementFinished = false;
        synchronized (op.stateLock) {
            op.keyGap = keyGap;
            if (op.supplementing && !op.supplementFinishedNotified) {
                op.supplementFinishedNotified = true;
                notifySupplementFinished = true;
            }
        }
        if (notifySupplementFinished) orch.deliverSupplementFinished(op);
        // 只有成功拿到详情的候补来源才记剧照未命中；失败或超时来源留给剧照回退再试
        if ("tv".equals(detailQuery.mediaType) && succeeded != null) {
            for (String id : succeeded) MetadataCache.putStillsMiss(id, op.query.key);
        }
        finalizeScrapeResult(current, true);
    }

    // ---------------------------------------------------------------- 剧照回退

    private void startStills(MediaMetadata current) {
        VodQuery detailQuery;
        MetadataProvider primary;
        List<MetadataProvider> providers;
        StillsContext ctx = null;
        synchronized (op.stateLock) {
            if (op.isAborted() || op.stillsStarted) return;
            detailQuery = op.detailQuery;
            primary = op.primary;
            providers = op.providers;
        }
        if (detailQuery == null || !MetadataEnrichmentPolicy.needsEpisodeStills(detailQuery, current)) {
            finishOperation();
            return;
        }
        List<MetadataProvider> ordered = providers == null ? lookup.primaryOrder(op.query) : providers;
        List<MetadataProvider> sources = MetadataEnrichmentPolicy.stillsOrder(primary, ordered, orch.allProviders(), itemConfig());
        // 成功拿到详情的聚合来源已写 stills-miss，失败/超时来源保留剧照回退机会，由 runStillsStep 按 stills-miss 跳过
        if (sources.isEmpty()) {
            finishOperation();
            return;
        }
        synchronized (op.stateLock) {
            if (op.isAborted() || op.stillsStarted) return;
            op.stillsStarted = true;
        }
        phase(MetadataOperation.Phase.STILLS);
        ctx = new StillsContext(detailQuery, sources);
        StillsContext target = ctx;
        target.watchdog.set(Task.scheduler().schedule(() -> finishStills(target), MetadataEnrichmentPolicy.STILLS_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        Task.execute(() -> runStillsStep(target, 0));
    }

    private void runStillsStep(StillsContext ctx, int index) {
        if (aborted() || ctx.finished.get()) return;
        if (index >= ctx.sources.size()) {
            finishStills(ctx);
            return;
        }
        MetadataProvider provider = ctx.sources.get(index);
        if (MetadataCache.hasFreshStillsMiss(provider.id(), op.query.key)) {
            runStillsStep(ctx, index + 1);
            return;
        }
        MetadataCandidate mapping = lookup.freshCachedMapping(ctx.detailQuery, provider);
        if (mapping != null) {
            fetchStillsDetail(ctx, provider, mapping, index);
            return;
        }
        try {
            MetadataSearchEngine.search(new SearchRequest(op, op.aliasResolver, provider, ctx.detailQuery, op.priority, SearchMode.STRICT, true, true, outcome -> {
                if (aborted() || ctx.finished.get()) return;
                MetadataCandidate candidate = outcome == null ? null : outcome.picked;
                if (candidate == null) {
                    MetadataCache.putStillsMiss(provider.id(), op.query.key);
                    if (outcome != null && outcome.failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "剧照回退搜索失败", false);
                    runStillsStep(ctx, index + 1);
                    return;
                }
                fetchStillsDetail(ctx, provider, candidate, index);
            }));
        } catch (Exception e) {
            AppLog.w(TAG, "剧照回退搜索异常: " + provider.id() + " " + op.query.key, e);
            MetadataCache.putStillsMiss(provider.id(), op.query.key);
            runStillsStep(ctx, index + 1);
        }
    }

    private void fetchStillsDetail(StillsContext ctx, MetadataProvider provider, MetadataCandidate mapping, int index) {
        if (aborted() || ctx.finished.get()) return;
        VodQuery detailQuery = detailQueryFor(ctx.detailQuery, mapping, mapping.season > 0 ? mapping.season : ctx.detailQuery.season);
        collectDetail(provider, detailQuery, mapping.externalId, false, null, (detail, failed) -> {
            if (aborted() || ctx.finished.get()) return;
            if (detail == null) {
                MetadataCache.putStillsMiss(provider.id(), op.query.key);
                if (failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "剧照回退详情失败", false);
                else markNoResult(provider.id(), "剧照回退详情无结果");
                runStillsStep(ctx, index + 1);
                return;
            }
            finishStillsDetail(ctx, provider, detailQuery, detail, index);
        });
    }

    private void finishStillsDetail(StillsContext ctx, MetadataProvider provider, VodQuery detailQuery, MediaMetadata detail, int index) {
        if (aborted() || ctx.finished.get()) return;
        rememberImdb(detailQuery, detail);
        boolean merged;
        MediaMetadata snapshot;
        boolean shouldDeliver = false;
        long revision = 0;
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            MediaMetadata before = op.draft;
            MediaMetadata next = before == null ? detail : MediaMetadataAggregator.merge(before, detail, provider, false);
            merged = before == null || next != before;
            if (merged) {
                op.draft = next;
                snapshot = next;
                op.emitted = true;
                shouldDeliver = op.lastDelivered != next;
                if (shouldDeliver) op.lastDelivered = next;
                revision = ++draftRevision;
            } else {
                snapshot = before;
            }
        }
        if (!merged) {
            MetadataCache.putStillsMiss(provider.id(), op.query.key);
            markNoResult(provider.id(), "剧照回退无新增");
            runStillsStep(ctx, index + 1);
            return;
        }
        markSuccess(provider.id(), "剧照回退成功");
        flushDetail(snapshot, revision);
        if (shouldDeliver) orch.deliverResult(op, snapshot);
        runStillsStep(ctx, index + 1);
    }

    private void finishStills(StillsContext ctx) {
        if (!ctx.finished.compareAndSet(false, true)) return;
        ScheduledFuture<?> future = ctx.watchdog.get();
        if (future != null) future.cancel(false);
        if (aborted()) return;
        finishOperation();
    }

    // ---------------------------------------------------------------- 面板重试与主源设定

    private void runRetry() {
        String providerId = op.retryProviderId;
        MetadataProvider provider = lookup.providerById(providerId);
        if (aborted()) return;
        if (provider == null) {
            failScrape(providerId, MetadataSourceDiagnostics.State.SEARCH_FAILED, "来源不存在");
            return;
        }
        if (!provider.isAvailable()) {
            MetadataSourceDiagnostics.State state = provider.requiresKey() && !provider.hasKey() ? MetadataSourceDiagnostics.State.MISSING_KEY : MetadataSourceDiagnostics.State.DISABLED;
            failScrape(provider.id(), state, state == MetadataSourceDiagnostics.State.MISSING_KEY ? "未配置 Key" : "来源已关闭");
            return;
        }
        ScrapeStep step = op.retryStep == null ? ScrapeStep.ALL : op.retryStep;
        if (step == ScrapeStep.ENHANCEMENT && !provider.hasAsyncEnhancement()) {
            failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "来源不支持异步增强");
            return;
        }
        MetadataCacheLookup.Resolved current = lookup.resolveCurrent(op.query, lookup.primaryOrder(op.query));
        if (current.metadata != null) setDraft(current.metadata);
        boolean primaryRole = provider.id().equals(current.primaryProviderId);
        switch (step) {
            case ALL:
                retryAll(provider, current, primaryRole);
                break;
            case SEARCH:
                retrySearch(provider, current, primaryRole);
                break;
            case DETAIL:
                retryDetail(provider, primaryRole);
                break;
            case ENHANCEMENT:
                retryEnhancement(provider, current);
                break;
        }
    }

    private void failScrape(@Nullable String providerId, MetadataSourceDiagnostics.State state, String reason) {
        failScrape(providerId, state, reason, true);
    }

    private void failScrape(@Nullable String providerId, MetadataSourceDiagnostics.State state, String reason, boolean recordDiagnostic) {
        if (!isBlank(providerId)) {
            if (recordDiagnostic) orch.diagnostics().recordFailure(op.query.key, providerId, state, reason);
            synchronized (op.stateLock) {
                op.failedProviders.add(providerId);
            }
        }
        finishOperation();
    }

    /** 面板来源搜索：统一处理失败与无候选的诊断回报，命中后把候选与轮次交给调用方。 */
    private void searchScrape(MetadataProvider provider, VodQuery query, String failedReason, CandidateHandler handler) {
        phase(MetadataOperation.Phase.SEARCH);
        AtomicBoolean handled = new AtomicBoolean(false);
        SearchCallback callback = outcome -> {
            if (!handled.compareAndSet(false, true) || aborted()) return;
            if (outcome == null || outcome.failed) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, failedReason);
                return;
            }
            MetadataCandidate candidate = outcome.picked;
            if (candidate == null) {
                orch.diagnostics().recordNoResult(query.key, provider.id(), "无匹配候选");
                failScrape(provider.id(), MetadataSourceDiagnostics.State.NO_RESULT, "无匹配候选", false);
                return;
            }
            SearchRound round = outcome.round == null ? MetadataSearchEngine.mainSearchRound(query) : outcome.round;
            candidate.searchDirection = round.direction;
            candidate.searchKeyword = round.keyword;
            handler.onCandidate(candidate, round);
        };
        try {
            MetadataSearchEngine.search(new SearchRequest(op, op.aliasResolver, provider, query, op.priority, SearchMode.CHAIN, false, true, callback));
        } catch (Exception e) {
            AppLog.w(TAG, "来源重试搜索异常: " + provider.id() + " " + query.key, e);
            if (!handled.compareAndSet(false, true) || aborted()) return;
            failScrape(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, failedReason);
        }
    }

    private void retryAll(MetadataProvider provider, MetadataCacheLookup.Resolved current, boolean primaryRole) {
        VodQuery query = op.query;
        MetadataCandidate oldMapping = lookup.resolveProviderMapping(query, provider, current);
        MetadataCache.clearProviderQuery(provider.id(), query.key);
        lookup.deleteProviderDetailCaches(query, provider, oldMapping, oldMapping == null ? null : oldMapping.externalId);
        searchScrape(provider, query, "搜索请求失败", (candidate, round) -> {
            MetadataCache.putMapping(provider.id(), query.key, candidate, ttl());
            retryFetchDetail(provider, query, candidate, detail -> {
                if (aborted()) return;
                if (detail == null) {
                    failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
                    return;
                }
                handleRetryDetailSuccess(provider, query, candidate, detail, primaryRole, true);
            });
        });
    }

    private void retrySearch(MetadataProvider provider, MetadataCacheLookup.Resolved current, boolean primaryRole) {
        VodQuery query = op.query;
        MetadataCandidate oldMapping = lookup.resolveProviderMapping(query, provider, current);
        MetadataCache.clearProviderSearch(provider.id(), query.key);
        searchScrape(provider, query, "搜索请求失败", (candidate, round) -> {
            boolean sameMapping = oldMapping != null && !isBlank(oldMapping.externalId) && oldMapping.externalId.equals(candidate.externalId);
            MetadataCache.putMapping(provider.id(), query.key, candidate, ttl());
            int season = effectiveSeason(query, candidate);
            MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(provider.id(), candidate.externalId, season));
            MediaMetadata existing = MetadataCache.parseDetail(entry);
            if (sameMapping && existing != null) {
                handleRetryDetailSuccess(provider, query, candidate, existing, primaryRole, false);
                return;
            }
            retryFetchDetail(provider, query, candidate, detail -> {
                if (aborted()) return;
                if (detail == null) {
                    failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
                    return;
                }
                handleRetryDetailSuccess(provider, query, candidate, detail, primaryRole, true);
            });
        });
    }

    private void retryDetail(MetadataProvider provider, boolean primaryRole) {
        VodQuery query = op.query;
        MetadataCandidate mapping = lookup.resolveProviderMapping(query, provider, null);
        if (mapping == null || isBlank(mapping.externalId)) {
            failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "缺少映射，请先重试搜索");
            return;
        }
        lookup.deleteProviderDetailCaches(query, provider, mapping, mapping.externalId);
        retryFetchDetail(provider, query, mapping, detail -> {
            if (aborted()) return;
            if (detail == null) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
                return;
            }
            handleRetryDetailSuccess(provider, query, mapping, detail, primaryRole, true);
        });
    }

    private void retryEnhancement(MetadataProvider provider, MetadataCacheLookup.Resolved current) {
        VodQuery query = op.query;
        MetadataCandidate mapping = lookup.resolveProviderMapping(query, provider, current);
        if (mapping == null || isBlank(mapping.externalId)) {
            failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "缺少映射，请先重试搜索");
            return;
        }
        MediaMetadata baseline = currentDraft();
        if (baseline == null) baseline = current.metadata;
        if (baseline == null) {
            failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "暂无可合并资料");
            return;
        }
        int season = effectiveSeason(query, mapping);
        VodQuery detailQuery = detailQueryFor(query, mapping, season);
        lookup.deleteProviderDetailCaches(query, provider, mapping, mapping.externalId);
        setDraft(baseline);
        collectDetail(provider, detailQuery, mapping.externalId, true, baseline, (merged, failed) -> {
            if (aborted()) return;
            if (merged == null) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "增强请求失败");
                return;
            }
            rememberImdb(detailQuery, merged);
            markSuccess(provider.id(), provider.id() + " 异步增强成功");
            finalizeScrapeResult(merged, false);
        });
    }

    private void retryFetchDetail(MetadataProvider provider, VodQuery query, MetadataCandidate mapping, RetryDetailCallback callback) {
        int season = effectiveSeason(query, mapping);
        VodQuery detailQuery = detailQueryFor(query, mapping, season);
        collectDetail(provider, detailQuery, mapping.externalId, false, null, (detail, failed) -> {
            if (aborted()) return;
            callback.onResult(detail);
        });
    }

    /**
     * 详情 + 异步增强的统一收集入口：基础结果与增强字段按去重规则累积，只回调一次最终结果。
     * enhancementOnly 时忽略基础详情字段，只把增强并入 baseline 后回调。
     */
    private void collectDetail(MetadataProvider provider, VodQuery detailQuery, String externalId, boolean enhancementOnly, @Nullable MediaMetadata baseline, CollectCallback callback) {
        phase(MetadataOperation.Phase.DETAIL);
        boolean await = provider.hasAsyncEnhancement();
        if (await && enhancementOnly) phase(MetadataOperation.Phase.ENHANCE);
        AtomicReference<MediaMetadata> acc = new AtomicReference<>(enhancementOnly ? baseline : null);
        AtomicBoolean settled = new AtomicBoolean();
        runDetail(provider, detailQuery, externalId, await, new DetailOutcome() {
            @Override
            public void onDetail(@Nullable MediaMetadata metadata, boolean failed) {
                if (aborted() || settled.get()) return;
                if (metadata == null) {
                    if (settled.compareAndSet(false, true)) callback.onResult(null, failed);
                    return;
                }
                if (!enhancementOnly) acc.set(metadata);
                if (await) phase(MetadataOperation.Phase.ENHANCE);
                if (!await && settled.compareAndSet(false, true)) callback.onResult(acc.get(), false);
            }

            @Override
            public void onEnhancement(MediaMetadata enhanced) {
                if (aborted() || settled.get() || enhanced == null) return;
                MediaMetadata base = acc.get();
                if (enhancementOnly) acc.set(base == null ? null : MediaMetadataAggregator.applyEnhancementOnly(base, enhanced, provider.id()));
                else acc.set(base == null ? MediaMetadataAggregator.tagFieldSources(enhanced, provider.id()) : MediaMetadataAggregator.applyEnhancement(base, enhanced));
            }

            @Override
            public void onEnhancementDone() {
                if (aborted() || !settled.compareAndSet(false, true)) return;
                callback.onResult(acc.get(), false);
            }
        });
    }

    /** 详情重试成功：主来源写回并进入聚合主链，候补来源按覆盖规则并入并写回。 */
    private void handleRetryDetailSuccess(MetadataProvider provider, VodQuery query, MetadataCandidate mapping, MediaMetadata detail, boolean primaryRole, boolean freshlyFetched) {
        if (aborted()) return;
        SearchRound ctx = MetadataSearchEngine.roundFromMapping(mapping, query);
        if (isBlank(mapping.searchDirection)) {
            mapping.searchDirection = ctx.direction;
            mapping.searchKeyword = ctx.keyword;
        }
        int season = effectiveSeason(query, mapping);
        mapping.season = season;
        MediaMetadata tagged = applyConfidence(freshlyFetched
                ? MediaMetadataAggregator.tagFieldSources(detail, provider.id())
                : MediaMetadataAggregator.ensureFieldSources(detail, provider.id()), mapping);
        if (isBlank(mapping.imdbId) && !isBlank(tagged.getImdbId())) mapping.imdbId = tagged.getImdbId();
        VodQuery detailQuery = detailQueryFor(query, mapping, season);
        rememberImdb(detailQuery, tagged);
        if (primaryRole) {
            MetadataCandidate lock = MetadataCache.getLockCandidate(query);
            if (lock != null && provider.id().equals(lock.provider)) {
                if (lock.manual) mapping.manual = true;
                MetadataCache.putManualBinding(query, mapping, ttl());
            } else {
                MetadataCache.putResolvedMapping(provider.id(), query, mapping, ttl());
            }
            markSuccess(provider.id(), provider.id() + " 主来源重试成功");
            List<MetadataProvider> providers = lookup.primaryOrder(op.query);
            applyPrimaryResult(provider, detailQuery, providers, tagged);
            startSupplement(provider, detailQuery, providers, tagged);
            return;
        }
        MetadataCache.putMapping(provider.id(), query.key, mapping, ttl());
        MediaMetadata baseline = currentDraft();
        if (baseline == null) baseline = lookup.resolveCurrent(query, lookup.primaryOrder(query)).metadata;
        boolean override = MediaMetadataAggregator.isOverride(itemConfig());
        MediaMetadata merged = baseline == null ? tagged : MediaMetadataAggregator.merge(baseline, tagged, provider, override);
        markSuccess(provider.id(), provider.id() + " 候补来源重试成功");
        finalizeScrapeResult(merged, false);
    }

    private void finalizeScrapeResult(@Nullable MediaMetadata result, boolean startStills) {
        if (aborted()) return;
        if (result == null) {
            finishOperation();
            return;
        }
        if (setDraft(result) == null) return;
        if (!MetadataTranslator.willTranslate(result)) {
            publishResult(result, startStills);
            return;
        }
        phase(MetadataOperation.Phase.TRANSLATE);
        MetadataTranslator.translate(result, op.priority, translated -> {
            if (aborted() || translated == null) return;
            publishResult(translated, startStills, true);
        });
    }

    private void publishResult(@Nullable MediaMetadata metadata, boolean startStills) {
        publishResult(metadata, startStills, false);
    }

    private void publishResult(@Nullable MediaMetadata metadata, boolean startStills, boolean mergeDraft) {
        if (aborted()) return;
        phase(MetadataOperation.Phase.COMMIT);
        MediaMetadata published = commitDraft(metadata, true, mergeDraft);
        if (published == null) return;
        completeMain();
        if (startStills) startStills(published);
        else finishOperation();
    }

    private void runSetPrimary() {
        MetadataProvider provider = lookup.providerById(op.retryProviderId);
        if (aborted()) return;
        if (provider == null) {
            failScrape(op.retryProviderId, MetadataSourceDiagnostics.State.SEARCH_FAILED, "来源不存在");
            return;
        }
        if (!provider.isAvailable()) {
            MetadataSourceDiagnostics.State state = provider.requiresKey() && !provider.hasKey() ? MetadataSourceDiagnostics.State.MISSING_KEY : MetadataSourceDiagnostics.State.DISABLED;
            failScrape(provider.id(), state, state == MetadataSourceDiagnostics.State.MISSING_KEY ? "未配置 Key" : "来源已关闭");
            return;
        }
        VodQuery query = op.query;
        searchScrape(provider, query, "自动匹配搜索失败", (candidate, round) -> {
            candidate.manual = true;
            candidate.season = query.season > 0 ? query.season : candidate.season;
            int season = effectiveSeason(query, candidate);
            VodQuery detailQuery = detailQueryFor(query, candidate, season);
            MediaMetadata cached = lookup.freshCachedDetail(provider, detailQuery, candidate);
            if (cached != null) {
                onSetPrimaryDetail(provider, candidate, detailQuery, cached, false);
                return;
            }
            retryFetchDetail(provider, query, candidate, detail -> {
                if (aborted()) return;
                if (detail == null) {
                    failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
                    return;
                }
                onSetPrimaryDetail(provider, candidate, detailQuery, detail, true);
            });
        });
    }

    private void onSetPrimaryDetail(MetadataProvider provider, MetadataCandidate candidate, VodQuery detailQuery, MediaMetadata detail, boolean freshlyFetched) {
        if (aborted()) return;
        MediaMetadata primary = applyConfidence(freshlyFetched
                ? MediaMetadataAggregator.tagFieldSources(detail, provider.id())
                : MediaMetadataAggregator.ensureFieldSources(detail, provider.id()), candidate);
        VodQuery query = op.query;
        if (isBlank(candidate.imdbId) && !isBlank(primary.getImdbId())) candidate.imdbId = primary.getImdbId();
        candidate.season = effectiveSeason(query, candidate);
        MetadataCache.putManualBinding(query, candidate, ttl());
        rememberImdb(detailQuery, primary);
        markSuccess(provider.id(), provider.id() + " 设为主来源成功");
        List<MetadataProvider> providers = lookup.primaryOrder(op.query);
        applyPrimaryResult(provider, detailQuery, providers, primary);
        startSupplement(provider, detailQuery, providers, primary);
    }

    private void runReaggregate() {
        MetadataCacheLookup.Resolved current = lookup.resolveCurrent(op.query, lookup.primaryOrder(op.query));
        MediaMetadata baseline = current.metadata;
        if (baseline == null) {
            finishWithoutResult();
            return;
        }
        MetadataProvider primaryProvider = lookup.providerById(baseline.getProvider());
        if (primaryProvider == null) primaryProvider = current.provider;
        if (primaryProvider == null) {
            finishWithoutResult();
            return;
        }
        if (!primaryProvider.isAvailable()) {
            MetadataSourceDiagnostics.State state = primaryProvider.requiresKey() && !primaryProvider.hasKey() ? MetadataSourceDiagnostics.State.MISSING_KEY : MetadataSourceDiagnostics.State.DISABLED;
            failScrape(primaryProvider.id(), state, state == MetadataSourceDiagnostics.State.MISSING_KEY ? "未配置 Key" : "来源已关闭");
            return;
        }
        final MetadataProvider targetProvider = primaryProvider;
        VodQuery query = op.query;
        MetadataCandidate mapping = current.mapping != null && targetProvider.id().equals(current.mapping.provider)
                ? current.mapping
                : lookup.resolveProviderMapping(query, targetProvider, current);
        String externalId = baseline.getExternalId();
        if (isBlank(externalId) && mapping != null) externalId = mapping.externalId;
        if (isBlank(externalId)) {
            failScrape(targetProvider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "缺少主来源映射");
            return;
        }
        int season = baseline.getSeason() > 0 ? baseline.getSeason() : effectiveSeason(query, mapping);
        VodQuery detailQuery = mapping != null ? detailQueryFor(query, mapping, season) : query.withSeason(season);
        String targetExternalId = externalId;
        // 关闭候补或覆盖开关后旧字段要能回退，重新聚合必须先拉主来源详情作为干净基线
        collectDetail(targetProvider, detailQuery, targetExternalId, false, null, (detail, failed) -> {
            if (aborted()) return;
            if (detail == null) {
                failScrape(targetProvider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "重新聚合主来源详情失败");
                return;
            }
            rememberImdb(detailQuery, detail);
            MediaMetadata primary = applyConfidence(MediaMetadataAggregator.tagFieldSources(detail, targetProvider.id()), mapping);
            markSuccess(targetProvider.id(), "重新聚合主来源详情成功");
            List<MetadataProvider> providers = lookup.primaryOrder(op.query);
            synchronized (op.stateLock) {
                if (op.isAborted()) return;
                op.draft = primary;
                op.detailQuery = detailQuery;
                op.primary = targetProvider;
                op.providers = providers;
            }
            startSupplement(targetProvider, detailQuery, providers, primary);
        });
    }

    // ---------------------------------------------------------------- 通用辅助

    private void runDetail(MetadataProvider provider, VodQuery detailQuery, String externalId, boolean awaitEnhancement, DetailOutcome outcome) {
        if (aborted()) return;
        try {
            MetadataDetailSession.start(provider, detailQuery, externalId, op.priority, awaitEnhancement && provider.hasAsyncEnhancement(), MetadataEnrichmentPolicy.ENHANCEMENT_TIMEOUT_MS, new MetadataDetailSession.Listener() {
                @Override
                public void onResult(@Nullable MediaMetadata metadata, boolean failed) {
                    if (aborted()) return;
                    try {
                        outcome.onDetail(metadata, failed);
                    } catch (Exception e) {
                        AppLog.w(TAG, "详情结果处理异常: " + provider.id(), e);
                    }
                }

                @Override
                public void onEnhanced(MediaMetadata enhanced) {
                    if (aborted() || enhanced == null) return;
                    try {
                        outcome.onEnhancement(enhanced);
                    } catch (Exception e) {
                        AppLog.w(TAG, "增强结果处理异常: " + provider.id(), e);
                    }
                }

                @Override
                public void onEnhancementFinished() {
                    if (aborted()) return;
                    try {
                        outcome.onEnhancementDone();
                    } catch (Exception e) {
                        AppLog.w(TAG, "增强结束处理异常: " + provider.id(), e);
                    }
                }
            });
        } catch (Exception e) {
            AppLog.w(TAG, "调用详情会话异常: " + provider.id(), e);
            if (!aborted()) outcome.onDetail(null, true);
        }
    }

    private static int effectiveSeason(VodQuery query, @Nullable MetadataCandidate mapping) {
        if (mapping != null && mapping.season > 0) return mapping.season;
        return query == null ? 0 : query.season;
    }

    /** 详情查询使用的季号与媒体类型：弱查询命中剧集候选时按候选类型请求对应详情端点。 */
    private static VodQuery detailQueryFor(VodQuery query, @Nullable MetadataCandidate mapping, int season) {
        VodQuery detailQuery = query.withSeason(season);
        if (mapping != null) detailQuery = detailQuery.withMediaType(mapping.mediaType);
        return detailQuery;
    }

    /** 详情返回后的反向校验：非手动匹配且站点年份已知时，详情年份超容差视为错配。 */
    private static boolean detailConflicts(VodQuery query, MediaMetadata metadata) {
        if (query == null || metadata == null) return false;
        int detailYear = TitleMatcher.parseYear(metadata.getYear());
        return !MetadataCandidateEvaluator.isYearValueCompatible(query, detailYear);
    }

    private static List<MetadataProvider> moveToFront(List<MetadataProvider> providers, MetadataProvider target) {
        List<MetadataProvider> ordered = new ArrayList<>();
        ordered.add(target);
        for (MetadataProvider provider : providers) {
            if (provider != target) ordered.add(provider);
        }
        return ordered;
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

}
