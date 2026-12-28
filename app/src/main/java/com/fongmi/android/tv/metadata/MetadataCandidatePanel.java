package com.fongmi.android.tv.metadata;

import android.util.Log;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.github.catvod.utils.Task;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 候选面板会话：并发向各可用来源搜索并增量回调累计结果。
 * 使用独立调度命名空间与取消入口，避免被条目自动任务的搜索取消误伤；同一 queryKey 的新会话会取消旧会话。
 */
final class MetadataCandidatePanel {

    private static final String TAG = "MetadataCandidatePanel";
    private static final int CANDIDATE_LIMIT = 30;
    /** 面板累积缓冲上限：按分数取前 30 条展示，避免先到低分候选挤掉后到的更高分候选。 */
    private static final int CANDIDATE_BUFFER = 200;

    private final MetadataEnrichmentOrchestrator orch;
    private final VodQuery query;
    private final String diagnosticKey;
    private final VodQuery scopedQuery;
    private final List<MetadataProvider> providers;
    private final MediaMetadataService.CandidatesCallback callback;
    private final Object tag;
    private final Object stateLock = new Object();
    private final List<MediaCandidate> accepted = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private final List<String> failedSources = new ArrayList<>();
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger version = new AtomicInteger();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean completed = new AtomicBoolean();
    private final AliasResolver aliasResolver;

    MetadataCandidatePanel(MetadataEnrichmentOrchestrator orch, VodQuery query, List<MetadataProvider> providers, MediaMetadataService.CandidatesCallback callback, long sessionId, @Nullable Object tag) {
        this.orch = orch;
        this.query = query;
        this.diagnosticKey = query.key + "|panel";
        this.scopedQuery = query.forSearchScope("panel" + sessionId + ":");
        this.providers = providers;
        this.callback = callback;
        this.tag = tag;
        this.aliasResolver = new AliasResolver(query.searchKeyword(), query.year, query.mediaType);
    }

    String queryKey() {
        return query.key;
    }

    boolean matchesTag(@Nullable Object value) {
        return value != null && (value == tag || value.equals(tag));
    }

    void start() {
        Task.execute(() -> {
            if (cancelled.get()) return;
            pending.set(providers.size());
            for (MetadataProvider provider : providers) {
                if (cancelled.get()) return;
                request(provider);
            }
        });
    }

    private void request(MetadataProvider provider) {
        try {
            MetadataSearchEngine.search(new SearchRequest(null, aliasResolver, provider, scopedQuery, RequestScheduler.Priority.MANUAL, SearchMode.PANEL, false, false, outcome -> {
                if (cancelled.get() || outcome == null) {
                    if (cancelled.get()) return;
                    onProviderFailed(provider);
                    return;
                }
                synchronized (stateLock) {
                    if (outcome.failed) recordFailedSourceLocked(provider);
                    appendCandidatesLocked(provider, outcome.candidates);
                }
                if (outcome.failed) {
                    orch.diagnostics().recordFailure(diagnosticKey, provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "面板搜索失败");
                } else if (outcome.candidates == null || outcome.candidates.isEmpty()) {
                    orch.diagnostics().recordNoResult(diagnosticKey, provider.id(), "无匹配候选");
                } else {
                    orch.diagnostics().recordSuccess(diagnosticKey, provider.id(), "候选面板命中");
                }
                onProviderCandidates();
            }));
        } catch (Throwable e) {
            Log.w(TAG, "面板候选搜索异常: " + provider.id() + " " + query.key, e);
            if (cancelled.get()) return;
            orch.diagnostics().recordFailure(diagnosticKey, provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "面板搜索异常");
            onProviderFailed(provider);
        }
    }

    private void onProviderFailed(MetadataProvider provider) {
        if (cancelled.get()) return;
        synchronized (stateLock) {
            recordFailedSourceLocked(provider);
        }
        orch.diagnostics().recordFailure(diagnosticKey, provider.id(), MetadataSourceDiagnostics.State.SEARCH_FAILED, "面板搜索失败");
        onProviderCandidates();
    }

    /** 增量结果只追加首次出现的候选：已显示的 item 不再重排或被后返回来源替换。 */
    private void appendCandidatesLocked(MetadataProvider provider, @Nullable List<MetadataCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return;
        String sourceName = provider.sourceName();
        for (MetadataCandidate candidate : candidates) {
            if (accepted.size() >= CANDIDATE_BUFFER) break;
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

    /** 按分数降序取前 N 条（同分保持到达顺序），让高分候选不再被慢源挤掉。 */
    private List<MediaCandidate> topCandidatesLocked() {
        List<MediaCandidate> sorted = new ArrayList<>(accepted);
        sorted.sort((first, second) -> Double.compare(second.getScore(), first.getScore()));
        if (sorted.size() <= CANDIDATE_LIMIT) return sorted;
        return new ArrayList<>(sorted.subList(0, CANDIDATE_LIMIT));
    }

    private void recordFailedSourceLocked(MetadataProvider provider) {
        if (provider == null) return;
        String name = provider.sourceName();
        if (name == null || name.trim().isEmpty()) name = provider.id();
        if (!failedSources.contains(name)) failedSources.add(name);
    }

    private void onProviderCandidates() {
        List<MediaCandidate> merged;
        List<String> failed;
        int stamp;
        synchronized (stateLock) {
            merged = topCandidatesLocked();
            failed = new ArrayList<>(failedSources);
            stamp = version.incrementAndGet();
        }
        if (!cancelled.get()) {
            App.post(() -> {
                if (cancelled.get() || version.get() != stamp) return;
                try {
                    callback.onResult(merged);
                    callback.onFailedSources(failed);
                } catch (Throwable e) {
                    Log.w(TAG, "候选面板回调异常", e);
                }
            });
        }
        if (pending.decrementAndGet() == 0) finish();
    }

    private void finish() {
        if (!completed.compareAndSet(false, true)) return;
        orch.removePanel(this);
        if (cancelled.get()) return;
        App.post(() -> {
            try {
                callback.onComplete();
            } catch (Exception e) {
                Log.w(TAG, "候选面板完成回调异常", e);
            }
        });
    }

    /** 取消会话：停止在途搜索并结束回调，避免调用方一直等待完成。 */
    void cancel() {
        if (!cancelled.compareAndSet(false, true)) return;
        RequestScheduler scheduler = RequestScheduler.get();
        String prefixKey = MetadataCache.searchPrefix(scopedQuery.searchKey);
        String entitiesPrefix = MetadataCache.searchEntitiesPrefix(scopedQuery.searchKey);
        for (MetadataProvider provider : providers) scheduler.cancelPrefix(provider.id(), prefixKey);
        scheduler.cancelPrefix(WikidataProvider.ID, entitiesPrefix);
        orch.removePanel(this);
        boolean notifyComplete = completed.compareAndSet(false, true);
        if (notifyComplete) {
            App.post(() -> {
                try {
                    callback.onComplete();
                } catch (Throwable e) {
                    Log.w(TAG, "候选面板取消回调异常", e);
                }
            });
        }
    }
}
