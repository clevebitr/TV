package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Task;

import java.util.ArrayList;
import java.util.LinkedHashSet;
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

    private interface EnhancedDetailCallback {
        void onResult(@Nullable MediaMetadata metadata, boolean success);
    }

    private interface RetryDetailCallback {
        void onResult(@Nullable MediaMetadata metadata);
    }

    /** 聚合阶段上下文：串行尝试候补源，看门狗兜底。 */
    private static final class AggregateContext {

        final VodQuery detailQuery;
        final List<MetadataProvider> secondaries;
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
    private final MetadataOperation op;

    MetadataScrapeChain(MetadataEnrichmentOrchestrator orch, MetadataOperation op) {
        this.orch = orch;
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
                    runRetry();
                    return;
                case SET_PRIMARY:
                    runSetPrimary();
                    return;
                case REAGGREGATE:
                    runReaggregate();
                    return;
                default:
                    runAuto();
            }
        } catch (Exception e) {
            Log.w(TAG, "资料任务执行异常: " + op.query.key, e);
            finishWithoutResult();
        }
    }

    // ---------------------------------------------------------------- 基础状态与单点提交

    private boolean aborted() {
        return op.isAborted();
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

    /** 单点提交：在操作锁内写草稿与详情缓存，锁外按变更情况投递，避免并发写回乱序。 */
    private MediaMetadata commitDraft(@Nullable MediaMetadata metadata, boolean deliver) {
        if (metadata == null) return null;
        MediaMetadata snapshot;
        boolean shouldDeliver;
        synchronized (op.stateLock) {
            if (op.isAborted()) return null;
            op.draft = metadata;
            snapshot = metadata;
            op.emitted = true;
            shouldDeliver = deliver && op.lastDelivered != metadata;
            if (deliver) op.lastDelivered = metadata;
            MetadataCache.putDetail(metadata, ttl());
        }
        if (shouldDeliver) orch.deliverResult(op, snapshot);
        return snapshot;
    }

    /** 并入异步增强或剧照结果：只在内容变化时写缓存并按需投递。 */
    private void mergeEnhanced(@Nullable MediaMetadata enhanced, String providerId, boolean enhancementOnly, boolean deliver) {
        if (enhanced == null || aborted()) return;
        MediaMetadata snapshot;
        boolean shouldDeliver;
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
            MetadataCache.putDetail(merged, ttl());
        }
        if (shouldDeliver) orch.deliverResult(op, snapshot);
    }

    private void emitCached(MediaMetadata metadata) {
        if (metadata == null) return;
        synchronized (op.stateLock) {
            if (op.isAborted() || op.emitted) return;
            op.emitted = true;
            op.cachedEmitted = true;
            op.cachedMetadata = metadata;
            op.draft = metadata;
            op.lastDelivered = metadata;
        }
        orch.deliverResult(op, metadata);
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
            op.mainDone = true;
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
        List<MetadataProvider> providers = orch.primaryOrder(op.query);
        if (providers.isEmpty()) {
            finishWithoutResult();
            return;
        }
        boolean forceRefresh = op.mode == MetadataEnrichmentOrchestrator.Mode.REFRESH;
        LockHit lockHit = MetadataCache.findLockHit(op.query, providers);
        if (lockHit != null) {
            int index = providers.indexOf(lockHit.provider);
            startAutoDetail(lockHit.provider, lockHit.candidate, providers, index, forceRefresh, true, MetadataSearchEngine.roundFromMapping(lockHit.candidate, op.query));
            return;
        }
        MetadataCandidate binding = MetadataCache.getItemMapBinding(op.query);
        if (binding != null) {
            MetadataProvider provider = orch.providerById(binding.provider);
            if (provider != null && provider.isAvailable()) {
                List<MetadataProvider> ordered = moveToFront(providers, provider);
                startAutoDetail(provider, binding, ordered, 0, forceRefresh, false, MetadataSearchEngine.roundFromMapping(binding, op.query));
                return;
            }
        }
        CacheHit hit = findCachedDetail(op.query, providers);
        if (hit != null) {
            emitCached(hit.metadata);
            if (hit.fresh && !forceRefresh) {
                completeFromCache();
                return;
            }
            int index = providers.indexOf(hit.provider);
            startAutoDetail(hit.provider, hit.mapping, providers, index, forceRefresh, false, MetadataSearchEngine.roundFromMapping(hit.mapping, op.query));
            return;
        }
        if (forceRefresh) prepareRefresh();
        searchProvider(providers, 0, false);
    }

    /** 刷新找不到当前主源时清掉该条目的搜索、映射与未命中缓存，便于重新匹配；详情与手动锁定不受影响。 */
    private void prepareRefresh() {
        List<String> ids = new ArrayList<>();
        for (MetadataProvider provider : orch.allProviders()) ids.add(provider.id());
        MetadataCache.clearQuery(op.query.key, ids);
    }

    private void startAutoDetail(MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, boolean forceNetwork, boolean locked, SearchRound round) {
        if (aborted()) return;
        int season = effectiveSeason(op.query, mapping);
        String detailKey = MetadataCache.detailKey(provider.id(), mapping.externalId, season);
        MetadataCache.CacheEntry entry = MetadataCache.get(detailKey);
        MediaMetadata cached = MetadataCache.parseDetail(entry);
        boolean freshCached = cached != null && entry.isFresh(System.currentTimeMillis());
        if (cached != null) emitCached(cached);
        if (freshCached && !forceNetwork) {
            completeFromCache();
            return;
        }
        if (!locked && !forceNetwork && MetadataCache.hasFreshMiss(provider.id(), op.query.key, round.direction, round.keyword)) {
            if (cached != null) completeFromCache();
            else searchProvider(providers, index + 1, false);
            return;
        }
        boolean hadCached = cached != null;
        VodQuery detailQuery = op.query.withSeason(season);
        AtomicBoolean detailReady = new AtomicBoolean();
        runDetail(provider, detailQuery, mapping.externalId, provider.hasAsyncEnhancement(), new DetailOutcome() {
            @Override
            public void onDetail(@Nullable MediaMetadata metadata, boolean failed) {
                if (metadata != null && !failed) detailReady.set(true);
                handleAutoDetail(metadata, failed, provider, mapping, providers, index, detailQuery, round, locked, hadCached);
            }

            @Override
            public void onEnhancement(MediaMetadata enhanced) {
                mergeEnhanced(enhanced, provider.id(), false, true);
            }

            @Override
            public void onEnhancementDone() {
                if (aborted() || !detailReady.get()) return;
                startSupplement(provider, detailQuery, providers, currentDraft(), true);
            }
        });
    }

    private void handleAutoDetail(@Nullable MediaMetadata metadata, boolean failed, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, VodQuery detailQuery, SearchRound round, boolean locked, boolean hadCached) {
        if (aborted()) return;
        if (metadata == null) {
            if (failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
            else markNoResult(provider.id(), "详情无结果");
            if (locked) {
                finishWithoutResult();
                return;
            }
            MetadataCache.putMiss(provider.id(), op.query.key, round.direction, round.keyword);
            if (hadCached) completeFromCache();
            else searchProvider(providers, index + 1, false);
            return;
        }
        MediaMetadata primary = MediaMetadataAggregator.tagFieldSources(metadata, provider.id());
        rememberImdb(detailQuery, primary);
        if (isBlank(mapping.imdbId) && !isBlank(primary.getImdbId())) mapping.imdbId = primary.getImdbId();
        if (isBlank(mapping.searchDirection)) {
            mapping.searchDirection = round.direction;
            mapping.searchKeyword = round.keyword;
        }
        mapping.season = detailQuery.season;
        MetadataCache.putResolvedMapping(provider.id(), op.query, mapping, ttl());
        markSuccess(provider.id(), "详情成功");
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            op.draft = primary;
            op.detailQuery = detailQuery;
            op.primary = provider;
            op.providers = providers;
            op.emitted = true;
            op.lastDelivered = primary;
            MetadataCache.putDetail(primary, ttl());
        }
        boolean supplementing = MediaMetadataAggregator.willSupplement(detailQuery, provider, primary, providers, orch.allProviders(), itemConfig());
        prepareSupplementing(supplementing);
        orch.deliverResult(op, primary);
        if (provider.hasAsyncEnhancement()) return;
        startSupplement(provider, detailQuery, providers, primary, true);
    }

    /** 按主源顺序串行：有新鲜映射直接拉详情，否则先搜索再拉详情，失败回退下一个来源。 */
    private void searchProvider(List<MetadataProvider> providers, int index, boolean freshProvider) {
        if (aborted()) return;
        if (index >= providers.size()) {
            finishWithoutResult();
            return;
        }
        MetadataProvider provider = providers.get(index);
        if (!freshProvider) {
            MetadataCandidate binding = MetadataCache.getItemMapBinding(op.query);
            if (binding != null && provider.id().equals(binding.provider)) {
                startAutoDetail(provider, binding, providers, index, false, false, MetadataSearchEngine.roundFromMapping(binding, op.query));
                return;
            }
            MetadataCandidate mapping = MetadataCache.getFreshMapping(op.query, provider.id());
            if (mapping != null) {
                startAutoDetail(provider, mapping, providers, index, false, false, MetadataSearchEngine.roundFromMapping(mapping, op.query));
                return;
            }
        }
        try {
            MetadataSearchEngine.search(new SearchRequest(op, op.aliasResolver, provider, op.query, op.priority, SearchMode.CHAIN, !freshProvider, true, new SearchCallback() {
                @Override
                public void onResult(SearchOutcome outcome) {
                    if (aborted()) return;
                    MetadataCandidate candidate = outcome == null ? null : outcome.picked;
                    if (candidate == null) {
                        if (outcome != null && outcome.failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "搜索请求失败");
                        else markNoResult(provider.id(), "无匹配候选");
                        searchProvider(providers, index + 1, freshProvider);
                        return;
                    }
                    SearchRound round = outcome.round == null ? MetadataSearchEngine.mainSearchRound(op.query) : outcome.round;
                    candidate.searchDirection = round.direction;
                    candidate.searchKeyword = round.keyword;
                    MetadataCache.putMapping(provider.id(), op.query.key, candidate, ttl());
                    startAutoDetail(provider, candidate, providers, index, freshProvider, false, round);
                }
            }));
        } catch (Exception e) {
            Log.w(TAG, "调用来源搜索异常: " + provider.id() + " " + op.query.key, e);
            markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "搜索调用异常");
            searchProvider(providers, index + 1, freshProvider);
        }
    }

    // ---------------------------------------------------------------- 聚合 → 翻译 → 提交

    /** 主来源详情就绪后的共享补位入口：按策略决定是否启动候补聚合，否则直接收尾。 */
    private void startSupplement(MetadataProvider primaryProvider, VodQuery detailQuery, List<MetadataProvider> providers, @Nullable MediaMetadata primary, boolean deliverPrimary) {
        if (aborted()) return;
        if (primary == null) {
            finishWithoutResult();
            return;
        }
        boolean override = MediaMetadataAggregator.isOverride(itemConfig());
        boolean needed = override || MetadataEnrichmentPolicy.needsSupplement(detailQuery, primary);
        List<MetadataProvider> secondaries = needed
                ? MetadataEnrichmentPolicy.secondaryOrder(primaryProvider, providers, orch.allProviders(), MetadataEnrichmentPolicy.supplementPriorities(detailQuery, primary), itemConfig())
                : new ArrayList<>();
        boolean supplementing = needed && !secondaries.isEmpty();
        prepareSupplementing(supplementing);
        if (deliverPrimary) commitDraft(primary, true);
        if (!supplementing) {
            finishAggregation(detailQuery);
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
        synchronized (op.stateLock) {
            op.attemptedProviders.add(provider.id());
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
                    VodQuery detailQuery = op.query.withSeason(candidate.season > 0 ? candidate.season : op.query.season);
                    MediaMetadata cachedDetail = freshCachedDetail(provider, detailQuery, candidate);
                    if (cachedDetail != null) {
                        markSuccess(provider.id(), "聚合详情缓存命中");
                        mergeAggregate(provider, detailQuery, cachedDetail, override);
                        runAggregate(ctx, index + 1);
                        return;
                    }
                    fetchAggregateDetail(ctx, provider, detailQuery, candidate, index, override);
                } catch (Exception e) {
                    Log.w(TAG, "处理候补搜索结果异常: " + provider.id(), e);
                    markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "聚合处理异常");
                    runAggregate(ctx, index + 1);
                }
            }));
        } catch (Exception e) {
            Log.w(TAG, "候补来源搜索异常: " + provider.id(), e);
            markFailure(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "聚合搜索异常");
            runAggregate(ctx, index + 1);
        }
    }

    private void fetchAggregateDetail(AggregateContext ctx, MetadataProvider provider, VodQuery detailQuery, MetadataCandidate candidate, int index, boolean override) {
        boolean await = provider.hasAsyncEnhancement();
        AtomicReference<MediaMetadata> acc = new AtomicReference<>();
        AtomicBoolean advanced = new AtomicBoolean();
        Runnable runNext = () -> {
            if (advanced.compareAndSet(false, true)) runAggregate(ctx, index + 1);
        };
        runDetail(provider, detailQuery, candidate.externalId, await, new DetailOutcome() {
            @Override
            public void onDetail(@Nullable MediaMetadata metadata, boolean failed) {
                if (aborted() || ctx.finished.get()) return;
                if (metadata == null) {
                    if (failed) markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "聚合详情失败");
                    else markNoResult(provider.id(), "聚合详情无结果");
                    runNext.run();
                    return;
                }
                acc.set(metadata);
                if (!await) {
                    markSuccess(provider.id(), "聚合详情成功");
                    mergeAggregate(provider, detailQuery, metadata, override);
                    runNext.run();
                }
            }

            @Override
            public void onEnhancement(MediaMetadata enhanced) {
                if (aborted() || ctx.finished.get() || enhanced == null) return;
                MediaMetadata base = acc.get();
                acc.set(base == null ? enhanced : MediaMetadataAggregator.applyEnhancement(base, enhanced));
            }

            @Override
            public void onEnhancementDone() {
                if (aborted() || ctx.finished.get()) return;
                MediaMetadata detail = acc.get();
                if (detail == null) {
                    runNext.run();
                    return;
                }
                markSuccess(provider.id(), "聚合详情成功");
                mergeAggregate(provider, detailQuery, detail, override);
                runNext.run();
            }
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
        finishAggregation(ctx.detailQuery);
    }

    private void finishAggregation(VodQuery detailQuery) {
        if (aborted()) return;
        MediaMetadata current = currentDraft();
        if (current == null) {
            finishWithoutResult();
            return;
        }
        boolean keyGap = MetadataEnrichmentPolicy.needsKeySupplement(op.query, current);
        boolean notifySupplementFinished = false;
        Set<String> attempted;
        synchronized (op.stateLock) {
            op.keyGap = keyGap;
            attempted = new LinkedHashSet<>(op.attemptedProviders);
            if (op.supplementing && !op.supplementFinishedNotified) {
                op.supplementFinishedNotified = true;
                notifySupplementFinished = true;
            }
        }
        if (notifySupplementFinished) orch.deliverSupplementFinished(op);
        if ("tv".equals(detailQuery.mediaType)) {
            for (String id : attempted) MetadataCache.putStillsMiss(id, op.query.key);
        }
        if (!MetadataTranslator.willTranslate(current)) {
            publishMain(current, true);
            return;
        }
        MetadataTranslator.translate(current, op.priority, translated -> {
            if (aborted() || translated == null) return;
            MediaMetadata latest = currentDraft();
            MediaMetadata finalMeta = latest == null ? translated : MediaMetadataAggregator.applyEnhancement(translated, latest);
            publishMain(finalMeta, true);
        });
    }

    private void publishMain(@Nullable MediaMetadata metadata, boolean deliver) {
        if (aborted()) return;
        MediaMetadata published = commitDraft(metadata, deliver);
        if (published == null) return;
        completeMain();
        startStills(published);
    }

    // ---------------------------------------------------------------- 剧照回退

    private void startStills(MediaMetadata current) {
        VodQuery detailQuery;
        MetadataProvider primary;
        List<MetadataProvider> providers;
        Set<String> attempted;
        StillsContext ctx = null;
        synchronized (op.stateLock) {
            if (op.isAborted() || op.stillsStarted) return;
            detailQuery = op.detailQuery;
            primary = op.primary;
            providers = op.providers;
            attempted = new LinkedHashSet<>(op.attemptedProviders);
        }
        if (detailQuery == null || !MetadataEnrichmentPolicy.needsEpisodeStills(detailQuery, current)) {
            finishOperation();
            return;
        }
        List<MetadataProvider> ordered = providers == null ? orch.primaryOrder(op.query) : providers;
        List<MetadataProvider> sources = MetadataEnrichmentPolicy.stillsOrder(primary, ordered, orch.allProviders(), itemConfig());
        List<MetadataProvider> filtered = new ArrayList<>();
        for (MetadataProvider provider : sources) {
            if (!attempted.contains(provider.id())) filtered.add(provider);
        }
        if (filtered.isEmpty()) {
            finishOperation();
            return;
        }
        synchronized (op.stateLock) {
            if (op.isAborted() || op.stillsStarted) return;
            op.stillsStarted = true;
        }
        ctx = new StillsContext(detailQuery, filtered);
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
        MetadataCandidate mapping = cachedMapping(provider, ctx.detailQuery);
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
            Log.w(TAG, "剧照回退搜索异常: " + provider.id() + " " + op.query.key, e);
            MetadataCache.putStillsMiss(provider.id(), op.query.key);
            runStillsStep(ctx, index + 1);
        }
    }

    @Nullable
    private MetadataCandidate cachedMapping(MetadataProvider provider, VodQuery query) {
        MetadataCandidate mapping = MetadataCache.getFreshMapping(query, provider.id());
        if (mapping != null) return mapping;
        long now = System.currentTimeMillis();
        MetadataCache.CacheEntry searchEntry = MetadataCache.get(MetadataCache.searchKey(provider.id(), query.key, MetadataCache.SEARCH_DIRECTION_MAIN, query.searchKeyword()));
        MetadataCandidate candidate = MetadataCache.parseCandidate(searchEntry);
        return candidate != null && searchEntry.isFresh(now) && MetadataCandidateEvaluator.isCandidateAdmissible(query, candidate) ? candidate : null;
    }

    private void fetchStillsDetail(StillsContext ctx, MetadataProvider provider, MetadataCandidate mapping, int index) {
        if (aborted() || ctx.finished.get()) return;
        boolean await = provider.hasAsyncEnhancement();
        VodQuery detailQuery = ctx.detailQuery.withSeason(mapping.season > 0 ? mapping.season : ctx.detailQuery.season);
        AtomicReference<MediaMetadata> acc = new AtomicReference<>();
        AtomicBoolean advanced = new AtomicBoolean();
        Runnable runNext = () -> {
            if (advanced.compareAndSet(false, true)) runStillsStep(ctx, index + 1);
        };
        runDetail(provider, detailQuery, mapping.externalId, await, new DetailOutcome() {
            @Override
            public void onDetail(@Nullable MediaMetadata metadata, boolean failed) {
                if (aborted() || ctx.finished.get()) return;
                if (metadata == null) {
                    MetadataCache.putStillsMiss(provider.id(), op.query.key);
                    markFailure(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "剧照回退详情失败", false);
                    runNext.run();
                    return;
                }
                acc.set(metadata);
                if (!await) {
                    finishStillsDetail(ctx, provider, detailQuery, metadata, index);
                    advanced.set(true);
                }
            }

            @Override
            public void onEnhancement(MediaMetadata enhanced) {
                if (aborted() || ctx.finished.get() || enhanced == null) return;
                MediaMetadata base = acc.get();
                acc.set(base == null ? enhanced : MediaMetadataAggregator.applyEnhancement(base, enhanced));
            }

            @Override
            public void onEnhancementDone() {
                if (aborted() || ctx.finished.get()) return;
                MediaMetadata detail = acc.get();
                if (detail == null) {
                    runNext.run();
                    return;
                }
                if (advanced.compareAndSet(false, true)) finishStillsDetail(ctx, provider, detailQuery, detail, index);
            }
        });
    }

    private void finishStillsDetail(StillsContext ctx, MetadataProvider provider, VodQuery detailQuery, MediaMetadata detail, int index) {
        if (aborted() || ctx.finished.get()) return;
        rememberImdb(detailQuery, detail);
        boolean merged;
        MediaMetadata snapshot;
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            MediaMetadata before = op.draft;
            MediaMetadata next = before == null ? detail : MediaMetadataAggregator.merge(before, detail, provider, false);
            merged = before == null || next != before;
            op.draft = merged ? next : before;
            snapshot = op.draft;
        }
        if (!merged) {
            MetadataCache.putStillsMiss(provider.id(), op.query.key);
            markNoResult(provider.id(), "剧照回退无新增");
            runStillsStep(ctx, index + 1);
            return;
        }
        markSuccess(provider.id(), "剧照回退成功");
        commitDraft(snapshot, true);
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
        MetadataProvider provider = orch.providerById(providerId);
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
        MetadataEnrichmentOrchestrator.CurrentState current = orch.resolveCurrent(op.query);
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

    private void searchRetry(MetadataProvider provider, VodQuery query, SearchCallback callback) {
        AtomicBoolean handled = new AtomicBoolean(false);
        try {
            MetadataSearchEngine.search(new SearchRequest(op, op.aliasResolver, provider, query, op.priority, SearchMode.CHAIN, false, true, outcome -> {
                if (!handled.compareAndSet(false, true) || aborted()) return;
                if (outcome == null) {
                    SearchOutcome failed = MetadataSearchEngine.emptySearchOutcome(query);
                    failed.failed = true;
                    callback.onResult(failed);
                    return;
                }
                callback.onResult(outcome);
            }));
        } catch (Exception e) {
            Log.w(TAG, "来源重试搜索异常: " + provider.id() + " " + query.key, e);
            if (!handled.compareAndSet(false, true) || aborted()) return;
            SearchOutcome failed = MetadataSearchEngine.emptySearchOutcome(query);
            failed.failed = true;
            callback.onResult(failed);
        }
    }

    private void retryAll(MetadataProvider provider, MetadataEnrichmentOrchestrator.CurrentState current, boolean primaryRole) {
        VodQuery query = op.query;
        MetadataCandidate oldMapping = orch.resolveProviderMapping(query, provider, current);
        MetadataCache.clearProviderQuery(provider.id(), query.key);
        deleteProviderDetailCaches(query, provider, oldMapping, oldMapping == null ? null : oldMapping.externalId);
        searchRetry(provider, query, outcome -> {
            if (aborted()) return;
            if (outcome.failed) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "搜索请求失败");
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

    private void retrySearch(MetadataProvider provider, MetadataEnrichmentOrchestrator.CurrentState current, boolean primaryRole) {
        VodQuery query = op.query;
        MetadataCandidate oldMapping = orch.resolveProviderMapping(query, provider, current);
        MetadataCache.clearProviderSearch(provider.id(), query.key);
        searchRetry(provider, query, outcome -> {
            if (aborted()) return;
            if (outcome.failed) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "搜索请求失败");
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
        MetadataCandidate mapping = orch.resolveProviderMapping(query, provider, null);
        if (mapping == null || isBlank(mapping.externalId)) {
            failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "缺少映射，请先重试搜索");
            return;
        }
        deleteProviderDetailCaches(query, provider, mapping, mapping.externalId);
        retryFetchDetail(provider, query, mapping, detail -> {
            if (aborted()) return;
            if (detail == null) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "详情请求失败");
                return;
            }
            handleRetryDetailSuccess(provider, query, mapping, detail, primaryRole, true);
        });
    }

    private void retryEnhancement(MetadataProvider provider, MetadataEnrichmentOrchestrator.CurrentState current) {
        VodQuery query = op.query;
        MetadataCandidate mapping = orch.resolveProviderMapping(query, provider, current);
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
        VodQuery detailQuery = query.withSeason(season);
        deleteProviderDetailCaches(query, provider, mapping, mapping.externalId);
        setDraft(baseline);
        fetchDetailWithEnhancement(provider, detailQuery, mapping.externalId, true, baseline, (merged, success) -> {
            if (aborted()) return;
            if (!success || merged == null) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.DETAIL_FAILED, "增强请求失败");
                return;
            }
            rememberImdb(detailQuery, merged);
            markSuccess(provider.id(), provider.id() + " 异步增强成功");
            finalizeScrapeResult(merged);
        });
    }

    private void retryFetchDetail(MetadataProvider provider, VodQuery query, MetadataCandidate mapping, RetryDetailCallback callback) {
        int season = effectiveSeason(query, mapping);
        VodQuery detailQuery = query.withSeason(season);
        fetchDetailWithEnhancement(provider, detailQuery, mapping.externalId, false, null, (detail, success) -> {
            if (aborted()) return;
            callback.onResult(success ? detail : null);
        });
    }

    /** 等待基础详情与异步增强全部收尾，统一供重试、主源设定与增强重试复用。 */
    private void fetchDetailWithEnhancement(MetadataProvider provider, VodQuery detailQuery, String externalId, boolean enhancementOnly, @Nullable MediaMetadata baseline, EnhancedDetailCallback callback) {
        boolean await = provider.hasAsyncEnhancement();
        AtomicReference<MediaMetadata> acc = new AtomicReference<>(enhancementOnly ? baseline : null);
        AtomicBoolean settled = new AtomicBoolean();
        runDetail(provider, detailQuery, externalId, await, new DetailOutcome() {
            @Override
            public void onDetail(@Nullable MediaMetadata metadata, boolean failed) {
                if (aborted() || settled.get()) return;
                if (metadata == null) {
                    if (settled.compareAndSet(false, true)) callback.onResult(null, false);
                    return;
                }
                if (!enhancementOnly) acc.set(metadata);
                if (!await) {
                    if (settled.compareAndSet(false, true)) callback.onResult(acc.get(), acc.get() != null);
                }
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
                MediaMetadata value = acc.get();
                callback.onResult(value, value != null);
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
        MediaMetadata tagged = freshlyFetched
                ? MediaMetadataAggregator.tagFieldSources(detail, provider.id())
                : MediaMetadataAggregator.ensureFieldSources(detail, provider.id());
        if (isBlank(mapping.imdbId) && !isBlank(tagged.getImdbId())) mapping.imdbId = tagged.getImdbId();
        VodQuery detailQuery = query.withSeason(season);
        rememberImdb(detailQuery, tagged);
        long ttl = ttl();
        if (primaryRole) {
            MetadataCandidate lock = MetadataCache.getLockCandidate(query);
            if (lock != null && provider.id().equals(lock.provider)) MetadataCache.putManualBinding(query, mapping, ttl);
            else MetadataCache.putResolvedMapping(provider.id(), query, mapping, ttl);
            markSuccess(provider.id(), provider.id() + " 主来源重试成功");
            List<MetadataProvider> providers = orch.primaryOrder(op.query);
            synchronized (op.stateLock) {
                if (op.isAborted()) return;
                op.draft = tagged;
                op.detailQuery = detailQuery;
                op.primary = provider;
                op.providers = providers;
                op.emitted = true;
                op.lastDelivered = tagged;
                MetadataCache.putDetail(tagged, ttl);
            }
            orch.deliverResult(op, tagged);
            startSupplement(provider, detailQuery, providers, tagged, true);
            return;
        }
        MetadataCache.putMapping(provider.id(), query.key, mapping, ttl);
        MediaMetadata baseline = currentDraft();
        if (baseline == null) baseline = orch.resolveCurrent(query).metadata;
        boolean override = MediaMetadataAggregator.isOverride(itemConfig());
        MediaMetadata merged = baseline == null ? tagged : MediaMetadataAggregator.merge(baseline, tagged, provider, override);
        markSuccess(provider.id(), provider.id() + " 候补来源重试成功");
        finalizeScrapeResult(merged);
    }

    private void finalizeScrapeResult(@Nullable MediaMetadata result) {
        if (aborted() || result == null) {
            finishOperation();
            return;
        }
        if (setDraft(result) == null) return;
        if (!MetadataTranslator.willTranslate(result)) {
            publishScrapeResult(result);
            return;
        }
        MetadataTranslator.translate(result, op.priority, translated -> {
            if (aborted() || translated == null) return;
            MediaMetadata latest = currentDraft();
            MediaMetadata merged = latest == null ? translated : MediaMetadataAggregator.applyEnhancement(translated, latest);
            publishScrapeResult(merged);
        });
    }

    private void publishScrapeResult(@Nullable MediaMetadata metadata) {
        if (aborted()) return;
        commitDraft(metadata, true);
        finishOperation();
    }

    private void runSetPrimary() {
        MetadataProvider provider = orch.providerById(op.retryProviderId);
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
        searchRetry(provider, query, outcome -> {
            if (aborted()) return;
            if (outcome.failed) {
                failScrape(provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "自动匹配搜索失败");
                return;
            }
            MetadataCandidate candidate = outcome.picked;
            if (candidate == null) {
                orch.diagnostics().recordNoResult(query.key, provider.id(), "无匹配候选");
                failScrape(provider.id(), MetadataSourceDiagnostics.State.NO_RESULT, "无匹配候选", false);
                return;
            }
            candidate.manual = true;
            SearchRound round = outcome.round == null ? MetadataSearchEngine.mainSearchRound(query) : outcome.round;
            candidate.searchDirection = round.direction;
            candidate.searchKeyword = round.keyword;
            candidate.season = query.season > 0 ? query.season : candidate.season;
            int season = effectiveSeason(query, candidate);
            VodQuery detailQuery = query.withSeason(season);
            MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(provider.id(), candidate.externalId, season));
            MediaMetadata cached = entry != null && entry.isFresh(System.currentTimeMillis()) ? MetadataCache.parseDetail(entry) : null;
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
        MediaMetadata primary = freshlyFetched
                ? MediaMetadataAggregator.tagFieldSources(detail, provider.id())
                : MediaMetadataAggregator.ensureFieldSources(detail, provider.id());
        VodQuery query = op.query;
        if (isBlank(candidate.imdbId) && !isBlank(primary.getImdbId())) candidate.imdbId = primary.getImdbId();
        candidate.season = effectiveSeason(query, candidate);
        MetadataCache.putManualBinding(query, candidate, ttl());
        rememberImdb(detailQuery, primary);
        markSuccess(provider.id(), provider.id() + " 设为主来源成功");
        List<MetadataProvider> providers = orch.primaryOrder(op.query);
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            op.draft = primary;
            op.detailQuery = detailQuery;
            op.primary = provider;
            op.providers = providers;
            op.emitted = true;
            op.lastDelivered = primary;
            MetadataCache.putDetail(primary, ttl());
        }
        orch.deliverResult(op, primary);
        startSupplement(provider, detailQuery, providers, primary, true);
    }

    private void runReaggregate() {
        MetadataEnrichmentOrchestrator.CurrentState current = orch.resolveCurrent(op.query);
        MediaMetadata baseline = current.metadata;
        if (baseline == null) {
            finishWithoutResult();
            return;
        }
        MetadataProvider primaryProvider = orch.providerById(baseline.getProvider());
        if (primaryProvider == null) primaryProvider = current.provider;
        if (primaryProvider == null) {
            finishWithoutResult();
            return;
        }
        VodQuery query = op.query;
        VodQuery detailQuery = baseline.getSeason() > 0 ? query.withSeason(baseline.getSeason())
                : (current.mapping != null ? query.withSeason(effectiveSeason(query, current.mapping)) : query);
        MediaMetadata ensured = MediaMetadataAggregator.ensureFieldSources(baseline, primaryProvider.id());
        List<MetadataProvider> providers = orch.primaryOrder(op.query);
        synchronized (op.stateLock) {
            if (op.isAborted()) return;
            op.draft = ensured;
            op.detailQuery = detailQuery;
            op.primary = primaryProvider;
            op.providers = providers;
        }
        startSupplement(primaryProvider, detailQuery, providers, ensured, false);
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
                        Log.w(TAG, "详情结果处理异常: " + provider.id(), e);
                    }
                }

                @Override
                public void onEnhanced(MediaMetadata enhanced) {
                    if (aborted() || enhanced == null) return;
                    try {
                        outcome.onEnhancement(enhanced);
                    } catch (Exception e) {
                        Log.w(TAG, "增强结果处理异常: " + provider.id(), e);
                    }
                }

                @Override
                public void onEnhancementFinished() {
                    if (aborted()) return;
                    try {
                        outcome.onEnhancementDone();
                    } catch (Exception e) {
                        Log.w(TAG, "增强结束处理异常: " + provider.id(), e);
                    }
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "调用详情会话异常: " + provider.id(), e);
            if (!aborted()) outcome.onDetail(null, true);
        }
    }

    private void deleteProviderDetailCaches(VodQuery query, MetadataProvider provider, @Nullable MetadataCandidate mapping, @Nullable String externalIdOverride) {
        String externalId = mapping != null && !isBlank(mapping.externalId) ? mapping.externalId : externalIdOverride;
        if (isBlank(externalId)) return;
        Set<Integer> seasons = new LinkedHashSet<>();
        int effective = effectiveSeason(query, mapping);
        seasons.add(Math.max(0, effective));
        if (mapping != null && mapping.season > 0) seasons.add(mapping.season);
        if (query != null && query.season > 0) seasons.add(query.season);
        for (int season : seasons) MetadataCache.delete(MetadataCache.detailKey(provider.id(), externalId, season));
    }

    private static int effectiveSeason(VodQuery query, @Nullable MetadataCandidate mapping) {
        if (mapping != null && mapping.season > 0) return mapping.season;
        return query == null ? 0 : query.season;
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

    // ---------------------------------------------------------------- 缓存查找

    @Nullable
    private CacheHit findCachedDetail(VodQuery query, List<MetadataProvider> providers) {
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
    private MediaMetadata freshCachedDetail(MetadataProvider provider, VodQuery detailQuery, MetadataCandidate candidate) {
        MetadataCache.CacheEntry entry = MetadataCache.get(MetadataCache.detailKey(provider.id(), candidate.externalId, detailQuery.season));
        if (entry == null || !entry.isFresh(System.currentTimeMillis())) return null;
        return MetadataCache.parseDetail(entry);
    }
}
