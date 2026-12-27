package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 单次加载/面板请求内共享的别名解析 single-flight：成功、空结果或失败结果都只解析一次。 */
final class AliasResolver {

    private static final String TAG = "MetadataEnrichmentOrchestrator";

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

/** 单个 UI/调用方监听器；取消只压制回调，不影响同任务其它监听器。 */
final class Listener {

    final MediaMetadataService.Callback callback;
    final Object tag;
    volatile boolean cancelled;

    Listener(MediaMetadataService.Callback callback, Object tag) {
        this.callback = callback;
        this.tag = tag;
    }
}

/** 单个 queryKey 在跑任务的共享状态：监听器、取消标记、异步计数与看门狗句柄。 */
final class LoadOperation {

    final VodQuery query;
    final MetadataEnrichmentOrchestrator.Mode mode;
    final RequestScheduler.Priority priority;
    final String retryProviderId;
    /** 来源绑定入口传入的原始条目，供旧 retryFrom 回落重新加载复用。 */
    com.fongmi.android.tv.bean.Vod vod;
    ScrapeStep retryStep;
    boolean legacyRetryFrom;
    volatile ScrapeConfig itemConfig;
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

    LoadOperation(VodQuery query, MetadataEnrichmentOrchestrator.Mode mode, RequestScheduler.Priority priority, @Nullable String retryProviderId) {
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

    boolean isAborted() {
        return cancelled || completed;
    }
}

/** 命中的详情缓存条目：来源、映射、详情与是否仍在 TTL 内。 */
final class CacheHit {

    MetadataProvider provider;
    MetadataCandidate mapping;
    MediaMetadata metadata;
    boolean fresh;
}

/** 命中的手动锁定条目：解析出的来源与候选映射。 */
final class LockHit {

    MetadataProvider provider;
    MetadataCandidate candidate;
}

/** 单次来源详情请求上下文：替代 fetchDetail 长参数列表，标志位与回退索引语义保持不变。 */
final class DetailRequest {

    final LoadOperation operation;
    final MetadataProvider provider;
    final MetadataCandidate mapping;
    final List<MetadataProvider> providers;
    final int index;
    final RequestScheduler.Priority priority;
    final boolean forceNetwork;
    final boolean hadCached;
    final boolean locked;
    @Nullable final MetadataProvider freshProvider;
    @Nullable final SearchRound round;

    DetailRequest(LoadOperation operation, MetadataProvider provider, MetadataCandidate mapping, List<MetadataProvider> providers, int index, RequestScheduler.Priority priority, boolean forceNetwork, boolean hadCached, boolean locked, @Nullable MetadataProvider freshProvider, @Nullable SearchRound round) {
        this.operation = operation;
        this.provider = provider;
        this.mapping = mapping;
        this.providers = providers;
        this.index = index;
        this.priority = priority;
        this.forceNetwork = forceNetwork;
        this.hadCached = hadCached;
        this.locked = locked;
        this.freshProvider = freshProvider;
        this.round = round;
    }
}
