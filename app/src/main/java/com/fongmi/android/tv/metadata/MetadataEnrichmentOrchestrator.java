package com.fongmi.android.tv.metadata;

import androidx.annotation.Nullable;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.log.AppLog;
import com.fongmi.android.tv.setting.MediaMetadataSetting;
import com.github.catvod.utils.Task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 影视资料补全入口：管理来源注册、操作注册表与会话取消、回调投递、候选面板入口与刮削状态快照；
 * 单次任务的阶段顺序由 {@link MetadataScrapeChain} 执行，缓存绑定解析由 {@link MetadataCacheLookup} 负责。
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
        /** 刮削面板：按当前主来源重新拉取详情作为干净基线，再按最新条目配置重新聚合候补。 */
        REAGGREGATE
    }

    private static final String TAG = "MetadataEnrichmentOrchestrator";

    private final Object lock = new Object();
    private final Map<String, MetadataOperation> operations = new HashMap<>();
    private final List<MetadataCandidatePanel> panels = new ArrayList<>();
    private final List<ConfigSaveTask> configSaves = new ArrayList<>();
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
    private final MetadataCacheLookup lookup = new MetadataCacheLookup(providers);

    /** 条目配置保存任务：后台写入与主线程回调都受会话取消令牌约束。 */
    private static final class ConfigSaveTask {

        final Object tag;
        final AtomicBoolean cancelled = new AtomicBoolean();

        ConfigSaveTask(@Nullable Object tag) {
            this.tag = tag;
        }

        boolean matchesTag(@Nullable Object value) {
            return value != null && (value == tag || value.equals(tag));
        }
    }

    // ---------------------------------------------------------------- 公开入口
    private static VodQuery queryOf(Vod vod) {
        return VodQuery.from(vod, VodConfig.getCid());
    }

    private static VodQuery queryOfKeyword(Vod vod, String keyword) {
        return VodQuery.fromKeyword(vod, keyword, VodConfig.getCid());
    }


    void load(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag, RequestScheduler.Priority priority) {
        start(vod, callback, tag, priority, Mode.AUTO, null, null);
    }

    void refresh(Vod vod, MediaMetadataService.Callback callback) {
        refresh(vod, callback, null);
    }

    void refresh(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag) {
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.REFRESH, null, null);
    }

    void select(Vod vod, MediaCandidate candidate, MediaMetadataService.Callback callback) {
        select(vod, candidate, callback, null);
    }

    /** 手动选定候选条目：写入锁定与映射后拉取详情，之后自动匹配与刷新都不会覆盖。 */
    void select(Vod vod, MediaCandidate candidate, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        if (candidate == null) {
            postEmpty(callback);
            return;
        }
        VodQuery query = queryOf(vod);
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

    void retryProvider(Vod vod, String providerId, ScrapeStep step, MediaMetadataService.Callback callback) {
        retryProvider(vod, providerId, step, callback, null);
    }

    void retryProvider(Vod vod, String providerId, ScrapeStep step, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.RETRY_PROVIDER, providerId, step == null ? ScrapeStep.ALL : step);
    }

    void reaggregate(Vod vod, MediaMetadataService.Callback callback) {
        reaggregate(vod, callback, null);
    }

    void reaggregate(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        start(vod, callback, tag, RequestScheduler.Priority.MANUAL, Mode.REAGGREGATE, null, null);
    }

    /** 刮削面板：异步读取条目配置、来源状态、当前资料与字段来源，结果在主线程回调。 */
    void scrapeState(Vod vod, MediaMetadataService.ScrapeStateCallback callback) {
        if (callback == null) return;
        VodQuery query = queryOf(vod);
        if (!query.isValid()) {
            App.post(() -> {
                try {
                    callback.onResult(null);
                } catch (Exception e) {
                    AppLog.w(TAG, "刮削状态空回调异常", e);
                }
            });
            return;
        }
        Task.execute(() -> {
            ScrapeState state = null;
            try {
                state = MetadataScrapeStateProjector.project(query, providers, lookup, diagnostics);
            } catch (Exception e) {
                AppLog.w(TAG, "读取刮削状态异常: " + query.key, e);
            }
            ScrapeState snapshot = state;
            App.post(() -> {
                try {
                    callback.onResult(snapshot);
                } catch (Exception e) {
                    AppLog.w(TAG, "刮削状态回调异常", e);
                }
            });
        });
    }

    /** 保存条目级刮削配置并回传当前缓存资料，不主动发网络请求。 */
    void saveScrapeConfig(Vod vod, ScrapeConfig config, MediaMetadataService.Callback callback) {
        saveScrapeConfig(vod, config, callback, null);
    }

    void saveScrapeConfig(Vod vod, ScrapeConfig config, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        VodQuery query = queryOf(vod);
        if (!query.isValid()) {
            postEmpty(callback);
            return;
        }
        ScrapeConfig snapshot = config == null ? null : config.copy();
        ConfigSaveTask task = new ConfigSaveTask(tag);
        synchronized (lock) {
            configSaves.add(task);
        }
        Task.execute(() -> {
            try {
                if (task.cancelled.get()) return;
                try {
                    if (snapshot == null) MetadataCache.deleteItemConfig(query);
                    else MetadataCache.putItemConfig(query, snapshot);
                } catch (Exception e) {
                    AppLog.w(TAG, "保存条目刮削配置异常: " + query.key, e);
                }
                MediaMetadata metadata = null;
                try {
                    metadata = lookup.resolveCurrent(query, lookup.primaryOrder(query)).metadata;
                } catch (Exception e) {
                    AppLog.w(TAG, "读取条目当前资料异常: " + query.key, e);
                }
                if (task.cancelled.get()) return;
                MediaMetadata result = metadata;
                App.post(() -> {
                    synchronized (lock) {
                        configSaves.remove(task);
                    }
                    if (task.cancelled.get()) return;
                    try {
                        callback.onResult(result);
                        callback.onComplete();
                    } catch (Exception e) {
                        AppLog.w(TAG, "保存配置回调异常", e);
                    }
                });
            } catch (Exception e) {
                synchronized (lock) {
                    configSaves.remove(task);
                }
                AppLog.w(TAG, "保存条目刮削配置任务异常: " + query.key, e);
            }
        });
    }

    /** 清除条目锁定/配置/映射/搜索未命中与相关详情缓存，再按 AUTO 重新自动刮削。 */
    void resetEntry(Vod vod, MediaMetadataService.Callback callback) {
        resetEntry(vod, callback, null);
    }

    void resetEntry(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag) {
        if (callback == null) return;
        VodQuery query = queryOf(vod);
        if (!query.isValid() || !MediaMetadataSetting.isEnrichEnabled()) {
            postEmpty(callback);
            return;
        }
        discardOperation(query.key);
        Task.execute(() -> {
            try {
                lookup.clearEntryCaches(query);
            } catch (Exception e) {
                AppLog.w(TAG, "清理条目缓存异常: " + query.key, e);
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
        VodQuery query = keyword == null || keyword.trim().isEmpty() ? queryOf(vod) : queryOfKeyword(vod, keyword);
        if (!query.isValid()) {
            postEmptyCandidates(callback);
            return;
        }
        List<MetadataProvider> available = new ArrayList<>();
        for (MetadataProvider provider : providers) if (provider.isAvailable()) available.add(provider);
        if (available.isEmpty()) {
            postEmptyCandidates(callback);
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
            Iterator<ConfigSaveTask> iterator = configSaves.iterator();
            while (iterator.hasNext()) {
                ConfigSaveTask task = iterator.next();
                if (!task.matchesTag(tag)) continue;
                task.cancelled.set(true);
                iterator.remove();
            }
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
            removeOperation(operation);
            abortOperation(operation);
        }
        for (MetadataCandidatePanel panel : currentPanels) {
            if (panel.matchesTag(tag)) panel.cancel();
        }
    }

    /** 取消全部活动操作、候选面板与配置保存，再清空诊断记忆与内存/Room 缓存。 */
    void clearCache() {
        try {
            cancelAllTasks();
            diagnostics.clearAll();
            MetadataCache.clear();
        } catch (Exception e) {
            AppLog.w(TAG, "清空资料缓存异常", e);
        }
    }

    private void cancelAllTasks() {
        List<MetadataOperation> currentOps;
        List<MetadataCandidatePanel> currentPanels;
        List<ConfigSaveTask> currentConfigs;
        synchronized (lock) {
            currentOps = new ArrayList<>(operations.values());
            operations.clear();
            currentPanels = new ArrayList<>(panels);
            panels.clear();
            currentConfigs = new ArrayList<>(configSaves);
            for (ConfigSaveTask task : currentConfigs) task.cancelled.set(true);
            configSaves.clear();
        }
        for (MetadataOperation operation : currentOps) abortOperation(operation);
        for (MetadataCandidatePanel panel : currentPanels) panel.cancel();
    }

    void pruneCache() {
        MetadataCache.prune();
    }

    @Nullable
    MediaMetadata peekCached(Vod vod) {
        if (vod == null || !MediaMetadataSetting.isEnrichEnabled()) return null;
        VodQuery query = queryOf(vod);
        if (!query.isValid()) return null;
        return lookup.peekCached(query, lookup.primaryOrder(query));
    }

    boolean hasRecentPrefetch(Vod vod) {
        if (vod == null) return false;
        VodQuery query = queryOf(vod);
        return query.isValid() && MetadataCache.hasFreshItemPrefetch(query);
    }

    void markPrefetchAttempt(Vod vod) {
        if (vod == null) return;
        VodQuery query = queryOf(vod);
        if (query.isValid()) MetadataCache.putItemPrefetch(query);
    }

    String sourceName(@Nullable String providerId) {
        MetadataProvider provider = lookup.providerById(providerId);
        if (provider != null) return provider.sourceName();
        return providerId == null ? "" : providerId;
    }

    // ---------------------------------------------------------------- 操作注册与回调投递

    private void start(Vod vod, MediaMetadataService.Callback callback, @Nullable Object tag, RequestScheduler.Priority priority, Mode mode, @Nullable String retryProviderId, @Nullable ScrapeStep retryStep) {
        if (callback == null) return;
        VodQuery query = queryOf(vod);
        if (!query.isValid() || !MediaMetadataSetting.isEnrichEnabled()) {
            postEmpty(callback);
            return;
        }
        if (query.imdbId.isEmpty()) {
            // ISBN/备注未提供编号时复用已解析的 IMDb 缓存，便于 TMDB/OMDb 直接按编号查找
            String cachedImdb = MetadataCache.getImdbId(query.title, query.year);
            if (cachedImdb != null && !cachedImdb.isEmpty()) query = query.withImdbId(cachedImdb);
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
                if (!created && operation.emitted) replay = operation.draft;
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
        dispatch(operation, "资料结果回调异常", listener -> listener.callback.onResult(metadata));
    }

    void deliverNull(MetadataOperation operation) {
        dispatch(operation, "空资料回调异常", listener -> listener.callback.onResult(null));
    }

    void deliverSupplementing(MetadataOperation operation) {
        dispatch(operation, "补位中回调异常", listener -> listener.callback.onSupplementing());
    }

    void deliverSupplementFinished(MetadataOperation operation) {
        dispatch(operation, "补位结束回调异常", listener -> listener.callback.onSupplementFinished());
    }

    void deliverFailed(MetadataOperation operation, List<String> providerIds) {
        List<String> names = sourceNames(providerIds);
        dispatch(operation, "补全失败回调异常", listener -> listener.callback.onFailed(names));
    }

    void deliverComplete(MetadataOperation operation) {
        dispatch(operation, "完成回调异常", listener -> listener.callback.onComplete());
    }

    private List<String> sourceNames(List<String> providerIds) {
        List<String> names = new ArrayList<>();
        for (String id : providerIds) {
            String name = sourceName(id);
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        }
        return names;
    }

    private void dispatch(MetadataOperation operation, String scene, Consumer<MetadataOperation.Listener> action) {
        for (MetadataOperation.Listener listener : operation.listenersSnapshot()) {
            if (listener == null || listener.cancelled) continue;
            App.post(() -> {
                if (listener.cancelled) return;
                try {
                    action.accept(listener);
                } catch (Exception e) {
                    AppLog.w(TAG, scene, e);
                }
            });
        }
    }

    private void deliverOne(MetadataOperation.Listener listener, @Nullable MediaMetadata metadata) {
        if (listener == null || listener.cancelled) return;
        App.post(() -> {
            if (listener.cancelled) return;
            try {
                listener.callback.onResult(metadata);
            } catch (Exception e) {
                AppLog.w(TAG, "资料结果回调异常", e);
            }
        });
    }

    private void postEmpty(MediaMetadataService.Callback callback) {
        App.post(() -> {
            try {
                callback.onResult(null);
                callback.onComplete();
            } catch (Exception e) {
                AppLog.w(TAG, "回传空结果异常", e);
            }
        });
    }

    private void postEmptyCandidates(MediaMetadataService.CandidatesCallback callback) {
        App.post(() -> {
            try {
                callback.onResult(Collections.emptyList());
                callback.onComplete();
            } catch (Exception e) {
                AppLog.w(TAG, "候选面板空回调异常", e);
            }
        });
    }

    // ---------------------------------------------------------------- 包内访问

    List<MetadataProvider> allProviders() {
        return providers;
    }

    MetadataSourceDiagnostics diagnostics() {
        return diagnostics;
    }

    MetadataCacheLookup lookup() {
        return lookup;
    }
}
