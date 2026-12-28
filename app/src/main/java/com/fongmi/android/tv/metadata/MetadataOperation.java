package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 单次补全/刮削操作的共享状态：阶段链、面板回调与取消都通过这一对象协调。
 * stateLock 保护草稿、监听器与阶段标志；orchestrator 只持自身注册表锁，禁止在持注册表锁时再长时间占用 stateLock。
 */
final class MetadataOperation {

    /** 阶段管线当前所处阶段，仅用于可读性与调试定位。 */
    enum Phase {
        INIT,
        BINDING,
        SEARCH,
        DETAIL,
        ENHANCE,
        AGGREGATE,
        TRANSLATE,
        STILLS,
        COMMIT,
        DONE
    }

    /** 单个 UI/调用方监听器；取消只压制回调，不影响同任务其它监听器。 */
    static final class Listener {

        final MediaMetadataService.Callback callback;
        final Object tag;
        volatile boolean cancelled;

        Listener(MediaMetadataService.Callback callback, @Nullable Object tag) {
            this.callback = callback;
            this.tag = tag;
        }

        boolean isActive() {
            return !cancelled;
        }
    }

    final long id;
    final VodQuery query;
    final MetadataEnrichmentOrchestrator.Mode mode;
    final RequestScheduler.Priority priority;
    final String retryProviderId;
    final ScrapeStep retryStep;
    final AliasResolver aliasResolver;
    final Object stateLock = new Object();
    final List<Listener> listeners = new ArrayList<>();
    final Set<String> failedProviders = new LinkedHashSet<>();
    volatile boolean cancelled;
    volatile boolean completed;
    volatile Phase phase = Phase.INIT;
    // 以下字段由 stateLock 保护
    ScrapeConfig itemConfig;
    MediaMetadata draft;
    MediaMetadata lastDelivered;
    boolean emitted;
    boolean completeNotified;
    boolean supplementing;
    boolean supplementNotified;
    boolean supplementFinishedNotified;
    boolean stillsStarted;
    boolean keyGap;
    VodQuery detailQuery;
    MetadataProvider primary;
    List<MetadataProvider> providers;
    final Set<String> attemptedProviders = new LinkedHashSet<>();

    MetadataOperation(long id, VodQuery query, MetadataEnrichmentOrchestrator.Mode mode, RequestScheduler.Priority priority, @Nullable String retryProviderId, @Nullable ScrapeStep retryStep) {
        this.id = id;
        this.query = query;
        this.mode = mode;
        this.priority = priority;
        this.retryProviderId = retryProviderId;
        this.retryStep = retryStep;
        this.aliasResolver = new AliasResolver(query.searchKeyword(), query.year, query.mediaType);
    }

    boolean isAborted() {
        return cancelled || completed;
    }

    List<Listener> listenersSnapshot() {
        synchronized (stateLock) {
            return new ArrayList<>(listeners);
        }
    }

    /** 取消匹配 tag 的监听器；返回是否已没有任何未取消监听器。 */
    boolean cancelListener(@Nullable Object tag) {
        synchronized (stateLock) {
            boolean anyActive = false;
            for (Listener listener : listeners) {
                if (tag == null || listener.tag == tag || listener.callback == tag) listener.cancelled = true;
                if (!listener.cancelled) anyActive = true;
            }
            return !anyActive && !listeners.isEmpty();
        }
    }

    void cancelAll() {
        synchronized (stateLock) {
            for (Listener listener : listeners) listener.cancelled = true;
        }
        cancelled = true;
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
